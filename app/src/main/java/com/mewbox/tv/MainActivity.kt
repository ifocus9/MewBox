package com.mewbox.tv

import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.sync.SyncCoordinator
import com.mewbox.tv.engine.nodejs.NodeBootStage
import com.mewbox.tv.engine.nodejs.NodeRuntime
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.archive.MediaArchiveScreen
import com.mewbox.tv.ui.detail.DetailScreen
import com.mewbox.tv.ui.detail.DirectPlayScreen
import com.mewbox.tv.ui.history.HistoryScreen
import com.mewbox.tv.ui.home.HomeScreen
import com.mewbox.tv.ui.navbar.FloatingNavBar
import com.mewbox.tv.ui.navbar.FloatingNavSearchButton
import com.mewbox.tv.ui.navbar.GlassTabItem
import com.mewbox.tv.ui.navbar.NavAxis
import com.mewbox.tv.ui.navbar.NavMetrics
import com.mewbox.tv.ui.reader.BookshelfScreen
import com.mewbox.tv.ui.reader.ReaderScreen
import com.mewbox.tv.ui.reader.setting.ReaderSettingsScreen
import com.mewbox.tv.ui.search.SearchScreen
import com.mewbox.tv.ui.setting.SettingsScreen
import com.mewbox.tv.ui.setting.TmdbSettingsScreen
import com.mewbox.tv.ui.setting.WebDavSettingsScreen
import com.mewbox.tv.ui.theme.DARK_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.LIGHT_WINDOW_BG_ARGB
import com.mewbox.tv.ui.theme.LiquidGlassDefaults
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.ui.web.fm.HtmlSourceScreen
import com.mewbox.tv.ui.web.fm.HtmlWebController
import com.mewbox.tv.util.AppToast
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("首页", Icons.Rounded.Home),
    Keep("追剧", Icons.Rounded.VideoLibrary),
    Settings("设置", Icons.Rounded.Settings),
}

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

