package com.mewbox.tv.api.sync

import com.mewbox.tv.bean.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * 坚果云（Nutstore）优先适配的 WebDAV 存储实现：
 * - 严格禁止对 `/dav/` 服务器根路径发送 `MKCOL`，仅对应用子目录逐级建目录；
 * - 将 `201 / 405 / 301 / 302` 视为目录已就绪；
 * - 使用 UTF-8 Basic 认证，绝不打印密码或 Authorization 请求头。
 */
@Singleton
class WebDavSyncStorage @Inject constructor(
    @Named("webdav") private val client: OkHttpClient,
) : RemoteSyncStorage {

    override suspend fun testConnection(config: WebDavConfig): Result<String> = withContext(Dispatchers.IO) {
        try {
            val baseUrl = parseServerUrl(config.serverUrl)
            val auth = buildAuthHeader(config)
            val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
            if (appDirSegments.isEmpty()) {
                throw RemoteStorageException.NotFoundException("请设置远端同步子目录（如 /MewBox）")
            }

            // 1. 对目标应用目录发 PROPFIND (Depth: 0)，404 时自动逐级 MKCOL 初始化子目录
            val dirUrl = buildUrl(baseUrl, appDirSegments, emptyList(), trailingSlash = true)
            val propfindReq = Request.Builder()
                .url(dirUrl)
                .header("Authorization", auth)
                .header("Depth", "0")
                .method("PROPFIND", PROPFIND_MINIMAL_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()

            var initializedDir = false
            executeRequest(propfindReq).use { resp ->
                when (resp.code) {
                    in 200..299 -> Unit
                    404 -> {
                        ensureDirectoryInternal(baseUrl, auth, appDirSegments)
                        initializedDir = true
                    }
                    401, 403 -> throw RemoteStorageException.AuthException("账号或应用专用密码错误（HTTP ${resp.code}）")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("目录探测失败（HTTP ${resp.code}）")
                }
            }

            // 2. 写入并删除极小读写探针 .mewbox_probe，拦截只读账号静默失败
            val probeSegments = listOf(PROBE_FILE_NAME)
            val probeUrl = buildUrl(baseUrl, appDirSegments, probeSegments, trailingSlash = false)
            val putProbeReq = Request.Builder()
                .url(probeUrl)
                .header("Authorization", auth)
                .put("mewbox-probe".toRequestBody(TEXT_MEDIA_TYPE))
                .build()

            executeRequest(putProbeReq).use { resp ->
                when (resp.code) {
                    in 200..299 -> Unit
                    401 -> throw RemoteStorageException.AuthException("账号或应用专用密码错误（HTTP 401）")
                    403, 405 -> throw RemoteStorageException.ReadOnlyException("WebDAV 目录无写入权限（只读账号或路径不可写）")
                    404 -> throw RemoteStorageException.NotFoundException("WebDAV 远端路径无效（HTTP 404）")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("写入探针失败（HTTP ${resp.code}）")
                }
            }

            val deleteProbeReq = Request.Builder()
                .url(probeUrl)
                .header("Authorization", auth)
                .delete()
                .build()
            executeRequest(deleteProbeReq).use { resp ->
                when (resp.code) {
                    in 200..299, 404 -> Unit
                    401 -> throw RemoteStorageException.AuthException("账号或应用专用密码错误（HTTP 401）")
                    403, 405 -> throw RemoteStorageException.ReadOnlyException("WebDAV 目录无删除权限，请检查权限设置")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("清理探针文件失败（HTTP ${resp.code}）")
                }
            }

            val msg = if (initializedDir) {
                "连接成功（已自动创建 ${WebDavConfigRepository.normalizeRemoteDir(config.remoteDir)} 目录，读写权限正常）"
            } else {
                "连接成功（读写权限正常）"
            }
            Result.success(msg)
        } catch (e: RemoteStorageException) {
            Timber.w("WebDAV 连接测试失败: ${e.message}")
            Result.failure(e)
        } catch (e: Exception) {
            Timber.w(e, "WebDAV 连接测试异常")
            Result.failure(RemoteStorageException.NetworkException("连接失败：${e.message ?: "网络异常"}", e))
        }
    }

    override suspend fun ensureDirectory(config: WebDavConfig, relativeSubDir: String) {
        withContext(Dispatchers.IO) {
            val baseUrl = parseServerUrl(config.serverUrl)
            val auth = buildAuthHeader(config)
            val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
            val subSegments = splitPathSegments(relativeSubDir)
            ensureDirectoryInternal(baseUrl, auth, appDirSegments + subSegments)
        }
    }

    override suspend fun fetchFile(
        config: WebDavConfig,
        relativePath: String,
        ifNoneMatch: String?,
    ): RemoteFetchResult = withContext(Dispatchers.IO) {
        val baseUrl = parseServerUrl(config.serverUrl)
        val auth = buildAuthHeader(config)
        val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
        val fileSegments = splitPathSegments(relativePath)
        val url = buildUrl(baseUrl, appDirSegments, fileSegments, trailingSlash = false)

        val builder = Request.Builder()
            .url(url)
            .header("Authorization", auth)
            .get()
        if (!ifNoneMatch.isNullOrBlank()) {
            builder.header("If-None-Match", ifNoneMatch)
        }

        executeRequest(builder.build()).use { resp ->
            val etag = resp.header("ETag")?.trim()
            when (resp.code) {
                304 -> RemoteFetchResult.NotModified(etag ?: ifNoneMatch)
                404 -> RemoteFetchResult.NotFound
                in 200..299 -> RemoteFetchResult.Success(
                    body = resp.body.string(),
                    etag = etag,
                )
                401, 403 -> throw RemoteStorageException.AuthException("认证失败，请检查账号与应用专用密码（HTTP ${resp.code}）")
                429, 503 -> throw rateLimitFromResponse(resp)
                else -> throw RemoteStorageException.NetworkException("拉取 $relativePath 失败（HTTP ${resp.code}）")
            }
        }
    }

    override suspend fun putFile(
        config: WebDavConfig,
        relativePath: String,
        body: String,
        ifMatch: String?,
    ): RemotePutResult = withContext(Dispatchers.IO) {
        val baseUrl = parseServerUrl(config.serverUrl)
        val auth = buildAuthHeader(config)
        val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
        val fileSegments = splitPathSegments(relativePath)
        val url = buildUrl(baseUrl, appDirSegments, fileSegments, trailingSlash = false)

        val builder = Request.Builder()
            .url(url)
            .header("Authorization", auth)
            .put(body.toRequestBody(JSON_MEDIA_TYPE))
        if (!ifMatch.isNullOrBlank()) {
            builder.header("If-Match", ifMatch)
        }

        executeRequest(builder.build()).use { resp ->
            val etag = resp.header("ETag")?.trim()
            when (resp.code) {
                in 200..299 -> RemotePutResult.Success(etag)
                412 -> RemotePutResult.PreconditionFailed
                409 -> RemotePutResult.Conflict
                401 -> throw RemoteStorageException.AuthException("账号或应用专用密码错误（HTTP 401）")
                403, 405 -> throw RemoteStorageException.ReadOnlyException("WebDAV 无写入权限（HTTP ${resp.code}）")
                404 -> throw RemoteStorageException.NotFoundException("WebDAV 目录或路径不存在（HTTP 404）")
                429, 503 -> throw rateLimitFromResponse(resp)
                else -> throw RemoteStorageException.NetworkException("上传 $relativePath 失败（HTTP ${resp.code}）")
            }
        }
    }

    override suspend fun listFiles(config: WebDavConfig, relativeSubDir: String): List<String> =
        withContext(Dispatchers.IO) {
            val baseUrl = parseServerUrl(config.serverUrl)
            val auth = buildAuthHeader(config)
            val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
            val subSegments = splitPathSegments(relativeSubDir)
            val dirUrl = buildUrl(baseUrl, appDirSegments + subSegments, emptyList(), trailingSlash = true)

            val request = Request.Builder()
                .url(dirUrl)
                .header("Authorization", auth)
                .header("Depth", "1")
                .method("PROPFIND", PROPFIND_MINIMAL_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()

            executeRequest(request).use { resp ->
                when (resp.code) {
                    404 -> return@withContext emptyList()
                    in 200..299 -> parsePropfindFileNames(resp.body.string(), dirUrl.encodedPath)
                    401, 403 -> throw RemoteStorageException.AuthException("列举目录失败（HTTP ${resp.code}）")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("列举目录失败（HTTP ${resp.code}）")
                }
            }
        }

    override suspend fun deleteFile(config: WebDavConfig, relativePath: String) {
        withContext(Dispatchers.IO) {
            val baseUrl = parseServerUrl(config.serverUrl)
            val auth = buildAuthHeader(config)
            val appDirSegments = splitPathSegments(WebDavConfigRepository.normalizeRemoteDir(config.remoteDir))
            val fileSegments = splitPathSegments(relativePath)
            val url = buildUrl(baseUrl, appDirSegments, fileSegments, trailingSlash = false)

            val request = Request.Builder()
                .url(url)
                .header("Authorization", auth)
                .delete()
                .build()

            executeRequest(request).use { resp ->
                when (resp.code) {
                    in 200..299, 404 -> Unit
                    401 -> throw RemoteStorageException.AuthException("账号或应用专用密码错误（HTTP 401）")
                    403, 405 -> throw RemoteStorageException.ReadOnlyException("WebDAV 无删除权限（HTTP ${resp.code}）")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("删除 $relativePath 失败（HTTP ${resp.code}）")
                }
            }
        }
    }

    /**
     * 逐级创建应用子目录：
     * 仅对 [dirSegments] 发起 `MKCOL`，绝不对 [baseUrl] 本身（如坚果云 `/dav/` 根目录）发 `MKCOL`。
     */
    private fun ensureDirectoryInternal(
        baseUrl: HttpUrl,
        auth: String,
        dirSegments: List<String>,
    ) {
        if (dirSegments.isEmpty()) return
        val accumulated = mutableListOf<String>()
        for (segment in dirSegments) {
            accumulated.add(segment)
            val targetUrl = buildUrl(baseUrl, accumulated, emptyList(), trailingSlash = true)
            val req = Request.Builder()
                .url(targetUrl)
                .header("Authorization", auth)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()

            executeRequest(req).use { resp ->
                when (resp.code) {
                    200, 201, 204, 301, 302, 405 -> Unit // 坚果云对已存在目录可能返回 405 或 301/302
                    401, 403 -> throw RemoteStorageException.AuthException("创建目录权限不足或认证失败（HTTP ${resp.code}）")
                    404 -> throw RemoteStorageException.NotFoundException("WebDAV 根路径无效，无法创建子目录（HTTP 404）")
                    429, 503 -> throw rateLimitFromResponse(resp)
                    else -> throw RemoteStorageException.NetworkException("创建目录失败（HTTP ${resp.code}）")
                }
            }
        }
    }

    private fun executeRequest(request: Request): Response {
        try {
            return client.newCall(request).execute()
        } catch (e: UnknownHostException) {
            throw RemoteStorageException.NetworkException("无法解析 WebDAV 服务器域名，请检查网络或地址", e)
        } catch (e: SocketTimeoutException) {
            throw RemoteStorageException.NetworkException("连接 WebDAV 服务器超时，请稍后重试", e)
        } catch (e: SSLException) {
            throw RemoteStorageException.NetworkException("TLS 安全连接失败，请检查服务器证书或系统时间", e)
        } catch (e: IOException) {
            throw RemoteStorageException.NetworkException("网络异常：${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private fun parseServerUrl(raw: String): HttpUrl {
        val trimmed = raw.trim()
        val withTrailing = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        val parsed = withTrailing.toHttpUrlOrNull()
            ?: throw RemoteStorageException.NotFoundException("WebDAV 服务器地址格式无效")
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            throw RemoteStorageException.NotFoundException("WebDAV 地址必须以 https:// 或 http:// 开头")
        }
        return parsed
    }

    private fun buildAuthHeader(config: WebDavConfig): String {
        val user = config.username.trim()
        val pwd = config.password
        if (user.isEmpty() || pwd.isEmpty()) {
            throw RemoteStorageException.AuthException("请填写 WebDAV 用户名与应用专用密码")
        }
        return Credentials.basic(user, pwd, Charsets.UTF_8)
    }

    private fun buildUrl(
        baseUrl: HttpUrl,
        dirSegments: List<String>,
        fileSegments: List<String>,
        trailingSlash: Boolean,
    ): HttpUrl {
        val builder = baseUrl.newBuilder()
        for (segment in dirSegments) {
            builder.addPathSegment(segment)
        }
        for (segment in fileSegments) {
            builder.addPathSegment(segment)
        }
        if (trailingSlash) {
            builder.addPathSegment("")
        }
        return builder.build()
    }

    private fun rateLimitFromResponse(response: Response): RemoteStorageException.RateLimitException {
        val retryAfterSec = parseRetryAfterSeconds(response.header("Retry-After"))
        val code = response.code
        val msg = if (retryAfterSec != null) {
            "坚果云请求频繁（HTTP $code），建议 ${retryAfterSec}s 后重试"
        } else {
            "坚果云请求频繁（HTTP $code），已触发限流保护"
        }
        return RemoteStorageException.RateLimitException(
            statusCode = code,
            retryAfterSeconds = retryAfterSec,
            message = msg,
        )
    }

    companion object {
        private const val PROBE_FILE_NAME = ".mewbox_probe"
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()
        private val PROPFIND_MINIMAL_BODY =
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

        private val HREF_REGEX = Regex("""<(?:\w+:)?href[^>]*>(.*?)</(?:\w+:)?href>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        internal fun splitPathSegments(path: String): List<String> =
            path.trim()
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        internal fun parseRetryAfterSeconds(header: String?, nowEpochMs: Long = System.currentTimeMillis()): Long? {
            val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            raw.toLongOrNull()?.let { seconds ->
                return seconds.coerceAtLeast(1L)
            }
            return runCatching {
                val targetMs = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
                val diffSeconds = (targetMs - nowEpochMs + 999L) / 1000L
                diffSeconds.coerceAtLeast(1L)
            }.getOrNull()
        }

        internal fun parsePropfindFileNames(xml: String, dirEncodedPath: String): List<String> {
            val normalizedDir = dirEncodedPath.trimEnd('/').lowercase(Locale.ROOT)
            val result = LinkedHashSet<String>()
            for (match in HREF_REGEX.findAll(xml)) {
                val rawHref = match.groupValues[1].trim()
                if (rawHref.isEmpty()) continue
                val pathOnly = rawHref.toHttpUrlOrNull()?.encodedPath ?: rawHref
                val trimmed = pathOnly.trimEnd('/')
                if (trimmed.lowercase(Locale.ROOT) == normalizedDir) continue
                if (rawHref.endsWith("/")) continue
                val lastSegment = trimmed.substringAfterLast('/')
                if (lastSegment.isNotBlank()) {
                    val decoded = runCatching { URLDecoder.decode(lastSegment, "UTF-8") }
                        .getOrDefault(lastSegment)
                    result.add(decoded)
                }
            }
            return result.toList()
        }
    }
}
