package com.mewbox.tv

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.engine.nodejs.NodeBootStage
import com.mewbox.tv.engine.nodejs.NodeRuntime
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.archive.MediaArchiveScreen
import com.mewbox.tv.ui.detail.DetailScreen
import com.mewbox.tv.ui.detail.DirectPlayScreen
import com.mewbox.tv.ui.history.HistoryScreen
import com.mewbox.tv.ui.home.HomeScreen
import com.mewbox.tv.ui.navbar.NavMetrics
import com.mewbox.tv.ui.player.LocalPipState
import com.mewbox.tv.ui.reader.BookshelfScreen
import com.mewbox.tv.ui.reader.ReaderScreen
import com.mewbox.tv.ui.reader.setting.ReaderSettingsScreen
import com.mewbox.tv.ui.search.SearchScreen
import com.mewbox.tv.ui.setting.AiSettingsScreen
import com.mewbox.tv.ui.setting.SettingsScreen
import com.mewbox.tv.ui.setting.TmdbSettingsScreen
import com.mewbox.tv.ui.setting.WebDavSettingsScreen
import com.mewbox.tv.ui.smb.SmbBrowserScreen
import com.mewbox.tv.ui.smb.SmbPlayScreen
import com.mewbox.tv.ui.smb.SmbSettingsScreen
import com.mewbox.tv.ui.smb.SmbTextEditorScreen
import com.mewbox.tv.ui.theme.LiquidGlassDefaults
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.ui.web.fm.HtmlSourceScreen
import com.mewbox.tv.util.AppToast
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import timber.log.Timber

@Composable
internal fun MainScreen(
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

    // Node.js 源与订阅导入的加载进度：仅在影音模式且非画中画小窗时展示
    val isInPipMode = LocalPipState.current.isInPipMode
    val nodeLoadingText by nodeRuntime.loading.collectAsStateWithLifecycle()
    val importingText by vodConfig.importingText.collectAsStateWithLifecycle()
    val globalLoadingText = if (appMode == AppMode.Video && !isInPipMode) (nodeLoadingText ?: importingText) else null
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
                    if (!vodConfig.launchBootConfigIfNeeded() && !vodConfig.isConfiguring.value) {
                        nodeRuntime.warmUpIfNecessary()
                    }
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
                            onNavigateToAi = { nav.navigate("ai_settings") },
                            onNavigateToArchive = { nav.navigate("media_archive?tab=watch") },
                            onNavigateToWebDav = { nav.navigate("webdav_settings") },
                            onNavigateToSmb = { nav.navigate("smb_settings") },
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
                            onNavigateToAi = { nav.navigate("ai_settings") },
                            onNavigateToArchive = { nav.navigate("media_archive?tab=watch") },
                            onNavigateToWebDav = { nav.navigate("webdav_settings") },
                            onNavigateToSmb = { nav.navigate("smb_settings") },
                            onSwitchToReaderMode = { switchAppMode(AppMode.Reader) },
                        )
                    }
                }
                composable(route = "tmdb_settings") {
                    TmdbSettingsScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(route = "ai_settings") {
                    AiSettingsScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(route = "webdav_settings") {
                    WebDavSettingsScreen(
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(route = "smb_settings") {
                    SmbSettingsScreen(
                        onBack = { nav.popBackStack() },
                        onOpenBrowser = { connectionId ->
                            nav.navigate("smb_browser/${Uri.encode(connectionId)}")
                        },
                    )
                }
                composable(
                    route = "smb_browser/{connectionId}",
                    arguments = listOf(
                        navArgument("connectionId") { type = NavType.StringType },
                    ),
                ) { backStackEntry ->
                    val shouldRefresh by backStackEntry.savedStateHandle
                        .getStateFlow("smb_refresh", false)
                        .collectAsStateWithLifecycle()
                    SmbBrowserScreen(
                        onBack = { nav.popBackStack() },
                        onBackToSettings = {
                            if (!nav.popBackStack("settings", inclusive = false)) {
                                nav.popBackStack()
                            }
                        },
                        onPlayVideo = { connectionId, share, path ->
                            nav.navigate(
                                "smb_play/${Uri.encode(connectionId)}?share=${Uri.encode(share)}&path=${Uri.encode(path)}",
                            )
                        },
                        onEditText = { connectionId, share, path, isNew ->
                            nav.navigate(
                                "smb_edit/${Uri.encode(connectionId)}?share=${Uri.encode(share)}&path=${Uri.encode(path)}&isNew=$isNew",
                            )
                        },
                        shouldRefresh = shouldRefresh,
                        onRefreshConsumed = {
                            backStackEntry.savedStateHandle["smb_refresh"] = false
                        },
                    )
                }
                composable(
                    route = "smb_edit/{connectionId}?share={share}&path={path}&isNew={isNew}",
                    arguments = listOf(
                        navArgument("connectionId") { type = NavType.StringType },
                        navArgument("share") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("path") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("isNew") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) {
                    SmbTextEditorScreen(
                        onBack = { hasSaved ->
                            if (hasSaved) {
                                nav.previousBackStackEntry?.savedStateHandle?.set("smb_refresh", true)
                            }
                            nav.popBackStack()
                        },
                    )
                }
                composable(
                    route = "smb_play/{connectionId}?share={share}&path={path}",
                    arguments = listOf(
                        navArgument("connectionId") { type = NavType.StringType },
                        navArgument("share") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument("path") {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                    enterTransition = { fadeIn(tween(150)) },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    SmbPlayScreen(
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
    onNavigateToAi: () -> Unit,
    onNavigateToArchive: () -> Unit,
    onNavigateToWebDav: () -> Unit,
    onNavigateToSmb: () -> Unit,
    onSwitchToReaderMode: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { MainTab.entries.size })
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
                    },
                ),
        ) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 2,
                userScrollEnabled = false,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (MainTab.entries[page]) {
                    MainTab.Home -> HomeScreen(
                        onNavigateToDetail = onNavigateToDetail,
                        onNavigateToSearch = onNavigateToSearch,
                        onScrollInProgressChange = { isScrolling ->
                            isChildListScrolling = isScrolling
                        },
                    )
                    MainTab.Keep -> HistoryScreen(
                        onNavigateToPlay = onNavigateToPlayFromHistory,
                        onNavigateToSearch = onNavigateToSearch,
                    )
                    MainTab.Settings -> SettingsScreen(
                        // 切换订阅源后跳回首页：Node.js 加载 loading 浮层展示在首页上
                        onSwitchToHome = {
                            scope.launch { pagerState.animateScrollToPage(0) }
                        },
                        onNavigateToTmdb = onNavigateToTmdb,
                        onNavigateToAi = onNavigateToAi,
                        onNavigateToArchive = onNavigateToArchive,
                        onNavigateToWebDav = onNavigateToWebDav,
                        onNavigateToSmb = onNavigateToSmb,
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
            tabs = MainTab.entries,
            selectedTabIndex = pagerState.targetPage,
            onSelectTab = selectTab,
            onSearchClick = { onNavigateToSearch("") },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
