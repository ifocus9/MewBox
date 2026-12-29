package com.mewbox.tv.domain.smb

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.mewbox.tv.api.smb.SmbClientManager
import com.mewbox.tv.api.smb.SmbConfigRepository
import com.mewbox.tv.api.smb.SmbLanScanner
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbDiscoveredHost
import com.mewbox.tv.bean.SmbFileItem
import com.mewbox.tv.bean.SmbLastLocation
import com.mewbox.tv.bean.SmbTransferDirection
import com.mewbox.tv.bean.SmbTransferStatus
import com.mewbox.tv.bean.SmbTransferTask
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SMB 局域网共享业务仓储：
 * 统一编排连接管理、目录浏览、文件操作及带进度/取消控制的双向传输队列。
 */
@Singleton
class SmbRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val configRepository: SmbConfigRepository,
    private val clientManager: SmbClientManager,
    private val lanScanner: SmbLanScanner,
) {
    private val transferScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _transferTasks = MutableStateFlow<List<SmbTransferTask>>(emptyList())
    val transferTasks: StateFlow<List<SmbTransferTask>> = _transferTasks.asStateFlow()

    val connectionsFlow: Flow<List<SmbConnectionConfig>> = configRepository.connectionsFlow

    suspend fun getConnections(): List<SmbConnectionConfig> = configRepository.getConnections()

    suspend fun getConnection(id: String): SmbConnectionConfig? = configRepository.getConnection(id)

    suspend fun upsertConnection(config: SmbConnectionConfig) = configRepository.upsertConnection(config)

    suspend fun deleteConnection(id: String) = configRepository.deleteConnection(id)

    suspend fun getLastLocation(connectionId: String): SmbLastLocation? =
        configRepository.getLastLocation(connectionId)

    suspend fun saveLastLocation(connectionId: String, shareName: String, path: String) =
        configRepository.saveLastLocation(connectionId, shareName, path)

    suspend fun clearLastLocation(connectionId: String) =
        configRepository.clearLastLocation(connectionId)

    suspend fun testConnection(config: SmbConnectionConfig): Result<List<String>> =
        clientManager.testConnection(config)

    fun scanLanHosts(): Flow<List<SmbDiscoveredHost>> = lanScanner.scanHosts()

    suspend fun listShares(connectionId: String): List<String> {
        val config = requireConnection(connectionId)
        return clientManager.listShares(config)
    }

    suspend fun listDirectory(
        connectionId: String,
        shareName: String,
        dirPath: String,
    ): List<SmbFileItem> {
        val config = requireConnection(connectionId)
        return clientManager.listDirectory(config, shareName, dirPath)
    }

    suspend fun createDirectory(
        connectionId: String,
        shareName: String,
        parentPath: String,
        folderName: String,
    ) {
        val config = requireConnection(connectionId)
        clientManager.createDirectory(config, shareName, parentPath, folderName)
    }

    suspend fun createTextFile(
        connectionId: String,
        shareName: String,
        parentPath: String,
        fileName: String,
        content: String = "",
    ): SmbFileItem {
        val config = requireConnection(connectionId)
        return clientManager.createTextFile(config, shareName, parentPath, fileName, content)
    }

    suspend fun readTextFile(
        connectionId: String,
        shareName: String,
        remotePath: String,
    ): String {
        val config = requireConnection(connectionId)
        return clientManager.readTextFile(config, shareName, remotePath)
    }

    suspend fun writeTextFile(
        connectionId: String,
        shareName: String,
        remotePath: String,
        content: String,
    ) {
        val config = requireConnection(connectionId)
        clientManager.writeTextFile(config, shareName, remotePath, content)
    }

    suspend fun renameEntry(
        connectionId: String,
        shareName: String,
        oldPath: String,
        newName: String,
        isDirectory: Boolean,
    ) {
        val config = requireConnection(connectionId)
        clientManager.renameEntry(config, shareName, oldPath, newName, isDirectory)
    }

    suspend fun deleteEntry(
        connectionId: String,
        shareName: String,
        path: String,
        isDirectory: Boolean,
    ) {
        val config = requireConnection(connectionId)
        clientManager.deleteEntry(config, shareName, path, isDirectory)
    }

    /**
     * 一键下载到手机 `Downloads/MewBox/`。
     */
    fun downloadToDefaultFolder(
        connectionId: String,
        shareName: String,
        item: SmbFileItem,
        onFinished: (Result<String>) -> Unit = {},
    ): String {
        val taskId = UUID.randomUUID().toString()
        val initialTask = SmbTransferTask(
            id = taskId,
            fileName = item.name,
            direction = SmbTransferDirection.DOWNLOAD,
            transferredBytes = 0L,
            totalBytes = item.size,
            savedLocationHint = "Downloads/MewBox/${item.name}",
        )
        enqueueTask(initialTask)

        val job = transferScope.launch {
            val config = configRepository.getConnection(connectionId)
            if (config == null) {
                markTaskFailed(taskId, "SMB 连接配置不存在")
                onFinished(Result.failure(IllegalStateException("SMB 连接配置不存在")))
                return@launch
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                downloadViaMediaStore(taskId, config, shareName, item, onFinished)
            } else {
                downloadViaLegacyFile(taskId, config, shareName, item, onFinished)
            }
        }
        activeJobs[taskId] = job
        job.invokeOnCompletion { activeJobs.remove(taskId) }
        return taskId
    }

    /**
     * 另存为到用户通过 SAF 选择的指定 Uri。
     */
    fun downloadToUri(
        connectionId: String,
        shareName: String,
        item: SmbFileItem,
        targetUri: Uri,
        onFinished: (Result<String>) -> Unit = {},
    ): String {
        val taskId = UUID.randomUUID().toString()
        val displayHint = resolveDisplayName(targetUri) ?: item.name
        val initialTask = SmbTransferTask(
            id = taskId,
            fileName = item.name,
            direction = SmbTransferDirection.DOWNLOAD,
            transferredBytes = 0L,
            totalBytes = item.size,
            savedLocationHint = displayHint,
        )
        enqueueTask(initialTask)

        val job = transferScope.launch {
            val config = configRepository.getConnection(connectionId)
            if (config == null) {
                markTaskFailed(taskId, "SMB 连接配置不存在")
                onFinished(Result.failure(IllegalStateException("SMB 连接配置不存在")))
                return@launch
            }
            try {
                val out = context.contentResolver.openOutputStream(targetUri)
                    ?: throw IOException("无法打开目标文件写入流")
                val progressTracker = ProgressTracker(taskId)
                out.use { stream ->
                    clientManager.downloadFile(config, shareName, item.path, stream) { transferred, total ->
                        progressTracker.report(transferred, total)
                    }
                }
                markTaskCompleted(taskId, item.size)
                onFinished(Result.success(displayHint))
            } catch (e: CancellationException) {
                markTaskCancelled(taskId)
                throw e
            } catch (e: Exception) {
                Timber.e(e, "SMB 另存为下载失败: ${item.path}")
                val msg = e.message ?: "下载失败"
                markTaskFailed(taskId, msg)
                onFinished(Result.failure(e))
            }
        }
        activeJobs[taskId] = job
        job.invokeOnCompletion { activeJobs.remove(taskId) }
        return taskId
    }

    /**
     * 批量上传手机本地文件到当前 SMB 目录。
     */
    fun uploadFromUris(
        connectionId: String,
        shareName: String,
        remoteDirPath: String,
        uris: List<Uri>,
        onEachCompleted: () -> Unit = {},
    ) {
        if (uris.isEmpty()) return
        uris.forEach { uri ->
            val fileName = resolveDisplayName(uri) ?: "upload_${System.currentTimeMillis()}"
            val fileSize = resolveFileSize(uri)
            val taskId = UUID.randomUUID().toString()
            enqueueTask(
                SmbTransferTask(
                    id = taskId,
                    fileName = fileName,
                    direction = SmbTransferDirection.UPLOAD,
                    transferredBytes = 0L,
                    totalBytes = fileSize,
                    savedLocationHint = "$shareName/${SmbClientManager.joinSmbPath(remoteDirPath, fileName)}",
                ),
            )
            val job = transferScope.launch {
                val config = configRepository.getConnection(connectionId)
                if (config == null) {
                    markTaskFailed(taskId, "SMB 连接配置不存在")
                    return@launch
                }
                try {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("无法读取所选文件")
                    val progressTracker = ProgressTracker(taskId)
                    input.use { stream ->
                        clientManager.uploadFile(
                            config = config,
                            shareName = shareName,
                            remoteDirPath = remoteDirPath,
                            fileName = fileName,
                            inputStream = stream,
                            totalBytes = fileSize,
                        ) { transferred, total ->
                            progressTracker.report(transferred, total)
                        }
                    }
                    markTaskCompleted(taskId, fileSize)
                    onEachCompleted()
                } catch (e: CancellationException) {
                    markTaskCancelled(taskId)
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "SMB 上传失败: $fileName")
                    markTaskFailed(taskId, e.message ?: "上传失败")
                }
            }
            activeJobs[taskId] = job
            job.invokeOnCompletion { activeJobs.remove(taskId) }
        }
    }

    fun cancelTransfer(taskId: String) {
        activeJobs[taskId]?.cancel()
        markTaskCancelled(taskId)
    }

    fun clearFinishedTransfers() {
        _transferTasks.update { list ->
            list.filter { it.status == SmbTransferStatus.RUNNING }
        }
    }

    private suspend fun downloadViaMediaStore(
        taskId: String,
        config: SmbConnectionConfig,
        shareName: String,
        item: SmbFileItem,
        onFinished: (Result<String>) -> Unit,
    ) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, item.name)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MewBox")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } else {
            null
        } ?: run {
            markTaskFailed(taskId, "无法在 Downloads/MewBox 创建目标文件")
            onFinished(Result.failure(IOException("MediaStore 插入失败")))
            return
        }

        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("无法打开下载输出流")
            val tracker = ProgressTracker(taskId)
            out.use { stream ->
                clientManager.downloadFile(config, shareName, item.path, stream) { transferred, total ->
                    tracker.report(transferred, total)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
            val savedPath = "Downloads/MewBox/${item.name}"
            markTaskCompleted(taskId, item.size)
            onFinished(Result.success(savedPath))
        } catch (e: CancellationException) {
            runCatching { resolver.delete(uri, null, null) }
            markTaskCancelled(taskId)
            throw e
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Timber.e(e, "SMB 下载到 Downloads/MewBox 失败: ${item.path}")
            markTaskFailed(taskId, e.message ?: "下载失败")
            onFinished(Result.failure(e))
        }
    }

    private suspend fun downloadViaLegacyFile(
        taskId: String,
        config: SmbConnectionConfig,
        shareName: String,
        item: SmbFileItem,
        onFinished: (Result<String>) -> Unit,
    ) {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        val targetDir = File(baseDir, "MewBox").apply { mkdirs() }
        val targetFile = uniqueFile(targetDir, item.name)
        try {
            val tracker = ProgressTracker(taskId)
            targetFile.outputStream().use { stream ->
                clientManager.downloadFile(config, shareName, item.path, stream) { transferred, total ->
                    tracker.report(transferred, total)
                }
            }
            markTaskCompleted(taskId, item.size)
            onFinished(Result.success(targetFile.absolutePath))
        } catch (e: CancellationException) {
            runCatching { targetFile.delete() }
            markTaskCancelled(taskId)
            throw e
        } catch (e: Exception) {
            runCatching { targetFile.delete() }
            Timber.e(e, "SMB 兼容目录下载失败: ${item.path}")
            markTaskFailed(taskId, e.message ?: "下载失败")
            onFinished(Result.failure(e))
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIdx = fileName.lastIndexOf('.')
        val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private suspend fun requireConnection(connectionId: String): SmbConnectionConfig {
        return configRepository.getConnection(connectionId)
            ?: throw IllegalStateException("找不到 SMB 连接配置")
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun resolveFileSize(uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else 0L
                } else {
                    0L
                }
            }
        }.getOrNull() ?: 0L
    }

    private fun enqueueTask(task: SmbTransferTask) {
        _transferTasks.update { list -> listOf(task) + list.take(MAX_HISTORY_TASKS - 1) }
    }

    private fun markTaskCompleted(taskId: String, fallbackTotal: Long) {
        _transferTasks.update { list ->
            list.map { task ->
                if (task.id != taskId) {
                    task
                } else {
                    val finalTotal = task.totalBytes.takeIf { it > 0 } ?: task.transferredBytes.coerceAtLeast(fallbackTotal)
                    task.copy(
                        transferredBytes = finalTotal,
                        totalBytes = finalTotal,
                        speedBytesPerSec = 0L,
                        status = SmbTransferStatus.COMPLETED,
                    )
                }
            }
        }
    }

    private fun markTaskFailed(taskId: String, error: String) {
        _transferTasks.update { list ->
            list.map { task ->
                if (task.id == taskId) {
                    task.copy(
                        speedBytesPerSec = 0L,
                        status = SmbTransferStatus.FAILED,
                        errorMessage = error,
                    )
                } else {
                    task
                }
            }
        }
    }

    private fun markTaskCancelled(taskId: String) {
        _transferTasks.update { list ->
            list.map { task ->
                if (task.id == taskId && task.status == SmbTransferStatus.RUNNING) {
                    task.copy(
                        speedBytesPerSec = 0L,
                        status = SmbTransferStatus.CANCELLED,
                    )
                } else {
                    task
                }
            }
        }
    }

    private inner class ProgressTracker(private val taskId: String) {
        private var lastEmitMs = 0L
        private var lastBytes = 0L

        fun report(transferred: Long, total: Long) {
            val now = System.currentTimeMillis()
            val elapsed = now - lastEmitMs
            if (lastEmitMs != 0L && elapsed < PROGRESS_THROTTLE_MS && transferred < total) {
                return
            }
            val speed = if (lastEmitMs == 0L || elapsed <= 0L) {
                0L
            } else {
                ((transferred - lastBytes).coerceAtLeast(0L) * 1000L) / elapsed
            }
            lastEmitMs = now
            lastBytes = transferred
            _transferTasks.update { list ->
                list.map { task ->
                    if (task.id == taskId && task.status == SmbTransferStatus.RUNNING) {
                        task.copy(
                            transferredBytes = transferred,
                            totalBytes = total.coerceAtLeast(task.totalBytes),
                            speedBytesPerSec = speed,
                        )
                    } else {
                        task
                    }
                }
            }
        }
    }

    companion object {
        private const val PROGRESS_THROTTLE_MS = 200L
        private const val MAX_HISTORY_TASKS = 20
    }
}
