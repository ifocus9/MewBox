package com.mewbox.tv.api.net

import com.mewbox.tv.api.parser.ResultParser
import com.mewbox.tv.api.parser.optArr
import com.mewbox.tv.api.parser.optInt
import com.mewbox.tv.api.parser.optObj
import com.mewbox.tv.api.parser.optString
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 网盘检测工具集：分享链接规范化、各网盘 ShareId/Pwd 解析、HTTP 解压与加解密算法。
 */
internal object DriveCheckUtils {
    private val MOBILE_KEY = "PVGDwmcvfs1uV3d1".toByteArray(StandardCharsets.UTF_8)

    fun isPanShareUrl(rawUrl: String): Boolean {
        val u = rawUrl.trim()
        if (u.startsWith("push://", ignoreCase = true) ||
            u.startsWith("magnet:", ignoreCase = true) ||
            u.startsWith("ed2k://", ignoreCase = true)
        ) {
            return true
        }
        return inferDiskType(u).isNotEmpty()
    }

    fun inferDiskType(rawUrl: String): String {
        val lower = rawUrl.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains("pan.quark.cn") || lower.contains("quark.cn/s/") -> "quark"
            lower.contains("drive.uc.cn") || lower.contains("uc.cn/s/") -> "uc"
            lower.contains("alipan.com") || lower.contains("aliyundrive.com") -> "aliyun"
            lower.contains("pan.baidu.com") -> "baidu"
            lower.contains("cloud.189.cn") -> "tianyi"
            lower.contains("123pan.") || lower.contains("123684.com") || lower.contains("123685.com") ||
                lower.contains("123912.com") || lower.contains("123592.com") || lower.contains("123865.com") -> "123"
            lower.contains("pan.xunlei.com") -> "xunlei"
            lower.contains("115.com") || lower.contains("115cdn.com") || lower.contains("anxia.com") -> "115"
            lower.contains("yun.139.com") || lower.contains("caiyun.139.com") || lower.contains("caiyun.feixin.10086.cn") -> "mobile"
            else -> ""
        }
    }

    fun cacheKey(diskType: String, normalized: String): String =
        "${if (diskType == "115") "115:v2" else diskType}|$normalized"

    fun normalizeShareLink(diskType: String, rawUrl: String, password: String): String {
        val base = rawUrl.trim()
        if (base.isEmpty()) return ""
        val noFragment = base.substringBefore('#')
        val queryIndex = noFragment.indexOf('?')
        val path = if (queryIndex >= 0) noFragment.substring(0, queryIndex) else noFragment
        var query = if (queryIndex >= 0) noFragment.substring(queryIndex + 1) else ""
        if (password.isNotEmpty() && (diskType == "baidu" || diskType == "quark" || diskType == "uc") &&
            !query.lowercase(Locale.ROOT).contains("pwd=")
        ) {
            query = if (query.isEmpty()) "pwd=${enc(password)}" else "$query&pwd=${enc(password)}"
        }
        return if (query.isEmpty()) path else "$path?$query"
    }

    fun classify115ShareState(data: JsonObject): String {
        val shareInfo = data.optObj("shareinfo") ?: JsonObject(emptyMap())
        val shareState = data.optInt("share_state", shareInfo.optInt("share_state", 0))
        val reason = shareInfo.optString("forbid_reason", "").trim()
        if (shareState == 7) return DriveCheckService.STATE_BAD
        if (reason.isNotEmpty()) {
            return if (containsAny(reason.lowercase(Locale.ROOT), "密码", "提取码")) {
                DriveCheckService.STATE_LOCKED
            } else {
                DriveCheckService.STATE_BAD
            }
        }
        if (shareState == 1) return DriveCheckService.STATE_OK
        val size = data.optArr("list")?.size ?: 0
        if (size > 0 || data.optInt("count", 0) > 0 ||
            shareInfo.optString("snap_id", "").isNotBlank() ||
            shareInfo.optString("share_title", "").isNotBlank()
        ) {
            return DriveCheckService.STATE_OK
        }
        return DriveCheckService.STATE_BAD
    }

    fun parseObj(text: String): JsonObject =
        ResultParser.parseJson(text) as? JsonObject ?: JsonObject(emptyMap())

    fun decode(encoding: String?, bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        val hasGzip = encoding?.split(",")?.any { it.trim().equals("gzip", ignoreCase = true) } == true
        val isGzipMagic = bytes.size > 2 && (bytes[0].toInt() and 0xff) == 0x1f && (bytes[1].toInt() and 0xff) == 0x8b
        if (hasGzip || isGzipMagic) {
            return GZIPInputStream(ByteArrayInputStream(bytes)).use { readAll(it) }
        }
        val hasDeflate = encoding?.split(",")?.any { it.trim().equals("deflate", ignoreCase = true) } == true
        if (hasDeflate) {
            return runCatching {
                InflaterInputStream(ByteArrayInputStream(bytes), Inflater(true)).use { readAll(it) }
            }.getOrElse {
                InflaterInputStream(ByteArrayInputStream(bytes), Inflater(false)).use { readAll(it) }
            }
        }
        return bytes
    }

    fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var n: Int
        while (input.read(buf).also { n = it } != -1) {
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun enc(value: String?): String =
        URLEncoder.encode(value.orEmpty(), StandardCharsets.UTF_8.name())

    fun decodeParam(value: String?): String =
        runCatching { URLDecoder.decode(value.orEmpty(), StandardCharsets.UTF_8.name()) }.getOrDefault(value.orEmpty())

    fun coalesce(vararg values: String?): String {
        for (v in values) {
            val trimmed = v?.trim().orEmpty()
            if (trimmed.isNotEmpty()) return trimmed
        }
        return ""
    }

    fun containsAny(content: String?, vararg keywords: String): Boolean {
        if (content.isNullOrEmpty()) return false
        return keywords.any { content.contains(it.lowercase(Locale.ROOT)) }
    }

    fun pcUa(): String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    fun mobileUa(): String =
        "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    fun extractAliyunShareId(rawUrl: String): String =
        path(rawUrl).split("/").lastOrNull().orEmpty()

    fun extractQuarkShareIdAndPassword(rawUrl: String): Pair<String, String> {
        val matcher = Pattern.compile("/s/([A-Za-z0-9]+)").matcher(rawUrl)
        val id = if (matcher.find()) matcher.group(1).orEmpty() else ""
        return id to query(rawUrl, "pwd")
    }

    fun extractBaiduShareInfo(rawUrl: String): Triple<String, String, String> {
        val p = path(rawUrl)
        val pwd = query(rawUrl, "pwd")
        if (p.startsWith("/s/")) {
            val shareId = p.substring(3)
            val shortUrl = if (shareId.startsWith("1") && shareId.length > 1) shareId.substring(1) else shareId
            return Triple(shareId, shortUrl, pwd)
        }
        if (p.startsWith("/share/init")) {
            val shareId = query(rawUrl, "surl")
            val shortUrl = if (shareId.startsWith("1") && shareId.length > 1) shareId.substring(1) else shareId
            return Triple(shareId, shortUrl, pwd)
        }
        return Triple("", "", pwd)
    }

    fun extractTianyiShareInfo(rawUrl: String, fallbackPassword: String): Triple<String, String, String> {
        var shareCode = query(rawUrl, "code")
        val p = path(rawUrl)
        if (shareCode.isEmpty() && p.startsWith("/t/")) shareCode = p.substring(3)
        if (shareCode.contains("/")) shareCode = shareCode.substringBefore('/')
        var password = fallbackPassword
        val matcher = Pattern.compile("（访问码[：:]\\s*([a-zA-Z0-9]+)）").matcher(rawUrl)
        if (matcher.find()) password = matcher.group(1).orEmpty()
        return Triple(shareCode, password, rawUrl)
    }

    fun extract123ShareKey(rawUrl: String): String {
        val patterns = arrayOf(
            "https?://(?:www\\.)?(?:123684|123685|123912|123pan|123592|123865)\\.com/s/([a-zA-Z0-9-]+)",
            "https?://(?:www\\.)?123pan\\.cn/s/([a-zA-Z0-9-]+)",
        )
        for (pat in patterns) {
            val m = Pattern.compile(pat).matcher(rawUrl)
            if (m.find()) return m.group(1).orEmpty()
        }
        return path(rawUrl).split("/").lastOrNull().orEmpty()
    }

    fun extractXunleiShareInfo(rawUrl: String): Pair<String, String> {
        val m = Pattern.compile("pan\\.xunlei\\.com/s/([^?/#]+)").matcher(rawUrl)
        return (if (m.find()) m.group(1).orEmpty() else "") to query(rawUrl, "pwd")
    }

    fun extract115ShareInfo(rawUrl: String, fallbackPassword: String): Pair<String, String> {
        val shareCode = path(rawUrl).split("/").lastOrNull().orEmpty()
        val password = coalesce(query(rawUrl, "password"), fallbackPassword)
        return shareCode to password
    }

    fun extractMobileShareId(rawUrl: String): String {
        val patterns = arrayOf(
            "https?://(?:www\\.)?yun\\.139\\.com/shareweb/#/w/i/([^&/?#]+)",
            "https?://(?:www\\.)?caiyun\\.139\\.com/w/i/([^&/?#]+)",
            "https?://(?:www\\.)?caiyun\\.139\\.com/m/i\\?([^&/?#]+)",
            "https?://caiyun\\.feixin\\.10086\\.cn/([^&/?#]+)",
        )
        for (pat in patterns) {
            val m = Pattern.compile(pat).matcher(rawUrl)
            if (m.find()) return m.group(1).orEmpty()
        }
        return ""
    }

    fun path(rawUrl: String): String {
        return runCatching {
            val text = rawUrl.replaceFirst(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/]+"), "")
            val qIdx = text.indexOf('?')
            val fIdx = text.indexOf('#')
            var end = text.length
            if (qIdx >= 0) end = minOf(end, qIdx)
            if (fIdx >= 0) end = minOf(end, fIdx)
            text.substring(0, end)
        }.getOrDefault("")
    }

    fun query(rawUrl: String, key: String): String {
        return runCatching {
            val qIdx = rawUrl.indexOf('?')
            if (qIdx < 0) return ""
            val fIdx = rawUrl.indexOf('#', qIdx)
            val q = rawUrl.substring(qIdx + 1, if (fIdx >= 0) fIdx else rawUrl.length)
            for (part in q.split("&")) {
                val pair = part.split("=", limit = 2)
                if (pair.isNotEmpty() && pair[0] == key) {
                    return if (pair.size > 1) decodeParam(pair[1]) else ""
                }
            }
            ""
        }.getOrDefault("")
    }

    fun scanTianyiKnownErrorCode(content: String?): String {
        if (content.isNullOrEmpty()) return ""
        val codes = arrayOf(
            "ShareInfoNotFound",
            "ShareNotFound",
            "FileNotFound",
            "ShareExpiredError",
            "ShareAuditNotPass",
            "FolderNotFound",
        )
        return codes.firstOrNull { content.contains(it) }.orEmpty()
    }

    fun mapTianyiErrorMessage(code: String?, fallback: String): String = when (code?.trim().orEmpty()) {
        "ShareInfoNotFound" -> "分享信息不存在"
        "ShareNotFound" -> "分享链接不存在"
        "FileNotFound" -> "分享文件不存在"
        "ShareExpiredError" -> "分享链接已过期"
        "ShareAuditNotPass" -> "分享因审核未通过已失效"
        "FolderNotFound" -> "分享文件夹不存在"
        else -> coalesce(fallback, code)
    }

    fun xunleiSignature(content: String): String {
        val parts = arrayOf(
            "uWRwO7gPfdPB/0NfPtfQO+71",
            "F93x+qPluYy6jdgNpq+lwdH1ap6WOM+nfz8/V",
            "0HbpxvpXFsBK5CoTKam",
            "dQhzbhzFRcawnsZqRETT9AuPAJ+wTQso82mRv",
            "SAH98AmLZLRa6DB2u68sGhyiDh15guJpXhBzI",
            "unqfo7Z64Rie9RNHMOB",
            "7yxUdFADp3DOBvXdz0DPuKNVT35wqa5z0DEyEvf",
            "RBG",
            "ThTWPG5eC0UBqlbQ+04nZAptqGCdpv9o55A",
        )
        var value = content
        for (part in parts) value = md5(value + part)
        return value
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5")
        val bytes = digest.digest(text.toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun encryptMobile(text: String): String {
        val iv = ByteArray(16)
        SecureRandom().nextBytes(iv)
        val plain = pkcs7Pad(text.toByteArray(StandardCharsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(MOBILE_KEY, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plain)
        val output = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, output, 0, iv.size)
        System.arraycopy(encrypted, 0, output, iv.size, encrypted.size)
        return Base64.getEncoder().encodeToString(output)
    }

    fun decryptMobile(text: String): String {
        val encrypted = Base64.getMimeDecoder().decode(text)
        require(encrypted.size >= 16) { "响应长度异常" }
        val iv = encrypted.copyOfRange(0, 16)
        val body = encrypted.copyOfRange(16, encrypted.size)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(MOBILE_KEY, "AES"), IvParameterSpec(iv))
        val unpadded = pkcs7Unpad(cipher.doFinal(body))
        return String(unpadded, StandardCharsets.UTF_8)
    }

    private fun pkcs7Pad(input: ByteArray): ByteArray {
        val padding = 16 - (input.size % 16)
        val out = ByteArray(input.size + padding)
        System.arraycopy(input, 0, out, 0, input.size)
        for (i in input.size until out.size) out[i] = padding.toByte()
        return out
    }

    private fun pkcs7Unpad(input: ByteArray): ByteArray {
        val padding = input.last().toInt() and 0xff
        require(padding in 1..input.size) { "填充长度非法" }
        return input.copyOfRange(0, input.size - padding)
    }
}
