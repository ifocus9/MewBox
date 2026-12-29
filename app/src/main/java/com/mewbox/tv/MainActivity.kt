package com.mewbox.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.dlna.DlnaCastManager
import com.mewbox.tv.domain.sync.SyncCoordinator
import com.mewbox.tv.engine.nodejs.NodeRuntime
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.player.ACTION_PIP_CONTROL
import com.mewbox.tv.ui.player.EXTRA_PIP_COMMAND
import com.mewbox.tv.ui.player.LocalPipState
import com.mewbox.tv.ui.player.PIP_CMD_FAST_FORWARD
import com.mewbox.tv.ui.player.PIP_CMD_PLAY_PAUSE
import com.mewbox.tv.ui.player.PIP_CMD_REWIND
import com.mewbox.tv.ui.player.PIP_SEEK_STEP_MS
import com.mewbox.tv.ui.player.PipHostState
import com.mewbox.tv.ui.player.PipPolicy
import com.mewbox.tv.ui.player.PipRegistration
import com.mewbox.tv.ui.player.buildPictureInPictureParams
import com.mewbox.tv.ui.player.isPipPermissionAllowed
import com.mewbox.tv.ui.theme.DARK_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.LIGHT_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.ui.web.fm.HtmlWebController
import com.mewbox.tv.util.AppToast
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var nodeRuntime: NodeRuntime
    @Inject lateinit var siteRepository: SiteRepository
    @Inject lateinit var vodConfig: VodConfig
    @Inject lateinit var htmlWebController: HtmlWebController
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var players: Players
    @Inject lateinit var syncCoordinator: SyncCoordinator
    @Inject lateinit var dlnaCastManager: DlnaCastManager

    private val readerDeepLinkChannel = Channel<String>(Channel.BUFFERED)
    private val _isInPipMode = MutableStateFlow(false)
    private var pipRegistration: PipRegistration? = null
    private var isPipReceiverRegistered = false
    private val pipSupported: Boolean by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL) return
            when (intent.getIntExtra(EXTRA_PIP_COMMAND, 0)) {
                PIP_CMD_PLAY_PAUSE -> players.togglePlayPause()
                PIP_CMD_REWIND -> players.seekBy(-PIP_SEEK_STEP_MS)
                PIP_CMD_FAST_FORWARD -> players.seekBy(PIP_SEEK_STEP_MS)
            }
        }
    }
    private var connectivityManager: ConnectivityManager? = null
    private var hadNetworkLoss: Boolean = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (hadNetworkLoss) {
                hadNetworkLoss = false
                syncCoordinator.onNetworkAvailable()
            }
        }

        override fun onLost(network: Network) {
            hadNetworkLoss = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connectivityManager = getSystemService(ConnectivityManager::class.java)?.also { cm ->
            runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
        }
        extractReaderBookId(intent)?.let { readerDeepLinkChannel.trySend(it) }
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        applySystemBars(settings.currentThemeMode.isDark(systemDark))
        setContent {
            val themeMode by settings.themeModeFlow.collectAsStateWithLifecycle(
                initialValue = settings.currentThemeMode,
            )
            val themeColorArgb by settings.themeColorArgbFlow.collectAsStateWithLifecycle(
                initialValue = settings.currentThemeColorArgb,
            )
            val appMode by settings.appModeFlow.collectAsStateWithLifecycle(
                initialValue = settings.currentAppMode,
            )
            val isInPipMode by _isInPipMode.collectAsStateWithLifecycle()
            val autoPipEnabled by settings.autoPipEnabledFlow.collectAsStateWithLifecycle(
                initialValue = settings.autoPipEnabled,
            )
            val darkTheme = themeMode.isDark(isSystemInDarkTheme())
            LaunchedEffect(darkTheme) {
                applySystemBars(darkTheme)
            }
            LaunchedEffect(autoPipEnabled) {
                syncPipParams()
            }
            val pipHostState = remember(isInPipMode, pipSupported) {
                PipHostState(
                    isInPipMode = isInPipMode,
                    isPipSupported = pipSupported,
                    requestEnterPip = ::requestEnterPip,
                    updateRegistration = ::updatePipRegistration,
                )
            }
            MewBoxTheme(darkTheme = darkTheme, accentArgb = themeColorArgb) {
                CompositionLocalProvider(LocalPipState provides pipHostState) {
                    MainScreen(
                        initialAppMode = remember { settings.currentAppMode },
                        appMode = appMode,
                        settings = settings,
                        nodeRuntime = nodeRuntime,
                        vodConfig = vodConfig,
                        players = players,
                        readerDeepLinks = readerDeepLinkChannel.receiveAsFlow(),
                        onSiteAction = ::runSiteAction,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractReaderBookId(intent)?.let { readerDeepLinkChannel.trySend(it) }
    }

    private fun extractReaderBookId(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme == "mewbox" && data.host == "reader") {
            return data.lastPathSegment?.takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun applySystemBars(darkTheme: Boolean) {
        val barStyle = if (darkTheme) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            )
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        window.decorView.setBackgroundColor(if (darkTheme) DARK_WINDOW_BG_ARGB else LIGHT_WINDOW_BG_ARGB)
        AppToast.setDarkTheme(darkTheme)
    }

    /**
     * 执行站点动作（baseset 网盘配置 / 扫码等）：不进入详情页，直接交给站点 spider 处理。
     *
     * 放在 Activity 层执行，而不是为这一个动作去创建 Activity 作用域的 HomeViewModel
     * —— 那会把它 init 里的整套首页管线（ensureActiveConfig / DB 观察 / loadHome）多跑一遍，
     * 造成冷启动双份请求、订阅重复导入，且动作返回的 msg 也没人收集。
     */
    private fun runSiteAction(siteKey: String, action: String) {
        lifecycleScope.launch {
            val site = siteRepository.getSite(siteKey)
            if (site == null) {
                AppToast.show("站点不存在或已删除")
                return@launch
            }
            val result = siteRepository.action(site, action)
            if (result.msg.isNotBlank()) {
                AppToast.show(result.msg)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 阅读模式下全程零唤醒 Node.js 进程，彻底省电
        if (settings.currentAppMode == AppMode.Video) {
            if (!vodConfig.launchBootConfigIfNeeded() && !vodConfig.isConfiguring.value) {
                lifecycleScope.launch {
                    nodeRuntime.warmUpIfNecessary()
                }
            }
        }
        syncCoordinator.onAppForeground()
    }

    override fun onStop() {
        super.onStop()
        if (PipPolicy.shouldPauseOnStop(
                isInPipMode = isInPictureInPictureMode,
                isChangingConfigurations = isChangingConfigurations,
                isPlaying = players.state.value.isPlaying,
            )
        ) {
            players.pause()
        }
        syncCoordinator.onAppBackground()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ 由 setAutoEnterEnabled 在手势上滑/切应用时系统接管无缝缩放，此处仅作 Android 8~11 兜底
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            pipSupported &&
            !isInPictureInPictureMode &&
            shouldAutoEnterPip() &&
            isPipPermissionAllowed(this)
        ) {
            runCatching {
                enterPictureInPictureMode(
                    buildPictureInPictureParams(
                        context = this,
                        registration = pipRegistration,
                        autoEnterEnabled = false,
                    ),
                )
            }.onFailure { Timber.w(it, "onUserLeaveHint 进入画中画失败") }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        _isInPipMode.value = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            registerPipControlReceiver()
        } else {
            unregisterPipControlReceiver()
            // 用户直接拖掉或关闭小窗时 Activity 停留在 CREATED 态，主动暂停避免后台无画面出声
            if (lifecycle.currentState == Lifecycle.State.CREATED && players.state.value.isPlaying) {
                players.pause()
            }
        }
    }

    private fun shouldAutoEnterPip(): Boolean {
        val reg = pipRegistration ?: return false
        return PipPolicy.shouldAutoEnterPip(
            isPlayerActive = true,
            isPlaying = reg.isPlaying,
            playbackState = reg.playbackState,
            isSettingEnabled = settings.autoPipEnabled,
            isExiting = reg.isExiting,
        )
    }

    private fun updatePipRegistration(registration: PipRegistration?) {
        if (pipRegistration == registration) return
        pipRegistration = registration
        syncPipParams()
    }

    private fun syncPipParams() {
        if (!pipSupported) return
        runCatching {
            setPictureInPictureParams(
                buildPictureInPictureParams(
                    context = this,
                    registration = pipRegistration,
                    autoEnterEnabled = shouldAutoEnterPip(),
                ),
            )
        }.onFailure { Timber.w(it, "更新 PictureInPictureParams 失败") }
    }

    private fun requestEnterPip() {
        if (!pipSupported) {
            AppToast.show("当前设备不支持画中画小窗")
            return
        }
        if (isInPictureInPictureMode) return
        if (!isPipPermissionAllowed(this)) {
            AppToast.show("请在系统设置中开启画中画权限")
            return
        }
        runCatching {
            enterPictureInPictureMode(
                buildPictureInPictureParams(
                    context = this,
                    registration = pipRegistration,
                    autoEnterEnabled = shouldAutoEnterPip(),
                ),
            )
        }.onFailure {
            Timber.w(it, "手动开启画中画失败")
            AppToast.show("无法开启小窗播放，请检查系统画中画权限")
        }
    }

    private fun registerPipControlReceiver() {
        if (isPipReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                this,
                pipControlReceiver,
                IntentFilter(ACTION_PIP_CONTROL),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            isPipReceiverRegistered = true
        }.onFailure { Timber.w(it, "注册画中画控制广播失败") }
    }

    private fun unregisterPipControlReceiver() {
        if (!isPipReceiverRegistered) return
        runCatching { unregisterReceiver(pipControlReceiver) }
        isPipReceiverRegistered = false
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterPipControlReceiver()
        connectivityManager?.let { cm ->
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
        }
        if (isFinishing) {
            htmlWebController.destroyWebView()
            if (!nodeRuntime.shouldKeepAliveOnExit() && !dlnaCastManager.state.value.isCasting) {
                nodeRuntime.clear()
            }
        }
    }
}
