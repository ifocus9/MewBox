package com.mewbox.tv.player.smb

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.mewbox.tv.api.smb.SmbClientManager
import com.mewbox.tv.api.smb.SmbConfigRepository
import com.mewbox.tv.api.smb.SmbPlaybackHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * 内部 SMB 视频 URI 契约。
 */
data class SmbMediaLocator(
    val connectionId: String,
    val shareName: String,
    val remotePath: String,
)

/**
 * 零拷贝 Media3 [DataSource] 实现：
 * 将 ExoPlayer 的读取与任意 Seek 偏移直接映射为 SMB2/3 随机字节读取，
 * 无需先下载整部视频，也无需启用本地 HTTP 代理端口。
 */
@UnstableApi
class SmbDataSource(
    private val configRepository: SmbConfigRepository,
    private val clientManager: SmbClientManager,
) : BaseDataSource(/* isNetwork = */ true) {

    private var uri: Uri? = null
    private var handle: SmbPlaybackHandle? = null
    private var opened = false
    private var position = 0L
    private var bytesRemaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)

        val locator = parseUri(dataSpec.uri)
            ?: throw IOException("无效的 SMB 播放地址: ${dataSpec.uri}")

        val config = runBlocking(Dispatchers.IO) {
            configRepository.getConnection(locator.connectionId)
        } ?: throw IOException("找不到 SMB 连接配置: ${locator.connectionId}")

        val openedHandle = try {
            clientManager.openPlaybackHandle(config, locator.shareName, locator.remotePath)
        } catch (e: Exception) {
            Timber.e(e, "打开 SMB 视频流失败: ${locator.shareName}\\${locator.remotePath}")
            throw IOException("无法读取电脑视频文件: ${e.message}", e)
        }

        handle = openedHandle
        val fileLength = openedHandle.length
        if (dataSpec.position > fileLength) {
            close()
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        position = dataSpec.position
        val availableFromPos = (fileLength - dataSpec.position).coerceAtLeast(0L)
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            min(dataSpec.length, availableFromPos)
        } else {
            availableFromPos
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val activeHandle = handle ?: return C.RESULT_END_OF_INPUT

        val toRead = min(length.toLong(), bytesRemaining).toInt()
        val read = try {
            activeHandle.read(buffer, position, offset, toRead)
        } catch (e: Exception) {
            Timber.e(e, "SMB 读取异常: offset=$position, len=$toRead")
            throw IOException("读取 SMB 视频流中断: ${e.message}", e)
        }
        if (read <= 0) return C.RESULT_END_OF_INPUT

        position += read
        bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        val activeHandle = handle
        handle = null
        if (activeHandle != null) {
            runCatching { activeHandle.close() }
        }
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    @Singleton
    class Factory @Inject constructor(
        private val configRepository: SmbConfigRepository,
        private val clientManager: SmbClientManager,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = SmbDataSource(configRepository, clientManager)
    }

    companion object {
        const val SCHEME = "mewbox-smb"
        const val SCHEME_PREFIX = "mewbox-smb://"

        fun buildUri(connectionId: String, shareName: String, remotePath: String): String {
            return Uri.Builder()
                .scheme(SCHEME)
                .authority(connectionId)
                .appendQueryParameter("share", shareName)
                .appendQueryParameter("path", remotePath)
                .build()
                .toString()
        }

        fun parseUri(uri: Uri): SmbMediaLocator? {
            if (uri.scheme != SCHEME) return null
            val connectionId = uri.authority?.takeIf { it.isNotBlank() } ?: return null
            val share = uri.getQueryParameter("share")?.takeIf { it.isNotBlank() } ?: return null
            val path = uri.getQueryParameter("path")?.takeIf { it.isNotBlank() } ?: return null
            return SmbMediaLocator(
                connectionId = connectionId,
                shareName = share,
                remotePath = path,
            )
        }
    }
}
