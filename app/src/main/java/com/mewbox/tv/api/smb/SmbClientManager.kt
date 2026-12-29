package com.mewbox.tv.api.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbFileItem
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * 供 ExoPlayer 随机读取使用的独立 SMB 文件句柄。
 * 每个播放器实例独占连接与会话，不与文件浏览会话混用。
 */
class SmbPlaybackHandle internal constructor(
    private val client: SMBClient,
    private val connection: Connection,
    private val session: Session,
    private val share: DiskShare,
    private val file: File,
    val length: Long,
) : Closeable {

    fun read(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
        return file.read(buffer, fileOffset, bufferOffset, length)
    }

    override fun close() {
        runCatching { file.close() }.onFailure { Timber.w(it, "关闭 SMB 播放文件句柄异常") }
        runCatching { share.close() }.onFailure { Timber.w(it, "关闭 SMB 播放共享异常") }
        runCatching { session.close() }.onFailure { Timber.w(it, "关闭 SMB 播放会话异常") }
        runCatching { connection.close() }.onFailure { Timber.w(it, "关闭 SMB 播放连接异常") }
        runCatching { client.close() }.onFailure { Timber.w(it, "关闭 SMB 客户端异常") }
    }
}

/**
 * 基于 SMBJ + DCERPC 的 SMB 2.0~3.1.1 协议管理器。
 *
 * 注意：仅向 [SmbConfig] 注入 [BCSecurityProvider]，绝不全局注册 BouncyCastle，
 * 避免干扰 Android 原生 Conscrypt / OkHttp HTTPS TLS 握手。
 */
@Singleton
class SmbClientManager @Inject constructor() {

