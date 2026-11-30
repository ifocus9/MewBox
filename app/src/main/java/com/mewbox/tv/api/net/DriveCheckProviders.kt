package com.mewbox.tv.api.net

import com.mewbox.tv.api.parser.optArr
import com.mewbox.tv.api.parser.optBoolean
import com.mewbox.tv.api.parser.optInt
import com.mewbox.tv.api.parser.optObj
import com.mewbox.tv.api.parser.optString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.Random

/**
 * 各家网盘分享链接有效性的具体协议探测实现。
 */
internal class DriveCheckProviders(
    private val request: (method: String, url: String, body: String?, headers: Map<String, String>?) -> DriveCheckService.HttpResult,
    private val makeResult: (diskType: String, url: String, normalized: String, state: String, cacheHit: Boolean, summary: String) -> DriveCheckService.DriveCheckResult,
) {
    fun runCheck(
        item: DriveCheckService.DriveCheckItem,
        diskType: String,
        normalized: String,
    ): DriveCheckService.DriveCheckResult {
        return when (diskType) {
            "aliyun" -> checkAliyun(item, diskType, normalized)
            "quark" -> checkQuark(item, diskType, normalized)
            "uc" -> checkUC(item, diskType, normalized)
            "baidu" -> checkBaidu(item, diskType, normalized)
            "tianyi" -> checkTianyi(item, diskType, normalized)
            "123" -> check123(item, diskType, normalized)
            "xunlei" -> checkXunlei(item, diskType, normalized)
            "115" -> check115(item, diskType, normalized)
            "mobile" -> checkMobile(item, diskType, normalized)
            else -> makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNSUPPORTED, false, "当前平台暂不支持检测")
        }
    }

    private fun checkAliyun(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val shareId = DriveCheckUtils.extractAliyunShareId(normalized)
        if (shareId.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")

        val body = buildJsonObject { put("share_id", shareId) }.toString()
        val http = request(
            "POST",
            "https://api.aliyundrive.com/adrive/v3/share_link/get_share_by_anonymous?share_id=${DriveCheckUtils.enc(shareId)}",
            body,
            mapOf(
                "Content-Type" to "application/json",
                "Origin" to "https://www.alipan.com",
                "Referer" to "https://www.alipan.com/",
                "x-canary" to "client=web,app=share,version=v2.3.1",
            ),
        )
        val obj = DriveCheckUtils.parseObj(http.body)
        val code = obj.optString("code", "").trim()
        val message = DriveCheckUtils.coalesce(obj.optString("message", ""), code)
        if (code.isNotEmpty()) {
            val lower = code.lowercase(Locale.ROOT)
            if (lower.contains("sharelink") || DriveCheckUtils.containsAny(lower, "notfound", "cancelled", "canceled", "forbidden", "expired")) {
                return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, message)
            }
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, message)
        }
        val status = obj.optString("share_status", "").lowercase(Locale.ROOT)
        if (status.isNotEmpty() && status != "enabled" && status != "normal" &&
            DriveCheckUtils.containsAny(status, "forbidden", "cancel", "expired", "illegal", "invalid", "disabled")
        ) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(message, "链接失效"))
        }
        val hasName = obj.optString("share_name", "").isNotBlank() || obj.optString("share_title", "").isNotBlank()
        val fileCount = obj.optInt("file_count", -1)
        if (http.code == 200 && (hasName || fileCount > 0)) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        }
        if (fileCount == 0 && !hasName) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享内容为空")
        }
        if (http.code != 200) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, DriveCheckUtils.coalesce(message, "HTTP状态码: ${http.code}"))
        }
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, message)
    }

    private fun checkQuark(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val (resourceId, extractedPwd) = DriveCheckUtils.extractQuarkShareIdAndPassword(normalized)
        val password = DriveCheckUtils.coalesce(extractedPwd, item.password)
        if (resourceId.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")

        val body = buildJsonObject {
            put("pwd_id", resourceId)
            put("passcode", password)
            put("support_visit_limit_private_share", true)
        }.toString()
        val tokenHttp = request(
            "POST",
            "https://drive-h.quark.cn/1/clouddrive/share/sharepage/token",
            body,
            mapOf(
                "Content-Type" to "application/json",
                "Origin" to "https://pan.quark.cn",
                "Referer" to "https://pan.quark.cn/",
            ),
        )
        val tokenObj = DriveCheckUtils.parseObj(tokenHttp.body)
        val code = tokenObj.optInt("code", 0)
        val message = tokenObj.optString("message", "").trim()
        if (code == 41008) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "需要提取码")
        if (code == 41004 || code == 41010 || code == 41011) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        if (code != 0) {
            val lower = message.lowercase(Locale.ROOT)
            if (DriveCheckUtils.containsAny(lower, "不存在", "失效", "违规", "过期", "取消")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, message)
            if (DriveCheckUtils.containsAny(lower, "提取码", "密码")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, message)
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, message)
        }

        val stoken = tokenObj.optObj("data")?.optString("stoken", "")?.trim().orEmpty()
        if (stoken.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "访问令牌缺失")

        val detailUrl = "https://drive-pc.quark.cn/1/clouddrive/share/sharepage/detail?pwd_id=${DriveCheckUtils.enc(resourceId)}&stoken=${DriveCheckUtils.enc(stoken)}&ver=2&pr=ucpro"
        val detailHttp = request(
            "GET",
            detailUrl,
            null,
            mapOf(
                "Accept" to "application/json, text/plain, */*",
                "Origin" to "https://pan.quark.cn",
                "Referer" to "https://pan.quark.cn/",
                "Cache-Control" to "no-cache",
            ),
        )
        val detail = DriveCheckUtils.parseObj(detailHttp.body)
        val detailCode = detail.optInt("code", 0)
        val detailMessage = detail.optString("message", "").trim()
        if (detailCode != 0) {
            val lower = detailMessage.lowercase(Locale.ROOT)
            if (DriveCheckUtils.containsAny(lower, "提取码", "密码", "passcode")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, DriveCheckUtils.coalesce(detailMessage, "需要提取码"))
            if (DriveCheckUtils.containsAny(lower, "不存在", "失效", "违规", "过期", "取消")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(detailMessage, "链接失效"))
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, DriveCheckUtils.coalesce(detailMessage, "无法确认链接状态"))
        }

        val detailData = detail.optObj("data") ?: JsonObject(emptyMap())
        val share = detailData.optObj("share") ?: JsonObject(emptyMap())
        val size = detailData.optArr("list")?.size ?: 0
        val shareStatus = share.optInt("status", 0)
        val partialViolation = share.optBoolean("partial_violation", false)
        val expired = detailData.optBoolean("is_expire", false)
        if (size == 0) {
            if (shareStatus > 1 && partialViolation) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享链接部分违规已失效")
            if (shareStatus > 1 || expired) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享链接已失效")
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享链接无效：文件列表为空")
        }
        if (shareStatus == 3 && partialViolation) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享链接因违规已失效")
        if (shareStatus > 1 && shareStatus != 3) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "分享链接已失效")
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, if (partialViolation) "链接有效但部分文件违规" else "链接有效")
    }

    private fun checkUC(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val http = request("GET", normalized, null, mapOf("User-Agent" to DriveCheckUtils.mobileUa()))
        if (http.code == 404) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        val text = http.body.lowercase(Locale.ROOT)
        if (DriveCheckUtils.containsAny(text, "失效", "不存在", "违规", "删除", "已过期", "被取消")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        if (DriveCheckUtils.containsAny(text, "提取码", "访问码", "请输入密码")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "需要提取码")
        if (DriveCheckUtils.containsAny(text, "文件", "分享", "drive.uc.cn")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法确认链接状态")
    }

    private fun checkBaidu(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val (shareId, shortUrl, extractedPwd) = DriveCheckUtils.extractBaiduShareInfo(normalized)
        val password = DriveCheckUtils.coalesce(extractedPwd, item.password)
        if (shareId.isEmpty() || shortUrl.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")

        var bdclnd = ""
        if (password.isNotEmpty()) {
            val verifyUrl = "https://pan.baidu.com/share/verify?surl=${DriveCheckUtils.enc(shortUrl)}&pwd=${DriveCheckUtils.enc(password)}"
            val verify = request(
                "POST",
                verifyUrl,
                "pwd=${DriveCheckUtils.enc(password)}&vcode=&vcode_str=",
                mapOf(
                    "Referer" to normalized,
                    "Content-Type" to "application/x-www-form-urlencoded",
                ),
            )
            val obj = DriveCheckUtils.parseObj(verify.body)
            val errno = obj.optInt("errno", 0)
            if (errno == 0) bdclnd = obj.optString("randsk", "").trim()
            else if (errno == -9 || errno == -12) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "提取码错误或缺失")
            else return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, obj.optString("errmsg", ""))
        }

        val headers = mutableMapOf(
            "Accept" to "application/json, text/plain, */*",
            "Referer" to normalized,
            "User-Agent" to DriveCheckUtils.pcUa(),
        )
        if (bdclnd.isNotEmpty()) headers["Cookie"] = "BDCLND=$bdclnd"
        val listUrl = "https://pan.baidu.com/share/list?web=1&page=1&num=20&order=time&desc=1&showempty=0&shorturl=${DriveCheckUtils.enc(shortUrl)}&root=1&clienttype=0"
        val listHttp = request("GET", listUrl, null, headers)
        val obj = DriveCheckUtils.parseObj(listHttp.body)
        val errno = obj.optInt("errno", 0)
        if (errno == 0) {
            val size = obj.optArr("list")?.size ?: 0
            return makeResult(
                diskType,
                item.url,
                normalized,
                if (size > 0) DriveCheckService.STATE_OK else DriveCheckService.STATE_BAD,
                false,
                if (size > 0) "链接有效" else "链接失效",
            )
        }
        if (errno == -9 || errno == -12) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "需要提取码")
        if (errno == -7 || errno == 105 || errno == 115 || errno == 117 || errno == 145) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        }
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, obj.optString("errmsg", ""))
    }

    private fun checkTianyi(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val (rawShareCode, password, referer) = DriveCheckUtils.extractTianyiShareInfo(normalized, item.password)
        if (rawShareCode.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")
        val shareCode = if (password.isNotEmpty()) "$rawShareCode（访问码：$password）" else rawShareCode
        val api = "https://cloud.189.cn/api/open/share/getShareInfoByCodeV2.action?noCache=${Random().nextDouble()}&shareCode=${DriveCheckUtils.enc(shareCode)}"
        val http = request("GET", api, null, mapOf("Referer" to referer, "sign-type" to "1"))
        val body = http.body
        val lower = body.lowercase(Locale.ROOT)
        if (body.contains("<shareId>") || body.contains("<fileName>") || body.contains("<needAccessCode>1</needAccessCode>")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        }
        if (DriveCheckUtils.containsAny(lower, "erroraccesscode", "needaccesscode", "访问码", "提取码", "密码")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "需要访问码")
        }
        val knownCode = DriveCheckUtils.scanTianyiKnownErrorCode(body)
        if (knownCode.isNotEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.mapTianyiErrorMessage(knownCode, ""))
        if (DriveCheckUtils.containsAny(lower, "shareinfonotfound", "sharenotfound", "filenotfound", "shareexpirederror", "shareauditnotpass", "foldernotfound", "不存在", "失效", "取消", "过期")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        }
        val obj = DriveCheckUtils.parseObj(body)
        if (obj.optInt("shareId", 0) > 0 || obj.optString("fileName", "").isNotBlank() || obj.optInt("needAccessCode", 0) == 1) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        }
        val errorCode = DriveCheckUtils.coalesce(obj.optString("error_code", ""), DriveCheckUtils.scanTianyiKnownErrorCode(obj.optString("res_message", "")))
        if (errorCode.isNotEmpty()) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.mapTianyiErrorMessage(errorCode, obj.optString("res_message", "")))
        }
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法确认链接状态")
    }

    private fun check123(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val shareKey = DriveCheckUtils.extract123ShareKey(normalized)
        if (shareKey.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")
        val http = request("GET", "https://www.123pan.com/api/share/info?shareKey=${DriveCheckUtils.enc(shareKey)}", null, null)
        if (http.code == 403) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        val obj = DriveCheckUtils.parseObj(http.body)
        val code = obj.optInt("code", -1)
        if (code == 0) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        if (obj.optObj("data")?.optBoolean("HasPwd", false) == true) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "需要提取码")
        }
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(obj.optString("message", ""), "链接失效"))
    }

    private fun checkXunlei(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val (shareId, extractedPwd) = DriveCheckUtils.extractXunleiShareInfo(normalized)
        val password = DriveCheckUtils.coalesce(extractedPwd, item.password)
        if (shareId.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")
        val captcha = fetchXunleiCaptchaToken()
        val api = "https://api-pan.xunlei.com/drive/v1/share?share_id=${DriveCheckUtils.enc(shareId)}&pass_code=${DriveCheckUtils.enc(password)}&limit=100&pass_code_token=&page_token=&thumbnail_size=SIZE_SMALL"
        val headers = mutableMapOf(
            "Accept" to "*/*",
            "Content-Type" to "application/json",
            "Origin" to "https://pan.xunlei.com",
            "Referer" to "https://pan.xunlei.com/",
            "User-Agent" to DriveCheckUtils.pcUa(),
            "Accept-Encoding" to "gzip, deflate",
            "x-client-id" to "ZUBzD9J_XPXfn7f7",
            "x-device-id" to "5505bd0cab8c9469b98e5891d9fb3e0d",
        )
        if (captcha.isNotEmpty()) headers["x-captcha-token"] = captcha
        val http = request("GET", api, null, headers)
        if (http.code == 404 || http.code == 403) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, "链接失效")
        val obj = DriveCheckUtils.parseObj(http.body)
        val status = obj.optString("share_status", "").trim()
        val statusText = obj.optString("share_status_text", "").trim()
        val error = obj.optString("error", "").trim()
        val errorMsg = obj.optString("error_description", "").trim()
        if (status == "OK" || obj.optString("share_id", "").isNotBlank() || obj.optString("share_name", "").isNotBlank() || obj.optInt("file_count", 0) > 0) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        }
        if (DriveCheckUtils.containsAny(error.lowercase(Locale.ROOT), "pass_code") ||
            DriveCheckUtils.containsAny(errorMsg.lowercase(Locale.ROOT), "pass_code", "提取码", "密码") ||
            DriveCheckUtils.containsAny(statusText.lowercase(Locale.ROOT), "pass_code", "提取码", "密码")
        ) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, DriveCheckUtils.coalesce(errorMsg, statusText, "需要提取码"))
        }
        val message = DriveCheckUtils.coalesce(statusText, errorMsg, error)
        if (status.isNotEmpty() && status != "OK") return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(message, "分享状态: $status"))
        if (message.isNotEmpty() && DriveCheckUtils.containsAny(message.lowercase(Locale.ROOT), "参数错误", "share_status", "不存在", "失效", "过期", "not found")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, message)
        }
        return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, DriveCheckUtils.coalesce(message, "无法确认链接状态"))
    }

    private fun check115(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val (shareCode, password) = DriveCheckUtils.extract115ShareInfo(normalized, item.password)
        if (shareCode.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")
        if (password.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, "115 需要提取码")
        val api = "https://115cdn.com/webapi/share/snap?share_code=${DriveCheckUtils.enc(shareCode)}&offset=0&limit=20&receive_code=${DriveCheckUtils.enc(password)}&cid="
        val http = request(
            "GET",
            api,
            null,
            mapOf(
                "Referer" to "https://115cdn.com/s/$shareCode?password=$password&",
                "X-Requested-With" to "XMLHttpRequest",
            ),
        )
        val obj = DriveCheckUtils.parseObj(http.body)
        val state = obj.optBoolean("state", false)
        val errno = obj.optInt("errno", -1)
        val data = obj.optObj("data") ?: JsonObject(emptyMap())
        val shareInfo = data.optObj("shareinfo") ?: JsonObject(emptyMap())
        if (state && errno == 0) {
            val shareState = DriveCheckUtils.classify115ShareState(data)
            val summary = if (shareState == DriveCheckService.STATE_OK) "链接有效" else DriveCheckUtils.coalesce(shareInfo.optString("forbid_reason", ""), "链接状态异常")
            return makeResult(diskType, item.url, normalized, shareState, false, summary)
        }
        val error = obj.optString("error", "").trim()
        if (DriveCheckUtils.containsAny(error.lowercase(Locale.ROOT), "密码", "提取码", "receive_code")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, DriveCheckUtils.coalesce(error, "需要提取码"))
        }
        if (DriveCheckUtils.containsAny(error.lowercase(Locale.ROOT), "参数错误", "不存在", "失效", "share_code", "forbid", "forbidden", "违规", "删除", "取消")) {
            return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(error, "链接失效"))
        }
        return makeResult(diskType, item.url, normalized, if (error.isEmpty()) DriveCheckService.STATE_UNCERTAIN else DriveCheckService.STATE_BAD, false, DriveCheckUtils.coalesce(error, "无法确认链接状态"))
    }

    private fun checkMobile(item: DriveCheckService.DriveCheckItem, diskType: String, normalized: String): DriveCheckService.DriveCheckResult {
        val shareId = DriveCheckUtils.extractMobileShareId(normalized)
        if (shareId.isEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, "无法解析分享地址")
        val payload = buildJsonObject {
            put(
                "getOutLinkInfoReq",
                buildJsonObject {
                    put("account", "")
                    put("linkID", shareId)
                    put("passwd", item.password)
                    put("caSrt", 1)
                    put("coSrt", 1)
                    put("srtDr", 0)
                    put("bNum", 1)
                    put("pCaID", "root")
                    put("eNum", 200)
                },
            )
            put(
                "commonAccountInfo",
                buildJsonObject {
                    put("account", "")
                    put("accountType", 1)
                },
            )
        }.toString()
        val encrypted = JsonPrimitive(DriveCheckUtils.encryptMobile(payload)).toString()
        val http = request(
            "POST",
            "https://share-kd-njs.yun.139.com/yun-share/richlifeApp/devapp/IOutLink/getOutLinkInfoV6",
            encrypted,
            mapOf(
                "Accept" to "application/json, text/plain, */*",
                "Content-Type" to "application/json",
                "hcy-cool-flag" to "1",
                "x-deviceinfo" to "||3|12.27.0|chrome|131.0.0.0|5c7c68368f048245e1ce47f1c0f8f2d0||windows 10|1536X695|zh-CN|||",
            ),
        )
        val obj = DriveCheckUtils.parseObj(DriveCheckUtils.decryptMobile(http.body.trim().removeSurrounding("\"")))
        val code = obj.optString("resultCode", "").trim()
        val desc = obj.optString("desc", "").trim()
        if (code == "0" && obj["data"] != null) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_OK, false, "链接有效")
        val lower = desc.lowercase(Locale.ROOT)
        if (DriveCheckUtils.containsAny(lower, "提取码", "密码", "访问码")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_LOCKED, false, DriveCheckUtils.coalesce(desc, "需要提取码"))
        if (desc.isNotEmpty() && DriveCheckUtils.containsAny(lower, "失效", "不存在", "过期", "取消")) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_BAD, false, desc)
        if (desc.isNotEmpty()) return makeResult(diskType, item.url, normalized, DriveCheckService.STATE_UNCERTAIN, false, desc)
        return makeResult(diskType, item.url, normalized, if (code.isEmpty()) DriveCheckService.STATE_UNCERTAIN else DriveCheckService.STATE_BAD, false, if (code.isEmpty()) "无法确认链接状态" else "错误码: $code")
    }

    private fun fetchXunleiCaptchaToken(): String {
        return try {
            val deviceId = "5505bd0cab8c9469b98e5891d9fb3e0d"
            val clientId = "ZUBzD9J_XPXfn7f7"
            val clientVersion = "1.10.0.2633"
            val packageName = "com.xunlei.browser"
            val timestamp = System.currentTimeMillis().toString()
            val signature = "1." + DriveCheckUtils.xunleiSignature(clientId + clientVersion + packageName + deviceId + timestamp)
            val payload = buildJsonObject {
                put("action", "get:/drive/v1/share")
                put("captcha_token", "")
                put("client_id", clientId)
                put("device_id", deviceId)
                put(
                    "meta",
                    buildJsonObject {
                        put("timestamp", timestamp)
                        put("captcha_sign", signature)
                        put("client_version", clientVersion)
                        put("package_name", packageName)
                    },
                )
                put("redirect_uri", "xlaccsdk01://xunlei.com/callback?state=harbor")
            }.toString()
            val http = request(
                "POST",
                "https://xluser-ssl.xunlei.com/v1/shield/captcha/init",
                payload,
                mapOf(
                    "Accept" to "application/json;charset=UTF-8",
                    "Content-Type" to "application/json",
                    "x-device-id" to deviceId,
                    "x-client-id" to clientId,
                    "x-client-version" to clientVersion,
                ),
            )
            DriveCheckUtils.parseObj(http.body).optString("captcha_token", "").trim()
        } catch (_: Throwable) {
            ""
        }
    }
}
