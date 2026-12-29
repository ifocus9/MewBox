package com.mewbox.tv.domain.dlna

import com.mewbox.tv.api.dlna.DlnaControlClient
import com.mewbox.tv.api.dlna.DlnaDiscoveryClient
import com.mewbox.tv.api.dlna.DlnaUrlRewriter
import com.mewbox.tv.api.net.LanAddressResolver
import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaTransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * DLNA 投屏全局状态快照
 */
data class DlnaCastState(
    val devices: List<DlnaDevice> = emptyList(),
    val isScanning: Boolean = false,
    val hasScannedOnce: Boolean = false,
    val connectingDeviceId: String? = null,
    val activeDevice: DlnaDevice? = null,
    val activeMediaTitle: String = "",
    val activeMediaUrl: String = "",
    val activeRawMediaUrl: String = "",
    val transportState: DlnaTransportState = DlnaTransportState.IDLE,
    val remotePositionMs: Long = 0L,
    val remoteDurationMs: Long = 0L,
    val errorMessage: String? = null,
) {
    val isCasting: Boolean
        get() = activeDevice != null
}

/**
 * DLNA 投屏业务编排器：
 * 管理设备扫描生命周期、播放地址局域网化改写、远端播控以及状态轮询同步。
 */
@Singleton
class DlnaCastManager internal constructor(
    private val discoverDevices: (Long) -> Flow<DlnaDevice>,
    private val controlClient: DlnaControlClient,
    private val keepAlive: DlnaCastKeepAlive,
    private val lanIpProvider: () -> String?,
) {
    @Inject
    constructor(
        discoveryClient: DlnaDiscoveryClient,
        controlClient: DlnaControlClient,
        keepAlive: DlnaCastKeepAlive,
    ) : this(
        discoverDevices = discoveryClient::discoverDevices,
        controlClient = controlClient,
        keepAlive = keepAlive,
        lanIpProvider = { LanAddressResolver.resolveLanIpv4() },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var scanJob: Job? = null
    private var pollJob: Job? = null

    private val _state = MutableStateFlow(DlnaCastState())
    val state: StateFlow<DlnaCastState> = _state.asStateFlow()

    fun startScan(durationMs: Long = DEFAULT_SCAN_DURATION_MS) {
        scanJob?.cancel()
        _state.update { current ->
            val preserved = listOfNotNull(current.activeDevice)
            current.copy(
                devices = preserved,
                isScanning = true,
                errorMessage = null,
            )
        }

        scanJob = scope.launch {
            val found = LinkedHashMap<String, DlnaDevice>()
            _state.value.activeDevice?.let { found[it.udn] = it }
            try {
                discoverDevices(durationMs).collect { device ->
                    found[device.udn] = device
                    val sorted = found.values.sortedBy { it.friendlyName.lowercase() }
                    _state.update { it.copy(devices = sorted) }
                }
            } catch (e: Exception) {
                Timber.d(e, "DLNA 设备扫描中止")
            } finally {
                _state.update {
                    it.copy(
                        isScanning = false,
                        hasScannedOnce = true,
                    )
                }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _state.update { it.copy(isScanning = false) }
    }

    suspend fun cast(device: DlnaDevice, media: DlnaCastMedia): Result<Unit> {
        val resolved = DlnaUrlRewriter.resolveCastUrl(media.url, lanIpProvider)
        val castUrl = when (resolved) {
            is DlnaUrlRewriter.CastUrlResult.Ready -> resolved.url
            is DlnaUrlRewriter.CastUrlResult.Unsupported -> {
                _state.update { it.copy(errorMessage = resolved.reason) }
                return Result.failure(IllegalArgumentException(resolved.reason))
            }
        }

        _state.update {
            it.copy(
                connectingDeviceId = device.udn,
                errorMessage = null,
            )
        }

        val targetMedia = media.copy(url = castUrl)
        val result = controlClient.cast(device, targetMedia)
        result.onSuccess {
            _state.update {
                it.copy(
                    connectingDeviceId = null,
                    activeDevice = device,
                    activeMediaTitle = media.title,
                    activeMediaUrl = castUrl,
                    activeRawMediaUrl = media.url,
                    transportState = DlnaTransportState.PLAYING,
                    remotePositionMs = media.positionMs.coerceAtLeast(0L),
                    remoteDurationMs = 0L,
                    errorMessage = null,
                )
            }
            keepAlive.onCastStarted()
            startPolling(device)
        }.onFailure { err ->
            val msg = err.message?.takeIf { it.isNotBlank() } ?: "投屏失败，请检查设备连接"
            _state.update {
                it.copy(
                    connectingDeviceId = null,
                    errorMessage = msg,
                )
            }
        }
        return result
    }

    suspend fun togglePlayPause(): Result<Unit> {
        val current = _state.value
        val device = current.activeDevice
            ?: return Result.failure(IllegalStateException("当前未连接投屏设备"))

        val shouldPause = current.transportState == DlnaTransportState.PLAYING ||
            current.transportState == DlnaTransportState.TRANSITIONING
        val result = if (shouldPause) controlClient.pause(device) else controlClient.play(device)
        result.onSuccess {
            val nextState = if (shouldPause) DlnaTransportState.PAUSED else DlnaTransportState.PLAYING
            _state.update { it.copy(transportState = nextState, errorMessage = null) }
        }.onFailure { err ->
            _state.update { it.copy(errorMessage = err.message ?: "操作失败") }
        }
        return result
    }

    suspend fun seekTo(positionMs: Long): Result<Unit> {
        val device = _state.value.activeDevice
            ?: return Result.failure(IllegalStateException("当前未连接投屏设备"))
        val safeTarget = positionMs.coerceAtLeast(0L)
        val result = controlClient.seek(device, safeTarget)
        result.onSuccess {
            _state.update { it.copy(remotePositionMs = safeTarget, errorMessage = null) }
        }.onFailure { err ->
            _state.update { it.copy(errorMessage = err.message ?: "调整进度失败") }
        }
        return result
    }

    suspend fun seekBy(deltaMs: Long): Result<Unit> {
        val current = _state.value
        val duration = current.remoteDurationMs
        val rawTarget = current.remotePositionMs + deltaMs
        val clamped = if (duration > 0L) rawTarget.coerceIn(0L, duration) else rawTarget.coerceAtLeast(0L)
        return seekTo(clamped)
    }

    suspend fun stopCast(): Long {
        pollJob?.cancel()
        pollJob = null
        val snapshot = _state.value
        val resumeMs = snapshot.remotePositionMs.coerceAtLeast(0L)
        val device = snapshot.activeDevice

        _state.update {
            it.copy(
                activeDevice = null,
                activeMediaTitle = "",
                activeMediaUrl = "",
                activeRawMediaUrl = "",
                transportState = DlnaTransportState.IDLE,
                remotePositionMs = 0L,
                remoteDurationMs = 0L,
                connectingDeviceId = null,
                errorMessage = null,
            )
        }
        keepAlive.onCastStopped()

        if (device != null) {
            controlClient.stop(device).onFailure { err ->
                Timber.d(err, "发送 DLNA Stop 指令失败: device=%s", device.friendlyName)
            }
        }
        return resumeMs
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    private fun startPolling(device: DlnaDevice) {
        pollJob?.cancel()
        pollJob = scope.launch {
            var consecutiveFailures = 0
            var seenActivePlayback = false
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                val active = _state.value.activeDevice
                if (active == null || active.udn != device.udn) break

                val transportResult = controlClient.getTransportInfo(device)
                val positionResult = controlClient.getPositionInfo(device)

                if (transportResult.isFailure && positionResult.isFailure) {
                    consecutiveFailures++
                    if (consecutiveFailures >= MAX_CONSECUTIVE_POLL_FAILURES) {
                        Timber.w("DLNA 设备轮询连续失败，保持界面提示: device=%s", device.friendlyName)
                        _state.update { it.copy(errorMessage = "与投屏设备的连接暂时中断") }
                        consecutiveFailures = 0
                    }
                    continue
                }
                consecutiveFailures = 0

                val transport = transportResult.getOrNull()
                if (transport == DlnaTransportState.PLAYING || transport == DlnaTransportState.PAUSED) {
                    seenActivePlayback = true
                }
                val posInfo = positionResult.getOrNull()

                _state.update { current ->
                    if (current.activeDevice?.udn != device.udn) return@update current
                    current.copy(
                        transportState = transport ?: current.transportState,
                        remotePositionMs = posInfo?.positionMs?.takeIf { it > 0L || current.remotePositionMs == 0L }
                            ?: current.remotePositionMs,
                        remoteDurationMs = posInfo?.durationMs?.takeIf { it > 0L } ?: current.remoteDurationMs,
                    )
                }

                if (seenActivePlayback && transport == DlnaTransportState.STOPPED) {
                    Timber.d("DLNA 远端已停止播放: device=%s", device.friendlyName)
                }
            }
        }
    }

    private companion object {
        private const val DEFAULT_SCAN_DURATION_MS = 10_000L
        private const val POLL_INTERVAL_MS = 2_000L
        private const val MAX_CONSECUTIVE_POLL_FAILURES = 5
    }
}
