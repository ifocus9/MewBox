package com.mewbox.tv.api.net

import android.content.Context
import com.mewbox.tv.api.parser.optArr
import com.mewbox.tv.api.parser.optString
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 网盘分享链接有效性批量检测服务（对齐 MewPlayer DriveCheckService）。
 * 支持夸克 (quark)、UC (uc)、阿里云盘 (aliyun)、百度网盘 (baidu)、天翼云盘 (tianyi)、
 * 123云盘 (123)、迅雷云盘 (xunlei)、115网盘 (115)、移动云盘 (mobile)。
 */
@Singleton
class DriveCheckService @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    data class DriveCheckItem(
        val type: String,
        val url: String,
        val password: String = "",
    ) {
        val diskType: String
            get() = when (val normalized = type.trim().lowercase(Locale.ROOT)) {
                "ali", "alipan", "aliyundrive" -> "aliyun"
                "189", "ty" -> "tianyi"
                "123pan" -> "123"
                "139", "yidong", "caiyun" -> "mobile"
                "xl" -> "xunlei"
                else -> normalized.ifEmpty { inferDiskType(url) }
            }
    }

    data class DriveCheckResult(
        val type: String,
        val url: String,
        val normalizedUrl: String,
        val state: String,
        val cacheHit: Boolean,
        val checkedAt: Long,
        val expiresAt: Long,
        val summary: String,
    ) {
        fun asCacheHit(): DriveCheckResult = copy(cacheHit = true)

        fun toJson(): JsonObject = buildJsonObject {
            put("type", type)
            put("url", url)
            put("normalizedUrl", normalizedUrl)
            put("state", state)
            put("cacheHit", cacheHit)
            put("checkedAt", checkedAt)
            put("expiresAt", expiresAt)
            put("summary", summary)
        }
    }

    internal data class HttpResult(val code: Int, val body: String)

    private val cache = DriveCheckCache(context)
    private val providers = DriveCheckProviders(
        request = ::request,
        makeResult = cache::makeResult,
    )
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun checkFromJson(payload: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val rawItems = payload.optArr("items") ?: JsonArray(emptyList())
        val items = rawItems.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            DriveCheckItem(
                type = obj.optString("type", obj.optString("diskType", "")),
                url = obj.optString("url", ""),
                password = obj.optString("password", obj.optString("pwd", obj.optString("passcode", ""))),
            )
        }
        val results = check(items)
        buildJsonObject {
            put(
                "results",
                buildJsonArray {
                    results.forEach { add(it.toJson()) }
                },
            )
        }
    }

    suspend fun check(items: List<DriveCheckItem>): List<DriveCheckResult> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope emptyList()
        val semaphore = Semaphore(BATCH_SIZE)
        items.map { item ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    checkOneSafely(item)
                }
            }
        }.awaitAll()
    }

    private fun checkOneSafely(item: DriveCheckItem): DriveCheckResult {
        return try {
            checkOne(item)
        } catch (e: Throwable) {
            cache.makeResult(item.diskType, item.url, "", STATE_UNCERTAIN, false, DriveCheckUtils.coalesce(e.message, "检测失败"))
        }
    }

    private fun checkOne(item: DriveCheckItem): DriveCheckResult {
        val diskType = item.diskType
        val normalized = DriveCheckUtils.normalizeShareLink(diskType, item.url, item.password)
        if (diskType.isEmpty() || item.url.isBlank()) {
            return cache.makeResult(diskType, item.url, normalized, STATE_UNCERTAIN, false, "type 和 url 不能为空")
        }
        if (normalized.isEmpty()) {
            return cache.makeResult(diskType, item.url, "", STATE_UNCERTAIN, false, "链接格式无效")
        }

        val key = DriveCheckUtils.cacheKey(diskType, normalized)
        cache.get(key)?.let { return it.asCacheHit() }

        var cacheable = true
        val checked = try {
            providers.runCheck(item, diskType, normalized)
        } catch (e: Throwable) {
            cacheable = false
            cache.makeResult(diskType, item.url, normalized, STATE_UNCERTAIN, false, DriveCheckUtils.coalesce(e.message, "检测失败"))
        }

        if (cacheable) {
            cache.put(key, checked)
        }
        return checked
    }

    private fun request(method: String, url: String, body: String?, headers: Map<String, String>?): HttpResult {
        val nextHeaders = LinkedHashMap<String, String>()
        headers?.let { nextHeaders.putAll(it) }
        if (nextHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            nextHeaders["User-Agent"] = DriveCheckUtils.pcUa()
        }
        if (nextHeaders.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
            nextHeaders["Accept-Encoding"] = "gzip"
        }
        val verb = method.ifBlank { "GET" }.uppercase(Locale.ROOT)
        val reqBody = if (verb != "GET" && verb != "HEAD") {
            val ct = nextHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
            val mediaType = if (ct != null && ct.startsWith("application/x-www-form-urlencoded")) FORM_MEDIA else JSON_MEDIA
            (body ?: "").toRequestBody(mediaType)
        } else null

        val headerBuilder = Headers.Builder()
        nextHeaders.forEach { (k, v) -> headerBuilder.set(k, v) }

        val req = Request.Builder()
            .url(url)
            .headers(headerBuilder.build())
            .method(verb, reqBody)
            .build()

        client.newCall(req).execute().use { response ->
            val raw = response.body.byteStream().use { DriveCheckUtils.readAll(it) }
            val decoded = DriveCheckUtils.decode(response.header("Content-Encoding"), raw)
            return HttpResult(response.code, String(decoded, StandardCharsets.UTF_8))
        }
    }

    companion object {
        const val STATE_OK = "ok"
        const val STATE_BAD = "bad"
        const val STATE_LOCKED = "locked"
        const val STATE_UNSUPPORTED = "unsupported"
        const val STATE_UNCERTAIN = "uncertain"

        private const val BATCH_SIZE = 10

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()

        fun isPanShareUrl(rawUrl: String): Boolean = DriveCheckUtils.isPanShareUrl(rawUrl)

        fun inferDiskType(rawUrl: String): String = DriveCheckUtils.inferDiskType(rawUrl)
    }
}