@Composable
private fun MainScreen(
    initialAppMode: AppMode,
    appMode: AppMode,
    settings: SettingsRepository,
    nodeRuntime: NodeRuntime,
    vodConfig: VodConfig,
    players: Players,
    readerDeepLinks: Flow<String>,
    onSiteAction: (siteKey: String, action: String) -> Unit,
) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val activeConfig by vodConfig.observeActiveConfig().collectAsStateWithLifecycle(initialValue = null)

    // Node.js 源与订阅导入的加载进度：仅在影音模式下展示
    val nodeLoadingText by nodeRuntime.loading.collectAsStateWithLifecycle()
    val importingText by vodConfig.importingText.collectAsStateWithLifecycle()
    val globalLoadingText = if (appMode == AppMode.Video) (nodeLoadingText ?: importingText) else null
    LaunchedEffect(nodeRuntime) {
        nodeRuntime.results.collect { event ->
            if (settings.currentAppMode == AppMode.Video) {
                val isLong = event.stage == NodeBootStage.FAILED
                AppToast.show(event.message, isLong = isLong)
            }
        }
    }
    LaunchedEffect(vodConfig) {
        vodConfig.subscriptionMessages.collect { message ->
            if (settings.currentAppMode == AppMode.Video) {
                AppToast.show(message)
            }
        }
    }
    LaunchedEffect(readerDeepLinks) {
        readerDeepLinks.collect { bookId ->
            nav.navigate("reader/${Uri.encode(bookId)}") {
                launchSingleTop = true
            }
        }
    }

    val switchAppMode: (AppMode) -> Unit = { target ->
        scope.launch {
            when (target) {
                AppMode.Reader -> {
                    players.pause()
                    nodeRuntime.cancelLoading()
                    if (!nodeRuntime.shouldKeepAliveOnExit()) {
                        nodeRuntime.clear()
                    } else {
                        AppToast.show("已保留 T4 共享服务，如需彻底省电请在影音模式关闭")
                    }
                    settings.setAppMode(AppMode.Reader)
                    nav.navigate("bookshelf") {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                }
                AppMode.Video -> {
                    settings.setAppMode(AppMode.Video)
                    nav.navigate("main") {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                    nodeRuntime.warmUpIfNecessary()
                }
            }
        }
    }

    // Node.js 加载浮层展示期间：系统返回打断后台加载（远端订阅卡住时可手动中断换源），不触发页面级返回
    BackHandler(enabled = appMode == AppMode.Video && nodeLoadingText != null) {
        nodeRuntime.cancelLoading()
        AppToast.show("已打断加载，可切换其他订阅源")
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val navigateToSearch: (String) -> Unit = { keyword ->
                if (keyword.isBlank()) {
                    nav.navigate("search")
                } else {
                    nav.navigate("search?keyword=${Uri.encode(keyword)}")
                }
            }

            val navigateToDetail: (String, String, String, String) -> Unit = { siteKey, vodId, vodName, vodPic ->
                // 对齐 FongMi 逻辑：若条目为配置/动作（如 baseset 网盘配置/扫码），直接执行站点动作打开 Webview，绝不进入海报详情页
                if (Vod.isActionId(vodId)) {
                    Timber.i("条目属于配置动作，直接触发站点动作拦截海报详情页: siteKey=$siteKey, vodId=$vodId")
                    onSiteAction(siteKey, vodId)
                } else if (vodId.contains("msearch", ignoreCase = true)) {
                    Timber.i("条目包含 msearch，直接触发跨源搜索: siteKey=$siteKey, vodId=$vodId, vodName=$vodName")
                    navigateToSearch(vodName)
                } else {
                    Timber.i("导航至详情: siteKey=$siteKey, vodId=$vodId, vodName=$vodName, vodPic=$vodPic")
                    nav.navigate("detail/$siteKey?vodId=${Uri.encode(vodId)}&vodName=${Uri.encode(vodName)}&vodPic=${Uri.encode(vodPic)}")
                }
            }

            val navigateToPlayFromHistory: (String, String, String, String) -> Unit = { siteKey, vodId, vodName, vodPic ->
                if (Vod.isActionId(vodId)) {
                    Timber.i("历史记录条目属于配置动作，直接触发站点动作: siteKey=$siteKey, vodId=$vodId")
                    onSiteAction(siteKey, vodId)
                } else if (vodId.contains("msearch", ignoreCase = true)) {
                    Timber.i("历史记录条目包含 msearch，直接触发跨源搜索: siteKey=$siteKey, vodId=$vodId, vodName=$vodName")
                    navigateToSearch(vodName)
                } else {
                    Timber.i("从历史记录直接起播: siteKey=$siteKey, vodId=$vodId, vodName=$vodName, vodPic=$vodPic")
                    nav.navigate("play/$siteKey?vodId=${Uri.encode(vodId)}&vodName=${Uri.encode(vodName)}&vodPic=${Uri.encode(vodPic)}")
                }
            }

            val startDest = remember(initialAppMode) {
                if (initialAppMode == AppMode.Reader) "bookshelf" else "main"
            }

            NavHost(
                navController = nav,
                startDestination = startDest,
                modifier = Modifier.fillMaxSize(),
            ) {
                composable(
                    route = "main",
                    exitTransition = {
                        if (targetState.destination.route?.startsWith("play") == true) {
                            ExitTransition.None
                        } else null
                    },
                    popEnterTransition = {
                        if (initialState.destination.route?.startsWith("play") == true) {
                            EnterTransition.None
                        } else null
                    },
                ) {
                    if (activeConfig?.isHtml == true) {
                        HtmlSourceScreen(
                            onNavigateToPlay = navigateToPlayFromHistory,
                            onNavigateToDetail = navigateToDetail,
                            onNavigateToSearch = navigateToSearch,
                            onNavigateToSettings = { nav.navigate("settings") },
                        )
                    } else {
                        MainTabScreen(
                            onNavigateToDetail = navigateToDetail,
                            onNavigateToSearch = navigateToSearch,
                            onNavigateToPlayFromHistory = navigateToPlayFromHistory,
                            onNavigateToTmdb = { nav.navigate("tmdb_settings") },
                            onNavigateToArchive = { nav.navigate("media_archive?tab=watch") },
                            onNavigateToWebDav = { nav.navigate("webdav_settings") },
                            onSwitchToReaderMode = { switchAppMode(AppMode.Reader) },
                        )
                    }
                }
                composable(route = "bookshelf") {
                    BookshelfScreen(
                        onOpenBook = { bookId ->
                            nav.navigate("reader/${Uri.encode(bookId)}")
                        },
                        onOpenSettings = {
                            nav.navigate("reader_settings")
                        },
                    )
                }
                composable(route = "reader_settings") {
                    ReaderSettingsScreen(
                        onBack = { nav.popBackStack() },
                        onSwitchToVideoMode = { switchAppMode(AppMode.Video) },
                        onNavigateToArchive = { nav.navigate("media_archive?tab=reading") },
                        onNavigateToWebDav = { nav.navigate("webdav_settings") },
                    )
                }
                composable(
                    route = "reader/{bookId}",
                    arguments = listOf(
                        navArgument("bookId") { type = NavType.StringType },
                    ),
                    deepLinks = listOf(
                        navDeepLink { uriPattern = "mewbox://reader/{bookId}" },
                    ),
                ) {
                    ReaderScreen(
                        onBack = { nav.popBackStack() },
                        onOpenSettings = { nav.navigate("reader_settings") },
                    )
                }
                composable(route = "settings") {
                    Box(modifier = Modifier.fillMaxSize()) {
                        BackHandler { nav.popBackStack() }
                        SettingsScreen(
                            onSwitchToHome = { nav.popBackStack("main", inclusive = false) },
                            onNavigateToTmdb = { nav.navigate("tmdb_settings") },
                            onNavigateToArchive = { nav.navigate("media_archive?tab=watch") },
                            onNavigateToWebDav = { nav.navigate("webdav_settings") },
                            onSwitchToReaderMode = { switchAppMode(AppMode.Reader) },
                        )
                    }
                }
                composable(route = "tmdb_settings") {
                    TmdbSettingsScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(route = "webdav_settings") {
                    WebDavSettingsScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    route = "media_archive?tab={tab}",
                    arguments = listOf(
                        navArgument("tab") {
                            type = NavType.StringType
                            defaultValue = "watch"
                        },
                    ),
                ) { backStackEntry ->
                    val initialTab = backStackEntry.arguments?.getString("tab") ?: "watch"
                    MediaArchiveScreen(
                        initialTab = initialTab,
                        onBack = { nav.popBackStack() },
                        onNavigateToSearch = navigateToSearch,
                        onOpenBook = { bookId ->
                            nav.navigate("reader/${Uri.encode(bookId)}")
                        },
                    )
                }
                composable(
                    route = "search?keyword={keyword}",
                    arguments = listOf(
                        navArgument("keyword") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                    deepLinks = listOf(
                        navDeepLink { uriPattern = "mewbox://search?keyword={keyword}" },
                        navDeepLink { uriPattern = "mewbox://search" },
                    ),
                ) {
                    SearchScreen(
                        onNavigateToDetail = navigateToDetail,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    route = "detail/{siteKey}?vodId={vodId}&vodName={vodName}&vodPic={vodPic}",
                    arguments = listOf(
                        navArgument("siteKey") { type = NavType.StringType },
                        navArgument("vodId") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("vodName") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("vodPic") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) {
                    DetailScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    route = "play/{siteKey}?vodId={vodId}&vodName={vodName}&vodPic={vodPic}",
                    arguments = listOf(
                        navArgument("siteKey") { type = NavType.StringType },
                        navArgument("vodId") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("vodName") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("vodPic") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("autoPlay") {
                            type = NavType.BoolType
                            defaultValue = true
                        },
                    ),
                    enterTransition = { fadeIn(tween(150)) },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    DirectPlayScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }

        // Node.js 下载 / 启动进度与订阅连接探测进度：轻压暗遮罩 + 居中白色圆角卡片，盖在整个界面之上（含底部 Tab）
        NodeLoadingOverlay(text = globalLoadingText)
    }
}

/**
 * Node.js 加载浮层：轻压暗遮罩 + 居中白色圆角卡片。
 * 遮罩吞掉触摸，避免资源包替换 / 服务重启期间发生误操作。
 */
@Composable
private fun NodeLoadingOverlay(text: String?, modifier: Modifier = Modifier) {
    // 退场动画期间 text 已变 null，用上一次的文案兜住，避免卡片文字闪空
    var lastText by remember { mutableStateOf("") }
    LaunchedEffect(text) {
        text?.let { lastText = it }
    }
    val cardScale by animateFloatAsState(
        targetValue = if (text != null) 1f else 0.92f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "nodeLoadingCardScale",
    )
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(160)),
        modifier = modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MewBoxTheme.colors.scrim)
                .pointerInput(Unit) { detectTapGestures { } },
            contentAlignment = Alignment.Center,
        ) {
            NodeLoadingCard(
                text = text ?: lastText,
                modifier = Modifier.graphicsLayer {
                    scaleX = cardScale
                    scaleY = cardScale
                },
            )
        }
    }
}

/**
 * Node.js 加载卡片：资源包下载 / 服务启动期间盖在内容之上。
 * 比裸露的整屏转圈更有"在执行一件事"的观感，副标题顺带解释当前这一步在干什么。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NodeLoadingCard(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.widthIn(min = 220.dp, max = 300.dp),
        shape = RoundedCornerShape(24.dp),
        color = MewBoxTheme.colors.floatingCardBg,
        border = BorderStroke(0.5.dp, MewBoxTheme.colors.subtleBorder),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 26.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ContainedLoadingIndicator(
                modifier = Modifier.size(44.dp),
                indicatorColor = MaterialTheme.colorScheme.primary,
                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = nodeLoadingHint(text),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 按当前阶段给一句解释，让用户知道在等什么 */
private fun nodeLoadingHint(text: String): String = when {
    text.contains("下载") -> "正在下载资源包"
    text.contains("重启") -> "正在应用新版本并重启服务"
    text.contains("启动") -> "正在启动本地服务"
    text.contains("连接") || text.contains("导入") -> "正在获取并识别订阅内容"
    text.contains("网页") -> "正在加载网页资源"
    else -> "请稍候"
}

/**
 * 主页面多 Tab 容器（参考 AVBox 实现高流畅度的液态玻璃悬浮导航与横向页面联动）
 */
@Composable
private fun MainTabScreen(
    onNavigateToDetail: (String, String, String, String) -> Unit,
    onNavigateToSearch: (String) -> Unit,
    onNavigateToPlayFromHistory: (String, String, String, String) -> Unit,
    onNavigateToTmdb: () -> Unit,
    onNavigateToArchive: () -> Unit,
    onNavigateToWebDav: () -> Unit,
    onSwitchToReaderMode: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { Tab.entries.size })
    val scope = rememberCoroutineScope()
    var isChildListScrolling by remember { mutableStateOf(false) }

    // 预热 pager 布局与着色器（参考 AVBox 抹平初次点击/滑动的卡顿）
    LaunchedEffect(pagerState) {
        withFrameNanos { }
        withFrameNanos { }
        pagerState.scrollBy(1f)
        pagerState.scrollBy(-1f)
    }

    // 当不在首页时按返回键平滑切回发现首页
    BackHandler(enabled = pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    val liquidGlassConfig = LiquidGlassDefaults.Config
    val liquidGlassEnabled = liquidGlassConfig.navbarEnabled && LiquidGlassDefaults.isSupported
    val liquidBackdropBgColor = MaterialTheme.colorScheme.background
    val liquidBackdropOnDraw: ContentDrawScope.() -> Unit =
        remember(liquidBackdropBgColor) {
            { drawRect(liquidBackdropBgColor); drawContent() }
        }
    val liquidBackdrop = rememberLayerBackdrop(onDraw = liquidBackdropOnDraw)
    val density = LocalDensity.current
    val navBandExtent = NavMetrics.BAND_EXTENT_DP.dp
    val liquidBackdropBounds: (Size) -> Rect? = remember(density, navBandExtent) {
        { size ->
            val extentPx = with(density) { navBandExtent.toPx() }
            Rect(0f, size.height - extentPx, size.width, size.height)
        }
    }

    // 关键优化（对齐 AVBox）：在滑动翻页、切 Tab 动画或子列表竖向高速滑动期间暂停 Backdrop 图层重录制，避免满载掉帧
    val pauseGlassRecording: () -> Boolean = remember(pagerState) {
        { pagerState.isScrollInProgress || isChildListScrolling }
    }

    val selectTab: (Int) -> Unit = { index ->
        scope.launch {
            pagerState.animateScrollToPage(index)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (liquidGlassEnabled) {
                            Modifier.layerBackdrop(
                                backdrop = liquidBackdrop,
                                recordBounds = liquidBackdropBounds,
                                pauseRecording = pauseGlassRecording,
                            )
                        } else {
                            Modifier
                        }
                    ),
            ) {
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 2,
                    userScrollEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    when (Tab.entries[page]) {
                        Tab.Home -> HomeScreen(
                            onNavigateToDetail = onNavigateToDetail,
                            onNavigateToSearch = onNavigateToSearch,
                            onScrollInProgressChange = { isScrolling ->
                                isChildListScrolling = isScrolling
                            },
                        )
                        Tab.Keep -> HistoryScreen(
                            onNavigateToPlay = onNavigateToPlayFromHistory,
                            onNavigateToSearch = onNavigateToSearch,
                        )
                        Tab.Settings -> SettingsScreen(
                            // 切换订阅源后跳回首页：Node.js 加载 loading 浮层展示在首页上
                            onSwitchToHome = {
                                scope.launch { pagerState.animateScrollToPage(0) }
                            },
                            onNavigateToTmdb = onNavigateToTmdb,
                            onNavigateToArchive = onNavigateToArchive,
                            onNavigateToWebDav = onNavigateToWebDav,
                            onSwitchToReaderMode = onSwitchToReaderMode,
                        )
                    }
                }
            }

            if (liquidGlassEnabled) {
                val scrimColor = MaterialTheme.colorScheme.background.copy(alpha = 0.9f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(navBandExtent)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(0f to Color.Transparent, 1f to scrimColor)),
                )
            }

            // 悬浮底部导航栏（自适应：支持设备展示 AVBox 真液态玻璃效果，雷神模拟器等展示方案 A 拟态流光胶囊）
            AdaptiveFloatingNavBar(
                liquidGlassEnabled = liquidGlassEnabled,
                liquidBackdrop = liquidBackdrop,
                tabs = Tab.entries,
                selectedTabIndex = pagerState.targetPage,
                onSelectTab = selectTab,
                onSearchClick = { onNavigateToSearch("") },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

/**
 * 自适应悬浮底部导航栏：
 * - Android 12+ 真机：运行底层 :libs:backdrop 真实液态玻璃与折射
 * - Android 9 模拟器 / 低版本：运行方案 A 拟态玻璃（双色菲涅尔渐变描边 + 弹性滑动胶囊指示器）
 */
@Composable
private fun AdaptiveFloatingNavBar(
    liquidGlassEnabled: Boolean,
    liquidBackdrop: LayerBackdrop?,
    tabs: List<Tab>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (liquidGlassEnabled && liquidBackdrop != null) {
        val glassTabs = remember(tabs) {
            tabs.map { tab -> GlassTabItem(icon = tab.icon, label = tab.label) }
        }
        Row(
            modifier = modifier
                .widthIn(max = 356.dp)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp)
                .padding(bottom = NavMetrics.MARGIN_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FloatingNavBar(
                modifier = Modifier.weight(1f),
                backdrop = liquidBackdrop,
                axis = NavAxis.Horizontal,
                selectedTabIndex = { selectedTabIndex },
                onTabSelected = onSelectTab,
                tabs = glassTabs,
                config = LiquidGlassDefaults.Config,
                interactive = { true },
            )
            FloatingNavSearchButton(
                backdrop = liquidBackdrop,
                config = LiquidGlassDefaults.Config,
                onClick = onSearchClick,
            )
        }
    } else {
        Row(
            modifier = modifier
                .widthIn(max = 356.dp)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp)
                .padding(bottom = NavMetrics.MARGIN_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MewFloatingBottomBar(
                tabs = tabs,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = onSelectTab,
                modifier = Modifier.weight(1f),
            )
            MewFloatingSearchButton(
                onClick = onSearchClick,
            )
        }
    }
}

/**
 * 方案 A 拟态玻璃悬浮导航胶囊组件（全版本通用，雷神模拟器 Android 9 与低版本专属高质感呈现）
 * - 28dp 圆角半透明亚克力卡片
 * - 双色菲涅尔顶部高光边缘描边 + 微弱白色漫反射
 * - 选中的 Tab 胶囊滑块采用 Spring 阻尼弹性位移，模拟流体质感
 */
@Composable
private fun MewFloatingBottomBar(
    tabs: List<Tab>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = CircleShape
    val extendedColors = MewBoxTheme.colors
    Surface(
        shape = shape,
        color = extendedColors.navBarFallbackBg,
        shadowElevation = 8.dp,
        border = BorderStroke(
            0.75.dp,
            Brush.verticalGradient(
                listOf(
                    extendedColors.glassBorderTop,
                    extendedColors.glassBorderBottom,
                ),
            ),
        ),
        modifier = modifier
            .height(NavMetrics.BAR_CROSS_DP.dp),
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        0f to extendedColors.glassGlossTop,
                        0.5f to Color.Transparent,
                    ),
                )
                .padding(4.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val tabWidth = maxWidth / tabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = tabWidth * selectedTabIndex,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "TabIndicatorOffset",
                )

                // 拟态流体滑动胶囊指示器
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(extendedColors.navPillIndicator)
                        .border(
                            width = 0.5.dp,
                            color = extendedColors.glassBorderTop,
                            shape = CircleShape,
                        ),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        val isSelected = selectedTabIndex == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelectTab(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                    },
                                    modifier = Modifier.size(22.dp),
                                )
                                if (isSelected) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MewFloatingSearchButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = MewBoxTheme.colors
    Surface(
        shape = CircleShape,
        color = extendedColors.navBarFallbackBg,
        shadowElevation = 8.dp,
        border = BorderStroke(
            0.75.dp,
            Brush.verticalGradient(
                listOf(
                    extendedColors.glassBorderTop,
                    extendedColors.glassBorderBottom,
                ),
            ),
        ),
        modifier = modifier
            .size(NavMetrics.BAR_CROSS_DP.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // clip 必须放在 Surface 内部：挂在外层 modifier 上会裁掉 Surface 的 elevation 投影
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        0f to extendedColors.glassGlossTop,
                        0.5f to Color.Transparent,
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索",
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}
