package com.mewbox.tv.api.cache

import android.net.Uri as AndroidUri
import coil3.Uri as CoilUri
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import java.util.Locale

/**
 * Coil 3 图片缓存键去噪拦截器。
 *
 * 不少站源（七牛、OSS、COS、S3、CDN 鉴权）的海报地址会携带动态时间戳与签名参数，
 * 导致同一张图在冷启动快照与接口刷新后的完整 URL 不一致，触发重复下载与闪烁。
 * 本拦截器仅重写 `memoryCacheKey` / `diskCacheKey`，实际网络请求仍使用带完整签名的原地址。
 *
 * 为避免误伤以查询参数区分图片的代理或动态接口（如 `/img.php?url=...`），
 * 仅处理路径末段带常见图片扩展名且命中公认易变鉴权参数的 HTTP/HTTPS URL。
 */
object StableImageKeyInterceptor : Interceptor {

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif",
    )

    private val VOLATILE_NAMES = setOf(
        "t", "ts", "_t", "_", "time", "timestamp", "stamp",
        "sign", "signature", "sig", "token", "auth", "auth_key", "authkey", "access_token",
        "e", "expires", "expire", "expiry", "deadline", "keyname", "policy", "key-pair-id",
        "ossaccesskeyid", "security-token",
        "q-sign-algorithm", "q-ak", "q-sign-time", "q-key-time", "q-header-list",
        "q-url-param-list", "q-signature",
        "hdnts", "wstime", "wssecret", "txtime", "txsecret",
        "rand", "random", "nonce",
    )

    // 不使用宽泛的 x-oss- / x-cos-，避免误删 x-oss-process / x-cos-process 等实质图片处理参数
    private val VOLATILE_PREFIXES = listOf(
        "x-amz-",
        "x-oss-signature",
        "x-oss-expires",
        "x-oss-credential",
        "x-oss-date",
        "x-oss-security-token",
        "x-cos-security",
        "x-obs-",
        "x-goog-",
        "x-expires",
        "x-signature",
    )

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (request.diskCacheKey != null || request.memoryCacheKey != null) {
            return chain.proceed()
        }
        val url = when (val data = request.data) {
            is String -> data
            is CoilUri -> data.toString()
            is AndroidUri -> data.toString()
            else -> return chain.proceed()
        }
        val key = stableKey(url) ?: return chain.proceed()
        val updated = request.newBuilder()
            .diskCacheKey(key)
            .memoryCacheKey(key)
            .build()
        return chain.withRequest(updated).proceed()
    }

    /**
     * 剥离图片 URL 中已知的易变签名/时间戳参数以生成稳定缓存键；
     * 不适用或无需去噪时返回 `null`。
     */
    fun stableKey(url: String): String? {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        val fragmentStart = url.indexOf('#', queryStart).let { if (it < 0) url.length else it }
        val path = url.substring(0, queryStart)
        val extension = path.substringAfterLast('/').substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
        if (extension !in IMAGE_EXTENSIONS) return null

        val parts = url.substring(queryStart + 1, fragmentStart)
            .split('&')
            .filter { it.isNotEmpty() }
        val kept = parts.filterNot { part ->
            if (!part.contains('=')) return@filterNot false
            val name = part.substringBefore('=').lowercase(Locale.ROOT)
            name in VOLATILE_NAMES || VOLATILE_PREFIXES.any { name.startsWith(it) }
        }
        if (kept.size == parts.size) return null
        return if (kept.isEmpty()) path else "$path?${kept.joinToString("&")}"
    }
}
