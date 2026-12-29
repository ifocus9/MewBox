package com.mewbox.tv.ui.setting

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mewbox.tv.util.AppToast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.BuildConfig
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.ui.components.SubscriptionHistoryDialog

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    /** 切换/新增订阅后立刻跳回首页：Node.js 加载 loading 由全局浮层展示在首页上 */
    onSwitchToHome: () -> Unit = {},
    onNavigateToTmdb: () -> Unit = {},
    onNavigateToAi: () -> Unit = {},
    onNavigateToArchive: () -> Unit = {},
    onNavigateToWebDav: () -> Unit = {},
    onNavigateToSmb: () -> Unit = {},
    onSwitchToReaderMode: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showConfigDialog by rememberSaveable { mutableStateOf(false) }
    var configDialogIsEdit by rememberSaveable { mutableStateOf(false) }
    var configDialogInitialUrl by rememberSaveable { mutableStateOf("") }
    var configDialogInitialName by rememberSaveable { mutableStateOf("") }
    var showHistoryDialog by rememberSaveable { mutableStateOf(false) }
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }
    var showDoubanDialog by rememberSaveable { mutableStateOf(false) }
    var showThemeColorPicker by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.setT4ShareEnabled(true)
    }

    val handleT4ShareToggle: (Boolean) -> Unit = { target ->
        if (!target) {
            viewModel.setT4ShareEnabled(false)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.setT4ShareEnabled(true)
        }
    }

    val copyT4Url: (String, String) -> Unit = { label, url ->
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("T4 订阅地址", url))
        AppToast.show("已复制${label} T4 地址")
    }

    val openBatterySettings: () -> Unit = {
        val primary = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        try {
            context.startActivity(primary)
        } catch (_: ActivityNotFoundException) {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
            runCatching { context.startActivity(fallback) }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshT4ShareInfo()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.loadCacheSize()
    }

    // 成功 / 失败的统一提示（订阅弹窗点确定后立即关闭，结果只走 Toast）
    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    val currentConfig = state.configs.find { it.url == state.savedConfigUrl }
    // 未设置订阅名称时，直接以订阅链接作为名称展示
    val subscriptionDisplay = when {
        currentConfig != null && currentConfig.name.isNotBlank() -> currentConfig.name
        currentConfig != null -> formatMiddleEllipsis(currentConfig.url)
        state.savedConfigUrl.isNotBlank() -> formatMiddleEllipsis(state.savedConfigUrl)
        else -> "未配置"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 顶部标题栏（参考 MewPlayer fragment_setting MaterialToolbar）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "设置",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
        }

        // 内容区域（参考 MewPlayer fragment_setting）
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 150.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 分组：模式切换
            Column {
                SettingSectionLabel("应用模式")
                SettingCard {
                    AppModeRow(
                        selectedMode = AppMode.Video,
                        onSelect = { target ->
                            if (target == AppMode.Reader) {
                                onSwitchToReaderMode()
                            }
                        },
                    )
                }
            }

            // 分组：数据服务
            Column {
                SettingSectionLabel("数据服务")
                SettingCard {
                    SubscriptionRow(
                        display = subscriptionDisplay,
                        onClick = {
                            configDialogIsEdit = false
                            configDialogInitialUrl = ""
                            configDialogInitialName = ""
                            showConfigDialog = true
                        },
                        onLongClick = {
                            configDialogIsEdit = true
                            configDialogInitialUrl = state.savedConfigUrl
                            configDialogInitialName = currentConfig?.name.orEmpty()
                            showConfigDialog = true
                        },
                        onHistoryClick = {
                            if (state.configs.any { it.url != state.savedConfigUrl }) {
                                showHistoryDialog = true
                            } else {
                                AppToast.show("没有可切换的订阅")
                            }
                        },
                    )
                    SettingDivider()
                    T4ShareSection(
                        enabled = state.t4ShareEnabled,
                        switching = state.t4ShareSwitching,
                        localUrl = state.t4LocalUrl,
                        lanUrl = state.t4LanUrl,
                        batteryOptimizationIgnored = state.batteryOptimizationIgnored,
                        onToggle = handleT4ShareToggle,
                        onCopyUrl = copyT4Url,
                        onOpenBatterySettings = openBatterySettings,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "TMDB",
                        value = if (state.tmdbConfig.enable) "已开启" else "已关闭",
                        onClick = onNavigateToTmdb,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "AI 大模型",
                        value = aiSettingSummary(state.aiConfig),
                        onClick = onNavigateToAi,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "豆瓣想看",
                        value = state.doubanUid.ifBlank { "未设置" },
                        onClick = { showDoubanDialog = true },
                    )
                    SettingDivider()
                    SettingRow(
                        title = "历史记录",
                        value = if (state.archiveTotalCount > 0) "${state.archiveTotalCount} 条" else "",
                        onClick = onNavigateToArchive,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "WebDAV同步",
                        value = if (state.webDavEnabled) "已开启" else "未开启",
                        onClick = onNavigateToWebDav,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "SMB共享",
                        value = if (state.smbConnectionCount > 0) "${state.smbConnectionCount} 台设备" else "未配置",
                        onClick = onNavigateToSmb,
                    )
                }
            }

            // 分组：外观
            Column {
                SettingSectionLabel("外观")
                SettingCard {
                    ThemeModeRow(
                        selectedMode = state.themeMode,
                        onSelect = viewModel::setThemeMode,
                    )
                    SettingDivider()
                    ThemeColorRow(
                        selectedArgb = state.themeColorArgb,
                        onClick = { showThemeColorPicker = true },
                    )
                }
            }

            // 分组：通用
            Column {
                SettingSectionLabel("通用")
                SettingCard {
                    SettingSwitchRow(
                        title = "小窗播放",
                        checked = state.autoPipEnabled,
                        onCheckedChange = viewModel::setAutoPipEnabled,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "缓存",
                        value = state.cacheSize,
                        onClick = { viewModel.clearCache() },
                    )
                    SettingDivider()
                    SettingRow(
                        title = "关于",
                        value = "轻影 ${BuildConfig.VERSION_NAME}",
                        onClick = { showAboutDialog = true },
                    )
                }
            }
        }
    }

    // 历史订阅弹窗
    if (showHistoryDialog) {
        SubscriptionHistoryDialog(
            configs = state.configs.filter { it.url != state.savedConfigUrl },
            onSelect = { url ->
                viewModel.import(url)
                showHistoryDialog = false
            },
            onEdit = { item ->
                showHistoryDialog = false
                configDialogIsEdit = true
                configDialogInitialUrl = item.url
                configDialogInitialName = item.name
                showConfigDialog = true
            },
            onDelete = { url ->
                viewModel.deleteConfig(url)
            },
            onDismiss = { showHistoryDialog = false },
        )
    }

    // 添加 / 编辑订阅弹窗
    if (showConfigDialog) {
        ConfigDialog(
            isEdit = configDialogIsEdit,
            initialUrl = configDialogInitialUrl,
            initialName = configDialogInitialName,
            onDismiss = {
                viewModel.consumeMessage()
                showConfigDialog = false
            },
            onConfirm = { url, name, pickedUri ->
                showConfigDialog = false
                viewModel.saveConfig(
                    url = url,
                    name = name,
                    pickedUri = pickedUri,
                    isEdit = configDialogIsEdit,
                    oldUrl = configDialogInitialUrl,
                )
            },
        )
    }

    // 豆瓣想看 uid 弹窗
    if (showDoubanDialog) {
        DoubanDialog(
            initialUid = state.doubanUid,
            onSave = { uid ->
                viewModel.saveDoubanUid(uid)
                showDoubanDialog = false
            },
            onDismiss = { showDoubanDialog = false },
        )
    }

    // 关于弹窗
    if (showAboutDialog) {
        AboutDialog(
            onDismiss = { showAboutDialog = false },
        )
    }

    // 自定义主题色选择器
    if (showThemeColorPicker) {
        ThemeColorPickerSheet(
            initialArgb = state.themeColorArgb,
            onConfirm = viewModel::setThemeColor,
            onDismiss = { showThemeColorPicker = false },
        )
    }

    // 导入成功自动跳回首页
    LaunchedEffect(viewModel) {
        viewModel.navigateHomeEvents.collect {
            onSwitchToHome()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SubscriptionRow(
    display: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onHistoryClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "订阅",
                fontSize = 16.sp,
                color = TextPrimary,
                fontWeight = FontWeight.Normal,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = display,
                fontSize = 14.sp,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
        IconButton(
            onClick = onHistoryClick,
            modifier = Modifier
                .padding(end = 8.dp)
                .size(40.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SwapHoriz,
                contentDescription = "切换订阅",
                modifier = Modifier.size(22.dp),
                tint = TextSecondary,
            )
        }
    }
}

private fun aiSettingSummary(config: AiConfig): String = when {
    config.hasRemoteModel -> config.modelId.ifBlank { config.provider.displayName }
    config.episodePurifyEnabled || config.searchTitlePurifyEnabled -> "本地规则"
    else -> "未配置"
}
