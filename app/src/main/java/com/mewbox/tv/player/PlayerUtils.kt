package com.mewbox.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import java.util.Locale

/**
 * 播放器公共纯工具：异常语义映射、LoadControl 缓冲构建、MIME/ISO 嗅探与状态重置构建器。
 */
internal object PlayerUtils {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val MIN_BUFFER_MS = 50_000
    const val MAX_BUFFER_MS = 120_000
    const val BUFFER_FOR_PLAYBACK_MS = 1_000
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000
    const val BACK_BUFFER_DURATION_MS = 0
    const val STUCK_PLAYING_DETECTION_TIMEOUT_MS = 20_000

    @OptIn(UnstableApi::class)
    fun findStuckPlayerException(error: Throwable?): StuckPlayerException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is StuckPlayerException) {
                return current
            }
            val next = current.cause
            if (next === current) break
            current = next
            depth++
        }
        return null
    }

    /**
     * 将 ExoPlayer 异常映射为标准中文可读提示（参考 TV ExoErrorMessageProvider）
     */
    @OptIn(UnstableApi::class)
    fun resolveFriendlyErrorMessage(error: PlaybackException): String {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "解码器初始化失败（当前设备不支持该音视频格式）"
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "当前设备不支持该音视频编码格式"
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED -> "查询设备解码器失败"
            PlaybackException.ERROR_CODE_DECODING_FAILED -> "音视频解码失败"
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> "音频输出轨道初始化失败"
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "音频数据写入失败"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "网络连接失败，请检查网络"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接超时"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "媒体资源请求失败 (${error.message ?: error.errorCodeName})"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "不支持的视频封装格式（如 ISO 原盘镜像等）"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "视频封装格式损坏"
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "视频播放列表解析错误"
            PlaybackException.ERROR_CODE_TIMEOUT -> when (findStuckPlayerException(error)?.stuckType) {
                StuckPlayerException.STUCK_PLAYING_NO_PROGRESS -> "播放画面卡住无响应，请刷新或切换线路"
                StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
                StuckPlayerException.STUCK_BUFFERING_NOT_LOADING -> "缓冲长时间无进展，请刷新或切换线路"
                null -> "播放响应超时"
                else -> "播放状态异常停滞，请刷新重试"
            }
            else -> error.localizedMessage?.takeIf { it.isNotBlank() } ?: "播放错误 (${error.errorCodeName})"
        }
    }

    /**
     * 停止播放后重置单次会话状态，保留用户偏好的倍速与画面拉伸模式，
     * 避免上一次的直连 URL / 请求头 / 错误态残留并泄漏给下一部影片的“媒体信息”面板。
     */
    fun buildStoppedState(current: PlayerState): PlayerState {
        return current.copy(
            playbackState = PlaybackState.IDLE,
            isPlaying = false,
            currentPosition = 0L,
            duration = 0L,
            bufferedPosition = 0L,
            errorMessage = null,
            playUrl = "",
            headers = emptyMap(),
            title = "",
            videoWidth = 0,
            videoHeight = 0,
            networkSpeed = "",
            subtitleTracks = emptyList(),
            audioTracks = emptyList(),
            videoTracks = emptyList(),
            isSubtitleDisabled = false,
        )
    }

    /**
     * 构造错误状态：仅当明确传入当前流 URL 时保留其请求头与标题，
     * 避免无 URL 报错时错误继承上一部影片的直连地址与请求头。
     */
    fun buildErrorState(
        current: PlayerState,
        message: String,
        url: String = "",
    ): PlayerState {
        val sameStream = url.isNotEmpty() && url == current.playUrl
        return current.copy(
            playbackState = PlaybackState.ERROR,
            isPlaying = false,
            errorMessage = message,
            playUrl = url,
            headers = if (sameStream) current.headers else emptyMap(),
            title = if (sameStream) current.title else "",
            networkSpeed = "",
        )
    }

    /**
     * 构造播放器缓冲控制器：
     * - bufferForPlaybackMs=1000ms：首帧缓冲够 1 秒立即出画，配合解码器预热实现秒开
     * - bufferForPlaybackAfterRebufferMs=5000ms：遇网盘抖动重缓冲后蓄满 5 秒再恢复，避免“播 1 秒卡 3 秒”
     * - minBufferMs=50_000 / maxBufferMs=120_000：在 50~120 秒区间持续拉流，保持网盘长连接稳定
     * - setBackBuffer(0, false)：对齐 webhtv 默认关闭后向回退缓存，防止 4K Remux 历史关键帧挤占 targetBufferBytes，将内存配额全量留给前向预读
     * - setPrioritizeTimeOverSizeThresholds(false)：以字节预算为硬天花板，避免高码率原盘撑爆堆内存引发 OOM
     */
    @OptIn(UnstableApi::class)
    fun buildLoadControl(targetBufferBytes: Int): DefaultLoadControl {
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .setTargetBufferBytes(targetBufferBytes)
            .setBackBuffer(
                /* backBufferDurationMs = */ BACK_BUFFER_DURATION_MS,
                /* retainBackBufferFromKeyframe = */ false,
            )
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    /**
     * 智能推断媒体流 MIME 类型（对齐 FongMi / MewPlayer MpvLifecycleCoordinator）
     * 解决 Node.js 本地代理 (/m3u8-proxy?url=...) 及 URL 参数带 .m3u8 等无直接文件后缀链接的识别问题
     */
    fun inferMimeType(url: String, format: String = ""): String? {
        val f = format.trim().lowercase(Locale.ROOT)
        if (f == "hls" || f == "m3u8") return MimeTypes.APPLICATION_M3U8
        if (f == "dash" || f == "mpd") return MimeTypes.APPLICATION_MPD
        if (f == "ss" || f == "ism") return MimeTypes.APPLICATION_SS
        if (f == "rtsp") return MimeTypes.APPLICATION_RTSP

        val lower = url.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains(".m3u8") || lower.contains("/m3u8-proxy") || lower.contains(".m3u") ||
                isProxyM3u8(url) ->
                MimeTypes.APPLICATION_M3U8
            lower.contains(".mpd") ->
                MimeTypes.APPLICATION_MPD
            lower.contains(".ism") ->
                MimeTypes.APPLICATION_SS
            lower.startsWith("rtsp://") ->
                MimeTypes.APPLICATION_RTSP
            else -> null
        }
    }

    private fun isProxyM3u8(url: String): Boolean {
        if (!url.contains("/proxy") && !url.contains("/m3u8-proxy")) return false
        return try {
            val raw = if (url.contains("://")) url.substringAfter("://").substringAfter('/', "") else url
            val segments = raw.split('/', '?', '&', '=').filter { it.length > 15 }
            segments.any { segment ->
                val clean = segment.substringBefore(".m3u8")
                val decoded = try {
                    try {
                        String(java.util.Base64.getUrlDecoder().decode(clean), Charsets.UTF_8)
                    } catch (_: Exception) {
                        String(java.util.Base64.getDecoder().decode(clean), Charsets.UTF_8)
                    }
                } catch (_: Throwable) {
                    try {
                        java.net.URLDecoder.decode(clean, "UTF-8")
                    } catch (_: Throwable) { "" }
                }
                decoded.contains(".m3u8", ignoreCase = true) || decoded.contains("#EXTM3U", ignoreCase = true)
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 判定是否为光盘镜像格式（ISO / DVD / Blu-ray 原盘）
     * 对齐 FongMi / MewPlayer MpvLifecycleCoordinator 的 isLikelyIso 规则，
     * 并结合 URL、剧集名称及 Format/MimeType 多维判定
     */
    fun isIsoFormat(url: String, name: String = "", format: String = ""): Boolean {
        val f = format.trim().lowercase(Locale.ROOT)
        if (f == "iso" || f.contains("iso") || f.contains("bluray") || f.contains("dvd") || f.contains("udf")) return true

        val n = name.trim().lowercase(Locale.ROOT)
        if (n.endsWith(".iso") || n.contains(".iso.") || n.contains(".iso ") || n.contains(".iso-") || n.contains(".iso_")) return true

        val u = url.trim().lowercase(Locale.ROOT)
        if (u.startsWith("webhtv-dvdiso://") || u.startsWith("dvd://") || u.startsWith("bd://")) return true
        val cleanUrl = u.substringBefore('?').substringBefore('#')
        if (cleanUrl.endsWith(".iso")) return true
        if (u.contains(".iso?") || u.contains(".iso&") || u.contains(".iso#") || u.contains("/iso/")) return true

        return false
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = ms / 1000
        val seconds = totalSeconds % 60
        val minutes = (totalSeconds / 60) % 60
        val hours = totalSeconds / 3600
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }
}
