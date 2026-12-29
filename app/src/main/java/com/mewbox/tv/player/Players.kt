package com.mewbox.tv.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.mewbox.tv.bean.TrackPreference
import com.mewbox.tv.player.smb.SmbDataSource
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.CompatFfmpegAudioRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

enum class PlaybackState {
    IDLE,
    BUFFERING,
    READY,
    ENDED,
    ERROR
}

data class PlayerState(
    val playbackState: PlaybackState = PlaybackState.IDLE,
    val isPlaying: Boolean = false,
    val currentPosition: Long = 0L,
    val duration: Long = 0L,
    val bufferedPosition: Long = 0L,
    val errorMessage: String? = null,
    val playUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val title: String = "",
    val speed: Float = 1.0f,
    val resizeMode: Int = 0, // AspectRatioFrameLayout.RESIZE_MODE_FIT
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val networkSpeed: String = "",
    val subtitleTracks: List<PlayerTrack> = emptyList(),
    val audioTracks: List<PlayerTrack> = emptyList(),
    val videoTracks: List<PlayerTrack> = emptyList(),
    val isSubtitleDisabled: Boolean = false,
)

@Singleton
class Players @Inject constructor(
    @ApplicationContext private val context: Context,
    @Named("player") private val playerClient: OkHttpClient,
    private val smbDataSourceFactory: SmbDataSource.Factory,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var progressJob: Job? = null
    private var trafficJob: Job? = null
    private val trafficSpeedMeter = TrafficSpeedMeter()

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    @OptIn(UnstableApi::class)
    val exoPlayer: ExoPlayer = run {
        // 对齐 webhtv / FongMi:
        // 1. 使用 ExoBufferBudget 根据设备可用 RAM 与 largeHeap 堆上限自适应计算缓冲配额（大内存手机最高 512MB，低配电视盒子防 OOM）
        val targetBufferBytes = com.mewbox.tv.player.exo.ExoBufferBudget.getEffectiveTargetBytes(context)
        Timber.d(
            "ExoPlayer 初始化缓冲预算: targetBufferBytes=%d MB, heapMax=%d MB",
            targetBufferBytes / (1024 * 1024),
            Runtime.getRuntime().maxMemory() / (1024 * 1024),
        )
        val loadControl = buildLoadControl(targetBufferBytes)

        // 5. 启用解码器降级容错 + 扩展解码器开启 + 解码器预热（消除首次起播解码器冷启动等待）
        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: androidx.media3.exoplayer.audio.AudioSink,
                eventHandler: Handler,
                eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                out: ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                // 1. 优先装载系统默认的 MediaCodec 硬解渲染器（保证 AAC/AC-3 等低功耗硬解）
                super.buildAudioRenderers(
                    context,
                    extensionRendererMode,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                    out,
                )
                // 2. 挂载 FFmpeg 音频扩展渲染器（保底软解 DTS、TrueHD）
                try {
                    out.add(
                        CompatFfmpegAudioRenderer(
                            context,
                            eventHandler,
                            eventListener,
                            audioSink,
                        ),
                    )
                } catch (t: Throwable) {
                    Timber.w(t, "挂载 FFmpeg 音频软解渲染器失败")
                }
            }
        }.apply {
            setEnableDecoderFallback(true)
            setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            experimentalSetEnableMediaCodecVideoRendererPrewarming(true)
        }

        // Media3 1.9+ 默认开启 WAKE_MODE_LOCAL，但 MewBox 前台全屏已由 FLAG_KEEP_SCREEN_ON 保活且未申请 WAKE_LOCK；
        // 默认 10 秒卡死熔断对网盘 4K Remux 抖动及 HttpEofRecoveryDataSource 断点重连偏紧，适度放宽至 20 秒。
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NONE)
            .setStuckPlayingDetectionTimeoutMs(STUCK_PLAYING_DETECTION_TIMEOUT_MS)
            .build()
        // 关键优化（对齐主流网络播放器与 FongMi）：启用 CLOSEST_SYNC 关键帧吸附寻道。
        // 彻底解决高码率 4K/1080p 网盘长 GOP 视频在进度条快进或历史进度起播时，
        // 因 EXACT 模式强行逐帧解码数百个历史帧导致的解码管线堵塞、0KB/s 假死与黑屏卡住
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        player
    }

    private val trackController = PlayerTrackController(
        playerProvider = { exoPlayer },
        onTracksUpdated = { subtitles, audios, videos, isSubDisabled ->
            _state.update {
                it.copy(
                    subtitleTracks = subtitles,
                    audioTracks = audios,
                    videoTracks = videos,
                    isSubtitleDisabled = isSubDisabled,
                )
            }
        },
    )

    private fun resolveDuration(previousDuration: Long): Long {
        val d = exoPlayer.duration
        return if (d > 0L && d != C.TIME_UNSET) d else previousDuration.coerceAtLeast(0L)
    }

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val mapped = when (playbackState) {
                    Player.STATE_IDLE -> PlaybackState.IDLE
                    Player.STATE_BUFFERING -> PlaybackState.BUFFERING
                    Player.STATE_READY -> PlaybackState.READY
                    Player.STATE_ENDED -> PlaybackState.ENDED
                    else -> PlaybackState.IDLE
                }
                _state.update {
                    it.copy(
                        playbackState = mapped,
                        duration = resolveDuration(it.duration),
                        currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L),
                        bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                    )
                }
                checkProgressPolling()
                checkBufferingPolling(mapped == PlaybackState.BUFFERING)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update {
                    it.copy(
                        isPlaying = isPlaying,
                        currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L),
                        duration = resolveDuration(it.duration),
                    )
                }
                checkProgressPolling()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                _state.update {
                    it.copy(
                        duration = resolveDuration(it.duration),
                        currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L),
                        bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                    )
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                _state.update {
                    it.copy(
                        duration = resolveDuration(it.duration),
                        currentPosition = newPosition.positionMs.coerceAtLeast(0L),
                        bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                    )
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                    )
                ) {
                    _state.update {
                        it.copy(
                            duration = resolveDuration(it.duration),
                            currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L),
                            bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                        )
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                _state.update {
                    it.copy(
                        videoWidth = videoSize.width,
                        videoHeight = videoSize.height,
                    )
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                trackController.onTracksChanged(tracks)
            }

            @OptIn(UnstableApi::class)
            override fun onPlayerError(error: PlaybackException) {
                val stuck = findStuckPlayerException(error)
                if (stuck != null) {
                    Timber.e(
                        error,
                        "ExoPlayer 播放卡死熔断: stuckType=%d, timeoutMs=%d",
                        stuck.stuckType,
                        stuck.timeoutMs,
                    )
                } else {
                    Timber.e(error, "ExoPlayer 播放异常")
                }
                val friendlyMessage = resolveFriendlyErrorMessage(error)
                if (trackController.recoverFromAudioTrackErrorIfOverridden(error)) {
                    return
                }

                _state.update {
                    it.copy(
                        playbackState = PlaybackState.ERROR,
                        errorMessage = friendlyMessage,
                        networkSpeed = "",
                    )
                }
                stopProgressPolling()
                stopBufferingPolling()
                com.mewbox.tv.util.AppToast.show(friendlyMessage)
            }
        })
    }

    /**
     * 汇报主动拦截或外部校验业务异常，重置播放状态机并同步展示提示
     */
    fun reportError(message: String, url: String = "") {
        stopProgressPolling()
        stopBufferingPolling()
        try {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        } catch (e: Exception) {
            Timber.d(e, "reportError 清理播放器状态异常")
        }
        _state.update { buildErrorState(current = it, message = message, url = url) }
        com.mewbox.tv.util.AppToast.show(message)
    }

    @OptIn(UnstableApi::class)
    fun play(
        url: String,
        headers: Map<String, String> = emptyMap(),
        title: String = "",
        startPosition: Long = 0L,
        format: String = "",
    ) {
        if (url.isBlank()) {
            reportError("播放地址为空")
            return
        }

        if (isIsoFormat(url = url, name = title, format = format)) {
            val isoMessage = "检测到该资源为 ISO 原盘镜像，当前内置播放器暂不支持"
            Timber.w("Players: 拦截不支持的 ISO 格式视频流: url=$url, title=$title, format=$format")
            reportError(isoMessage, url)
            return
        }

        try {
            // 1. 净化并装配 OkHttp Headers
            val httpFactory = OkHttpDataSource.Factory(playerClient)
            val sanitized = LinkedHashMap<String, String>()
            var userAgent: String? = null

            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    if (k.equals("User-Agent", ignoreCase = true)) {
                        userAgent = v.trim()
                    } else if (!k.equals("Range", ignoreCase = true)) {
                        sanitized[k.trim()] = v.trim()
                    }
                }
            }
            val effectiveUa = userAgent?.takeIf { it.isNotEmpty() } ?: DEFAULT_USER_AGENT
            // 确保 OkHttp 请求必定携带标准合法 User-Agent，避免网盘防盗链 WAF 识别到 okhttp 客户端阻断/限速
            httpFactory.setUserAgent(effectiveUa)
            if (sanitized.isNotEmpty()) {
                httpFactory.setDefaultRequestProperties(sanitized)
            }

            // 2. 构造支持大文件 MKV / TS 网络流嗅探与关键帧定位的 ExtractorsFactory
            // - setTsExtractorTimestampSearchBytes: TS 流时间戳嗅探范围扩大 10 倍
            // - FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS: 开启 TS DTS 高清音频流支持
            // - 移除 setConstantBitrateSeekingEnabled(true): 严禁对变码率 (VBR) 网盘视频开启常码率寻道，
            //   避免按时间比例计算错误字节偏移造成解复用器陷入非同步数据包引发播放中断挂起
            val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
                .setTsExtractorTimestampSearchBytes(androidx.media3.extractor.ts.TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 10)
                .setTsExtractorFlags(androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)

            val isSmb = url.startsWith(SmbDataSource.SCHEME_PREFIX)
            val upstreamFactory: androidx.media3.datasource.DataSource.Factory = if (isSmb) {
                smbDataSourceFactory
            } else {
                val defaultDataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
                // 移植自 MewPlayer: 注入 HttpEofRecoveryDataSource 自动拦截并重连网盘 unexpected EOF / 302 临时断流
                com.mewbox.tv.player.exo.HttpEofRecoveryDataSource.Factory(defaultDataSourceFactory)
            }
            // 提高网盘/流媒体网络加载异常的最小重试次数（默认 3 次提升至 6 次），增强对网盘 302 调度与瞬时抖动的容忍度
            val loadErrorHandlingPolicy = androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 6)
            val mediaSourceFactory = DefaultMediaSourceFactory(upstreamFactory, extractorsFactory)
                .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)

            val mediaItemBuilder = MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())

            // 智能推断或对齐 MimeType（对齐 FongMi / MewPlayer）
            // 解决本地代理（如 /m3u8-proxy?url=...）或未以 .m3u8 结尾的流媒体链接被误判为 Progressive 从而报 Source error 的问题
            val inferredMimeType = inferMimeType(url, format)
            if (inferredMimeType != null) {
                mediaItemBuilder.setMimeType(inferredMimeType)
            }

            val mediaItem = mediaItemBuilder.build()
            val mediaSource = if (inferredMimeType == MimeTypes.APPLICATION_M3U8) {
                // 深度优化 HLS 起播：
                // 1. setAllowChunklessPreparation(true)：允许无需等待首个分片下载即可准备完成，大幅缩短起播耗时
                // 2. FLAG_ALLOW_NON_IDR_KEYFRAMES：允许直接在非 IDR 关键帧处起播，无需等待下一个完整 IDR 帧
                // 3. exposeCea608WhenMissingDeclarations = false：避免对字幕特征的无谓嗅探开销
                val hlsExtractorFactory = androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(
                    androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
                    /* exposeCea608WhenMissingDeclarations = */ false,
                )
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(upstreamFactory)
                    .setExtractorFactory(hlsExtractorFactory)
                    .setAllowChunklessPreparation(true)
                    .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                    .createMediaSource(mediaItem)
            } else {
                mediaSourceFactory.createMediaSource(mediaItem)
            }

            val effectiveHeaders = LinkedHashMap<String, String>()
            effectiveHeaders["User-Agent"] = effectiveUa
            sanitized.forEach { (k, v) ->
                effectiveHeaders[k] = v
            }

            _state.update {
                it.copy(
                    playbackState = PlaybackState.BUFFERING,
                    isPlaying = false,
                    errorMessage = null,
                    playUrl = url,
                    headers = effectiveHeaders,
                    title = title,
                    currentPosition = startPosition,
                    duration = 0L,
                    bufferedPosition = startPosition,
                    videoWidth = 0,
                    videoHeight = 0,
                    networkSpeed = "0KB/s",
                )
            }
            checkBufferingPolling(true)

            trackController.resetRestoredTypes()
            exoPlayer.setMediaSource(mediaSource, startPosition)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } catch (e: Exception) {
            Timber.e(e, "初始化播放源失败: $url")
            _state.update {
                it.copy(
                    playbackState = PlaybackState.ERROR,
                    errorMessage = "初始化播放源失败: ${e.message}",
                )
            }
        }
    }

    fun pause() {
        exoPlayer.pause()
    }

    fun resume() {
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0L)
        }
        exoPlayer.play()
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) pause() else resume()
    }

    fun seekTo(positionMs: Long) {
        val curDuration = resolveDuration(_state.value.duration)
        val target = if (curDuration > 0L) {
            positionMs.coerceIn(0L, curDuration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        Timber.d("seekTo: requested=%d, target=%d, duration=%d", positionMs, target, curDuration)
        _state.update {
            it.copy(
                playbackState = PlaybackState.BUFFERING,
                currentPosition = target,
                networkSpeed = "0KB/s",
            )
        }
        checkBufferingPolling(true)
        exoPlayer.seekTo(target)
        exoPlayer.play()
    }

    fun seekBy(offsetMs: Long) {
        val current = exoPlayer.currentPosition.coerceAtLeast(0L)
        seekTo(current + offsetMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        exoPlayer.setPlaybackSpeed(speed)
        _state.update { it.copy(speed = speed) }
    }

    fun setResizeMode(mode: Int) {
        _state.update { it.copy(resizeMode = mode) }
    }

    fun stop() {
        stopProgressPolling()
        stopBufferingPolling()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        _state.update { buildStoppedState(it) }
    }

    fun release() {
        stopProgressPolling()
        stopBufferingPolling()
        exoPlayer.release()
    }

    /**
     * 设置当前播放会话（剧集 Key 与已持久化的轨道偏好）。
     * 会在切集或从历史进度进入时被调用。
     */
    fun setPlaybackSession(historyKey: String, preferences: List<TrackPreference>) {
        trackController.setPlaybackSession(historyKey, preferences)
    }

    /**
     * 选中指定轨道（对齐 FongMi TrackSelectionOverride）并更新当前会话偏好
     * @return true 表示切换成功，false 表示目标轨道不受当前设备解码器支持
     */
    fun selectTrack(track: PlayerTrack, onPersist: ((TrackPreference) -> Unit)? = null): Boolean =
        trackController.selectTrack(track, onPersist)

    /**
     * 禁用或开启指定轨道类型（如关闭字幕）
     */
    fun setTrackTypeDisabled(type: Int, disabled: Boolean, onPersist: ((TrackPreference) -> Unit)? = null) {
        trackController.setTrackTypeDisabled(type, disabled, onPersist)
    }

    /**
     * 重置轨道类型到系统自适应默认配置
     */
    fun resetTrackTypeToDefault(type: Int, onPersist: (() -> Unit)? = null) {
        trackController.resetTrackTypeToDefault(type, onPersist)
    }

    private fun checkBufferingPolling(isBuffering: Boolean) {
        if (isBuffering) {
            startBufferingPolling()
        } else {
            stopBufferingPolling()
        }
    }

    private fun startBufferingPolling() {
        if (trafficJob?.isActive == true) return
        trafficSpeedMeter.reset()
        val initialSpeed = trafficSpeedMeter.getSpeed() ?: ""
        _state.update { it.copy(networkSpeed = initialSpeed) }
        trafficJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(1000L)
                val speed = trafficSpeedMeter.getSpeed() ?: ""
                _state.update { it.copy(networkSpeed = speed) }
            }
        }
    }

    private fun stopBufferingPolling() {
        trafficJob?.cancel()
        trafficJob = null
        trafficSpeedMeter.reset()
        _state.update { it.copy(networkSpeed = "") }
    }

    private fun checkProgressPolling() {
        if (exoPlayer.isPlaying) {
            startProgressPolling()
        } else {
            stopProgressPolling()
        }
    }

    private fun startProgressPolling() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive) {
                _state.update {
                    it.copy(
                        currentPosition = exoPlayer.currentPosition.coerceAtLeast(0L),
                        duration = resolveDuration(it.duration),
                        bufferedPosition = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                    )
                }
                delay(500L)
            }
        }
    }

    private fun stopProgressPolling() {
        progressJob?.cancel()
        progressJob = null
    }

    companion object {
        const val DEFAULT_USER_AGENT = PlayerUtils.DEFAULT_USER_AGENT

        internal const val MIN_BUFFER_MS = PlayerUtils.MIN_BUFFER_MS
        internal const val MAX_BUFFER_MS = PlayerUtils.MAX_BUFFER_MS
        internal const val BUFFER_FOR_PLAYBACK_MS = PlayerUtils.BUFFER_FOR_PLAYBACK_MS
        internal const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = PlayerUtils.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
        internal const val BACK_BUFFER_DURATION_MS = PlayerUtils.BACK_BUFFER_DURATION_MS
        internal const val STUCK_PLAYING_DETECTION_TIMEOUT_MS = PlayerUtils.STUCK_PLAYING_DETECTION_TIMEOUT_MS

        @OptIn(UnstableApi::class)
        internal fun findStuckPlayerException(error: Throwable?): StuckPlayerException? =
            PlayerUtils.findStuckPlayerException(error)

        @OptIn(UnstableApi::class)
        internal fun resolveFriendlyErrorMessage(error: PlaybackException): String =
            PlayerUtils.resolveFriendlyErrorMessage(error)

        internal fun buildStoppedState(current: PlayerState): PlayerState =
            PlayerUtils.buildStoppedState(current)

        internal fun buildErrorState(
            current: PlayerState,
            message: String,
            url: String = "",
        ): PlayerState = PlayerUtils.buildErrorState(current, message, url)

        @OptIn(UnstableApi::class)
        internal fun buildLoadControl(targetBufferBytes: Int): androidx.media3.exoplayer.DefaultLoadControl =
            PlayerUtils.buildLoadControl(targetBufferBytes)

        fun inferMimeType(url: String, format: String = ""): String? =
            PlayerUtils.inferMimeType(url, format)

        fun isIsoFormat(url: String, name: String = "", format: String = ""): Boolean =
            PlayerUtils.isIsoFormat(url, name, format)

        fun formatDuration(ms: Long): String =
            PlayerUtils.formatDuration(ms)
    }
}
