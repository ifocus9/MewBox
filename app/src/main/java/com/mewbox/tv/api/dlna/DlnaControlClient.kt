package com.mewbox.tv.api.dlna

import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaPositionInfo
import com.mewbox.tv.bean.DlnaTransportState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * UPnP AVTransport 1.0 SOAP 1.1 控制客户端：
 * 支持推流起播（含 DIDL-Lite 失败时自动空元数据降级）、播放/暂停/停止、Seek 与状态轮询。
 */
@Singleton
class DlnaControlClient @Inject constructor(
    @Named("dlna") private val client: OkHttpClient,
) {
    suspend fun cast(device: DlnaDevice, media: DlnaCastMedia): Result<Unit> = withContext(Dispatchers.IO) {
        val metadata = DlnaProtocol.buildDidlLiteMetadata(media)
        var setUriResult = setAVTransportURI(device, media.url, metadata)
        if (setUriResult.isFailure && metadata.isNotEmpty()) {
            Timber.d(
                setUriResult.exceptionOrNull(),
                "SetAVTransportURI 携带 DIDL-Lite 失败，降级为空元数据重试: device=%s",
                device.friendlyName,
            )
            setUriResult = setAVTransportURI(device, media.url, "")
        }
        if (setUriResult.isFailure) {
            return@withContext setUriResult
        }

        val playResult = play(device)
        if (playResult.isFailure) {
            return@withContext playResult
        }

        if (media.positionMs > 0L) {
            delay(POST_PLAY_SEEK_DELAY_MS)
            seek(device, media.positionMs).onFailure { err ->
                Timber.d(err, "DLNA 续播 Seek 被忽略: pos=%d", media.positionMs)
            }
        }
        Result.success(Unit)
    }

    suspend fun setAVTransportURI(
        device: DlnaDevice,
        url: String,
        metadata: String,
    ): Result<Unit> = invokeAction(
        device = device,
        action = "SetAVTransportURI",
        arguments = listOf(
            "InstanceID" to "0",
            "CurrentURI" to url,
            "CurrentURIMetaData" to metadata,
        ),
    ).map { Unit }

    suspend fun play(device: DlnaDevice): Result<Unit> = invokeAction(
        device = device,
        action = "Play",
        arguments = listOf(
            "InstanceID" to "0",
            "Speed" to "1",
        ),
    ).map { Unit }

    suspend fun pause(device: DlnaDevice): Result<Unit> = invokeAction(
        device = device,
        action = "Pause",
        arguments = listOf("InstanceID" to "0"),
    ).map { Unit }

    suspend fun stop(device: DlnaDevice): Result<Unit> = invokeAction(
        device = device,
        action = "Stop",
        arguments = listOf("InstanceID" to "0"),
    ).map { Unit }

    suspend fun seek(device: DlnaDevice, positionMs: Long): Result<Unit> = invokeAction(
        device = device,
        action = "Seek",
        arguments = listOf(
            "InstanceID" to "0",
            "Unit" to "REL_TIME",
            "Target" to DlnaProtocol.formatDlnaTime(positionMs.coerceAtLeast(0L)),
        ),
    ).map { Unit }

    suspend fun getPositionInfo(device: DlnaDevice): Result<DlnaPositionInfo> = invokeAction(
        device = device,
        action = "GetPositionInfo",
        arguments = listOf("InstanceID" to "0"),
    ).mapCatching { xml ->
        DlnaProtocol.parsePositionInfoResponse(xml)
            ?: throw IllegalStateException("无法解析远端播放进度")
    }

    suspend fun getTransportInfo(device: DlnaDevice): Result<DlnaTransportState> = invokeAction(
        device = device,
        action = "GetTransportInfo",
        arguments = listOf("InstanceID" to "0"),
    ).map { xml ->
        DlnaProtocol.parseTransportStateResponse(xml)
    }

    private suspend fun invokeAction(
        device: DlnaDevice,
        action: String,
        arguments: List<Pair<String, String>>,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val envelope = DlnaProtocol.buildSoapEnvelope(
                serviceType = device.serviceType,
                action = action,
                arguments = arguments,
            )
            val request = Request.Builder()
                .url(device.controlUrl)
                .header("Content-Type", SOAP_CONTENT_TYPE)
                .header("SOAPACTION", "\"${device.serviceType}#$action\"")
                .post(envelope.toRequestBody(SOAP_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val bodyText = response.body.string()
                if (!response.isSuccessful) {
                    val msg = DlnaProtocol.parseSoapFaultMessage(bodyText, response.code)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                Result.success(bodyText)
            }
        } catch (e: Exception) {
            Timber.d(e, "DLNA SOAP 调用失败: action=%s, device=%s", action, device.friendlyName)
            Result.failure(IllegalStateException(e.message?.takeIf { it.isNotBlank() } ?: "连接投屏设备失败", e))
        }
    }

    private companion object {
        private const val SOAP_CONTENT_TYPE = "text/xml; charset=\"utf-8\""
        private val SOAP_MEDIA_TYPE = SOAP_CONTENT_TYPE.toMediaType()
        private const val POST_PLAY_SEEK_DELAY_MS = 250L
    }
}
