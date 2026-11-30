package com.mewbox.tv.api.sync

import com.mewbox.tv.bean.WebDavConfig
import java.io.IOException

sealed interface RemoteFetchResult {
    data class NotModified(val etag: String?) : RemoteFetchResult
    data object NotFound : RemoteFetchResult
    data class Success(val body: String, val etag: String?) : RemoteFetchResult
}

sealed interface RemotePutResult {
    data class Success(val etag: String?) : RemotePutResult
    data object PreconditionFailed : RemotePutResult
    data object Conflict : RemotePutResult
}

sealed class RemoteStorageException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    class AuthException(message: String, cause: Throwable? = null) : RemoteStorageException(message, cause)
    class NotFoundException(message: String, cause: Throwable? = null) : RemoteStorageException(message, cause)
    class RateLimitException(
        val statusCode: Int,
        val retryAfterSeconds: Long?,
        message: String,
        cause: Throwable? = null,
    ) : RemoteStorageException(message, cause)

    class ReadOnlyException(message: String, cause: Throwable? = null) : RemoteStorageException(message, cause)
    class NetworkException(message: String, cause: Throwable? = null) : RemoteStorageException(message, cause)
}

/**
 * 统一云端同步存储契约（首期实现为坚果云优先适配的 WebDAV，后续可扩展 GitHub / D1）。
 */
interface RemoteSyncStorage {
    /** 执行目录探测与读写探针测试，返回可展示的状态摘要文案 */
    suspend fun testConnection(config: WebDavConfig): Result<String>

    /** 确保远端应用子目录（及可选相对子目录如 "backups"）存在 */
    suspend fun ensureDirectory(config: WebDavConfig, relativeSubDir: String = "")

    /** 条件拉取远端文件（支持 If-None-Match -> 304 与 404 识别） */
    suspend fun fetchFile(config: WebDavConfig, relativePath: String, ifNoneMatch: String? = null): RemoteFetchResult

    /** 条件上传远端文件（支持 If-Match -> 412 与 409 冲突识别） */
    suspend fun putFile(
        config: WebDavConfig,
        relativePath: String,
        body: String,
        ifMatch: String? = null,
    ): RemotePutResult

    /** 列出指定子目录下的文件名 */
    suspend fun listFiles(config: WebDavConfig, relativeSubDir: String): List<String>

    /** 删除指定相对路径文件（不存在时静默视为成功） */
    suspend fun deleteFile(config: WebDavConfig, relativePath: String)
}
