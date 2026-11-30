package com.mewbox.tv

import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.sync.SyncCoordinator
import com.mewbox.tv.engine.nodejs.NodeRuntime
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.theme.DARK_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.LIGHT_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.ui.web.fm.HtmlWebController
import com.mewbox.tv.util.AppToast
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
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

    private val readerDeepLinkChannel = Channel<String>(Channel.BUFFERED)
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
            val darkTheme = themeMode.isDark(isSystemInDarkTheme())
            LaunchedEffect(darkTheme) {
                applySystemBars(darkTheme)
            }
            MewBoxTheme(darkTheme = darkTheme, accentArgb = themeColorArgb) {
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
            lifecycleScope.launch {
                nodeRuntime.warmUpIfNecessary()
            }
        }
        syncCoordinator.onAppForeground()
    }

    override fun onStop() {
        super.onStop()
        syncCoordinator.onAppBackground()
    }

    override fun onDestroy() {
        super.onDestroy()
        connectivityManager?.let { cm ->
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
        }
        if (isFinishing) {
            htmlWebController.destroyWebView()
            if (!nodeRuntime.shouldKeepAliveOnExit()) {
                nodeRuntime.clear()
            }
        }
    }
}