    private val smbConfig: SmbConfig by lazy {
        SmbConfig.builder()
            .withSecurityProvider(BCSecurityProvider())
            .withTimeout(15, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .withMultiProtocolNegotiate(true)
            .build()
    }

    private fun createClient(): SMBClient = SMBClient(smbConfig)

    private fun buildAuthContext(config: SmbConnectionConfig, useAnonymousFallback: Boolean = false): AuthenticationContext {
        if (config.isGuest || (config.username.isBlank() && config.password.isBlank())) {
            return if (useAnonymousFallback) AuthenticationContext.anonymous() else AuthenticationContext.guest()
        }
        return AuthenticationContext(
            config.username.trim(),
            config.password.toCharArray(),
            config.domain.trim().ifBlank { null },
        )
    }

    private fun authenticateSession(connection: Connection, config: SmbConnectionConfig): Session {
        val primaryAuth = buildAuthContext(config, useAnonymousFallback = false)
        return try {
            connection.authenticate(primaryAuth)
        } catch (e: Exception) {
            val isImplicitGuest = config.isGuest || (config.username.isBlank() && config.password.isBlank())
            if (isImplicitGuest) {
                Timber.d(e, "Guest 认证失败，尝试 Anonymous 认证")
                connection.authenticate(buildAuthContext(config, useAnonymousFallback = true))
            } else {
                throw e
            }
        }
    }

    private suspend fun <T> withSession(
        config: SmbConnectionConfig,
        block: suspend (Session) -> T,
    ): T = withContext(Dispatchers.IO) {
        require(config.host.isNotBlank()) { "主机地址不能为空" }
        val client = createClient()
        var connection: Connection? = null
        var session: Session? = null
        try {
            connection = client.connect(config.host.trim(), config.port)
            session = authenticateSession(connection, config)
            block(session)
        } finally {
            runCatching { session?.close() }
            runCatching { connection?.close() }
            runCatching { client.close() }
        }
    }

    private suspend fun <T> withDiskShare(
        config: SmbConnectionConfig,
        shareName: String,
        block: suspend (DiskShare) -> T,
    ): T = withSession(config) { session ->
        val normalizedShare = shareName.trim().trim('/', '\\')
        require(normalizedShare.isNotEmpty()) { "共享名不能为空" }
        val share = session.connectShare(normalizedShare) as? DiskShare
            ?: throw IOException("共享 $normalizedShare 不是磁盘共享")
        try {
            block(share)
        } finally {
            runCatching { share.close() }
        }
    }

    /**
     * 测试连接，成功时返回可浏览的共享名列表（若服务器禁止枚举共享，则返回空列表但认证仍视为成功）。
     */
    suspend fun testConnection(config: SmbConnectionConfig): Result<List<String>> = runCatching {
        withSession(config) { session ->
            val explicitShare = config.shareName.trim().trim('/', '\\')
            if (explicitShare.isNotEmpty()) {
                val share = session.connectShare(explicitShare) as? DiskShare
                    ?: throw IOException("无法访问磁盘共享 $explicitShare")
                runCatching { share.close() }
                listOf(explicitShare)
            } else {
                enumerateSharesSafe(session)
            }
        }
    }

    suspend fun listShares(config: SmbConnectionConfig): List<String> {
        val explicitShare = config.shareName.trim().trim('/', '\\')
        if (explicitShare.isNotEmpty()) return listOf(explicitShare)
        return withSession(config) { session ->
            enumerateSharesSafe(session)
        }
    }

    private fun enumerateSharesSafe(session: Session): List<String> {
        return try {
            val transport = SMBTransportFactories.SRVSVC.getTransport(session)
            val serverService = ServerService(transport)
            serverService.shares0
                .mapNotNull { it.netName?.trim() }
                .filter { it.isNotEmpty() && !it.endsWith("$") }
                .distinct()
                .sortedBy { it.lowercase() }
        } catch (e: Exception) {
            Timber.w(e, "枚举 SMB 共享列表失败（可能服务端未开启枚举权限）")
            emptyList()
        }
    }

    suspend fun listDirectory(
        config: SmbConnectionConfig,
        shareName: String,
        dirPath: String,
    ): List<SmbFileItem> = withDiskShare(config, shareName) { share ->
        val normalizedDir = normalizeSmbPath(dirPath)
        share.list(normalizedDir)
            .asSequence()
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { info ->
                val isDir = EnumWithValue.EnumUtils.isSet(
                    info.fileAttributes,
                    FileAttributes.FILE_ATTRIBUTE_DIRECTORY,
                )
                val fullPath = joinSmbPath(normalizedDir, info.fileName)
                SmbFileItem(
                    name = info.fileName,
                    path = fullPath,
                    isDirectory = isDir,
                    size = if (isDir) 0L else info.endOfFile,
                    lastModifiedMs = info.changeTime.toEpochMillis(),
                )
            }
            .toList()
    }

    suspend fun downloadFile(
        config: SmbConnectionConfig,
        shareName: String,
        remotePath: String,
        outputStream: OutputStream,
        onProgress: (transferred: Long, total: Long) -> Unit,
    ) = withDiskShare(config, shareName) { share ->
        val normalizedPath = normalizeSmbPath(remotePath)
        val file = share.openFile(
            normalizedPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
        try {
            val totalSize = file.fileInformation.standardInformation.endOfFile.coerceAtLeast(0L)
            onProgress(0L, totalSize)
            val buffer = ByteArray(TRANSFER_BUFFER_SIZE)
            var offset = 0L
            while (true) {
                coroutineContext.ensureActive()
                val read = file.read(buffer, offset, 0, buffer.size)
                if (read <= 0) break
                outputStream.write(buffer, 0, read)
                offset += read
                onProgress(offset, totalSize)
            }
            outputStream.flush()
        } finally {
            runCatching { file.close() }
        }
    }

    suspend fun uploadFile(
        config: SmbConnectionConfig,
        shareName: String,
        remoteDirPath: String,
        fileName: String,
        inputStream: InputStream,
        totalBytes: Long,
        onProgress: (transferred: Long, total: Long) -> Unit,
    ) = withDiskShare(config, shareName) { share ->
        val targetPath = joinSmbPath(normalizeSmbPath(remoteDirPath), fileName)
        val file = share.openFile(
            targetPath,
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null,
        )
        try {
            onProgress(0L, totalBytes)
            val buffer = ByteArray(TRANSFER_BUFFER_SIZE)
            var offset = 0L
            while (true) {
                coroutineContext.ensureActive()
                val read = inputStream.read(buffer)
                if (read <= 0) break
                var writtenInChunk = 0
                while (writtenInChunk < read) {
                    coroutineContext.ensureActive()
                    val written = file.write(buffer, offset, writtenInChunk, read - writtenInChunk)
                    if (written <= 0L) throw IOException("SMB 写入返回 $written")
                    offset += written
                    writtenInChunk += written.toInt()
                }
                onProgress(offset, totalBytes.coerceAtLeast(offset))
            }
        } finally {
            runCatching { file.close() }
        }
    }

    suspend fun createDirectory(
        config: SmbConnectionConfig,
        shareName: String,
        parentPath: String,
        folderName: String,
    ) = withDiskShare(config, shareName) { share ->
        val cleanName = folderName.trim().trim('/', '\\')
        require(cleanName.isNotEmpty()) { "文件夹名称不能为空" }
        val targetPath = joinSmbPath(normalizeSmbPath(parentPath), cleanName)
        share.mkdir(targetPath)
    }

    /**
     * 在指定目录下创建新文件（默认使用 FILE_CREATE 避免误覆盖已有文件）。
     */
    suspend fun createTextFile(
        config: SmbConnectionConfig,
        shareName: String,
        parentPath: String,
        fileName: String,
        content: String = "",
    ): SmbFileItem = withDiskShare(config, shareName) { share ->
        val cleanName = fileName.trim().trim('/', '\\')
        require(cleanName.isNotEmpty()) { "文件名称不能为空" }
        require(!cleanName.contains('\\') && !cleanName.contains('/')) { "文件名不能包含路径分隔符" }
        val targetPath = joinSmbPath(normalizeSmbPath(parentPath), cleanName)
        val bytes = content.toByteArray(Charsets.UTF_8)
        val file = share.openFile(
            targetPath,
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_CREATE,
            null,
        )
        try {
            if (bytes.isNotEmpty()) {
                writeBytesChunked(file, bytes)
            }
        } finally {
            runCatching { file.close() }
        }
        SmbFileItem(
            name = cleanName,
            path = targetPath,
            isDirectory = false,
            size = bytes.size.toLong(),
            lastModifiedMs = System.currentTimeMillis(),
        )
    }

    /**
     * 读取 SMB 文本文件内容（UTF-8），限制最大读取体积以防内存溢出。
     */
    suspend fun readTextFile(
        config: SmbConnectionConfig,
        shareName: String,
        remotePath: String,
        maxBytes: Long = MAX_TEXT_EDIT_BYTES,
    ): String = withDiskShare(config, shareName) { share ->
        val normalizedPath = normalizeSmbPath(remotePath)
        val file = share.openFile(
            normalizedPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
        try {
            val totalSize = file.fileInformation.standardInformation.endOfFile.coerceAtLeast(0L)
            if (totalSize > maxBytes) {
                throw IOException("文件过大（${totalSize / 1024} KB），暂不支持在线编辑（上限 ${maxBytes / 1024} KB）")
            }
            val output = ByteArrayOutputStream(totalSize.toInt().coerceAtLeast(256))
            val buffer = ByteArray(TRANSFER_BUFFER_SIZE)
            var offset = 0L
            while (true) {
                coroutineContext.ensureActive()
                val read = file.read(buffer, offset, 0, buffer.size)
                if (read <= 0) break
                if (offset + read > maxBytes) {
                    throw IOException("文件过大，暂不支持在线编辑（上限 ${maxBytes / 1024} KB）")
                }
                output.write(buffer, 0, read)
                offset += read
            }
            output.toByteArray().toString(Charsets.UTF_8)
        } finally {
            runCatching { file.close() }
        }
    }

    /**
     * 将文本内容以 UTF-8 覆写保存到指定 SMB 文件。
     */
    suspend fun writeTextFile(
        config: SmbConnectionConfig,
        shareName: String,
        remotePath: String,
        content: String,
    ) = withDiskShare(config, shareName) { share ->
        val normalizedPath = normalizeSmbPath(remotePath)
        val bytes = content.toByteArray(Charsets.UTF_8)
        val file = share.openFile(
            normalizedPath,
            EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            null,
        )
        try {
            if (bytes.isNotEmpty()) {
                writeBytesChunked(file, bytes)
            }
        } finally {
            runCatching { file.close() }
        }
    }

    private suspend fun writeBytesChunked(file: File, bytes: ByteArray) {
        var offset = 0L
        while (offset < bytes.size) {
            coroutineContext.ensureActive()
            val toWrite = minOf(TRANSFER_BUFFER_SIZE, bytes.size - offset.toInt())
            val written = file.write(bytes, offset, offset.toInt(), toWrite)
            if (written <= 0L) throw IOException("SMB 写入返回 $written")
            offset += written
        }
    }

    suspend fun renameEntry(
        config: SmbConnectionConfig,
        shareName: String,
        oldPath: String,
        newName: String,
        isDirectory: Boolean,
    ) = withDiskShare(config, shareName) { share ->
        val cleanNewName = newName.trim().trim('/', '\\')
        require(cleanNewName.isNotEmpty()) { "新名称不能为空" }
        val normalizedOld = normalizeSmbPath(oldPath)
        val parent = parentSmbPath(normalizedOld)
        val newPath = joinSmbPath(parent, cleanNewName)
        if (isDirectory) {
            val dir = share.openDirectory(
                normalizedOld,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
            try {
                dir.rename(newPath, false)
            } finally {
                runCatching { dir.close() }
            }
        } else {
            val file = share.openFile(
                normalizedOld,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
            try {
                file.rename(newPath, false)
            } finally {
                runCatching { file.close() }
            }
        }
    }

    suspend fun deleteEntry(
        config: SmbConnectionConfig,
        shareName: String,
        path: String,
        isDirectory: Boolean,
    ) = withDiskShare(config, shareName) { share ->
        val normalized = normalizeSmbPath(path)
        if (isDirectory) {
            share.rmdir(normalized, true)
        } else {
            share.rm(normalized)
        }
    }

    /**
     * 为 ExoPlayer 打开独占的只读 [SmbPlaybackHandle]，支持任意字节偏移 Seek。
     */
    fun openPlaybackHandle(
        config: SmbConnectionConfig,
        shareName: String,
        remotePath: String,
    ): SmbPlaybackHandle {
        val client = createClient()
        var connection: Connection? = null
        var session: Session? = null
        var share: DiskShare? = null
        var file: File? = null
        try {
            connection = client.connect(config.host.trim(), config.port)
            session = authenticateSession(connection, config)
            val normalizedShare = shareName.trim().trim('/', '\\')
            share = session.connectShare(normalizedShare) as? DiskShare
                ?: throw IOException("共享 $normalizedShare 不是磁盘共享")
            val normalizedPath = normalizeSmbPath(remotePath)
            file = share.openFile(
                normalizedPath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
            val length = file.fileInformation.standardInformation.endOfFile
            return SmbPlaybackHandle(
                client = client,
                connection = connection,
                session = session,
                share = share,
                file = file,
                length = length,
            )
        } catch (e: Exception) {
            runCatching { file?.close() }
            runCatching { share?.close() }
            runCatching { session?.close() }
            runCatching { connection?.close() }
            runCatching { client.close() }
            throw e
        }
    }

    companion object {
        private const val TRANSFER_BUFFER_SIZE = 128 * 1024
        const val MAX_TEXT_EDIT_BYTES = 1024L * 1024L

        fun normalizeSmbPath(path: String): String {
            return path.trim()
                .replace('/', '\\')
                .trim('\\')
        }

        fun joinSmbPath(parent: String, child: String): String {
            val cleanParent = normalizeSmbPath(parent)
            val cleanChild = normalizeSmbPath(child)
            return when {
                cleanParent.isEmpty() -> cleanChild
                cleanChild.isEmpty() -> cleanParent
                else -> "$cleanParent\\$cleanChild"
            }
        }

        fun parentSmbPath(path: String): String {
            val clean = normalizeSmbPath(path)
            val idx = clean.lastIndexOf('\\')
            return if (idx <= 0) "" else clean.substring(0, idx)
        }
    }
}
