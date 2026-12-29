package com.mewbox.tv.ui.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaTransportState
import com.mewbox.tv.domain.dlna.DlnaCastState
import com.mewbox.tv.player.PlayerState
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.components.PanelAccent
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast
import kotlinx.coroutines.delay
import kotlin.math.abs

private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
private const val ANDROID_17_API_LEVEL = 37
private const val CAST_SEEK_STEP_MS = 15_000L

internal fun buildCurrentCastMedia(
    vodName: String,
    episodeName: String,
    playerState: PlayerState,
): DlnaCastMedia {
    val title = when {
        vodName.isNotBlank() && episodeName.isNotBlank() -> "$vodName - $episodeName"
        vodName.isNotBlank() -> vodName
        episodeName.isNotBlank() -> episodeName
        else -> playerState.title.ifBlank { "MewBox" }
    }
    return DlnaCastMedia(
        url = playerState.playUrl,
        title = title,
        headers = playerState.headers,
        positionMs = playerState.currentPosition.coerceAtLeast(0L),
    )
}

internal class CastSessionController(
    val castState: DlnaCastState,
    val onStartScan: () -> Unit,
    val onStopScan: () -> Unit,
    val onSelectDevice: (DlnaDevice) -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onSeekBy: (Long) -> Unit,
    val onStopCast: () -> Unit,
)

@Composable
internal fun rememberCastSessionController(
    castViewModel: DlnaCastViewModel,
    players: Players,
    playerState: PlayerState,
    vodName: String,
    episodeName: String,
): CastSessionController {
    val castState by castViewModel.state.collectAsStateWithLifecycle()
    val currentPlayerState by rememberUpdatedState(playerState)
    val currentVodName by rememberUpdatedState(vodName)
    val currentEpisodeName by rememberUpdatedState(episodeName)

    LaunchedEffect(castViewModel) {
        castViewModel.toastEvent.collect { message ->
            AppToast.show(message)
        }
    }

    // 选集 / 换源 / 切换清晰度后自动续投至当前已连接电视，并暂停本地播放
    LaunchedEffect(playerState.playUrl, castState.activeDevice?.udn) {
        val device = castState.activeDevice ?: return@LaunchedEffect
        if (castState.connectingDeviceId != null) return@LaunchedEffect
        val url = playerState.playUrl
        if (url.isBlank() || url == castState.activeRawMediaUrl) return@LaunchedEffect
        if (Players.isIsoFormat(url = url, name = currentEpisodeName)) return@LaunchedEffect
        val media = buildCurrentCastMedia(currentVodName, currentEpisodeName, currentPlayerState)
        castViewModel.castTo(device, media) {
            players.pause()
        }
    }

    DisposableEffect(castViewModel) {
        onDispose {
            castViewModel.stopScan()
        }
    }

    return CastSessionController(
        castState = castState,
        onStartScan = { castViewModel.startScan() },
        onStopScan = { castViewModel.stopScan() },
        onSelectDevice = { device ->
            val st = currentPlayerState
            val url = st.playUrl
            when {
                url.isBlank() -> AppToast.show("暂无可投屏播放地址")
                Players.isIsoFormat(url = url, name = currentEpisodeName) -> AppToast.show("当前视频格式暂不支持投屏")
                else -> {
                    val media = buildCurrentCastMedia(currentVodName, currentEpisodeName, st)
                    castViewModel.castTo(device, media) {
                        players.pause()
                    }
                }
            }
        },
        onTogglePlayPause = { castViewModel.togglePlayPause() },
        onSeekTo = { castViewModel.seekTo(it) },
        onSeekBy = { castViewModel.seekBy(it) },
        onStopCast = {
            castViewModel.stopCast { resumeMs ->
                if (resumeMs > 0L) {
                    players.seekTo(resumeMs)
                } else {
                    players.resume()
                }
            }
        },
    )
}

private fun isLocalNetworkGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < ANDROID_17_API_LEVEL) return true
    return ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) ==
        PackageManager.PERMISSION_GRANTED
}

/**
 * 播放器 DLNA 投屏设备选择抽屉（横屏右侧贴边面板 / 竖屏底部圆角 Sheet）。
 */
@Composable
internal fun PlayerCastDrawer(
    castState: DlnaCastState,
    isLandscape: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onSelectDevice: (DlnaDevice) -> Unit,
    onStopCast: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var hasLocalNetworkPermission by remember { mutableStateOf(isLocalNetworkGranted(context)) }
    val currentOnStartScan by rememberUpdatedState(onStartScan)
    val currentOnStopScan by rememberUpdatedState(onStopScan)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasLocalNetworkPermission = granted || isLocalNetworkGranted(context)
        if (hasLocalNetworkPermission) {
            currentOnStartScan()
        }
    }

    LaunchedEffect(hasLocalNetworkPermission) {
        if (hasLocalNetworkPermission) {
            currentOnStartScan()
        } else if (Build.VERSION.SDK_INT >= ANDROID_17_API_LEVEL) {
            permissionLauncher.launch(LOCAL_NETWORK_PERMISSION)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            currentOnStopScan()
        }
    }

    PlayerDrawerShell(
        onDismiss = onDismiss,
        isLandscape = isLandscape,
    ) {
        // 顶部标题与刷新按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "DLNA 投屏",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(enabled = hasLocalNetworkPermission && !castState.isScanning) {
                        onStartScan()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (castState.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MewBoxTheme.colors.panelAccent,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "重新搜索设备",
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 当前已投屏状态卡
        val activeDevice = castState.activeDevice
        if (activeDevice != null) {
            ActiveCastDeviceCard(
                device = activeDevice,
                onStopCast = {
                    onStopCast()
                    onDismiss()
                },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        // 错误提示条
        val err = castState.errorMessage
        if (!err.isNullOrBlank()) {
            Text(
                text = err,
                color = Color(0xFFFF8A80),
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x33FF5252))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        // 设备列表区域
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when {
                !hasLocalNetworkPermission -> {
                    CastEmptyState(
                        title = "需要本地网络权限以搜索局域网电视",
                        actionText = "去授权",
                        onAction = { permissionLauncher.launch(LOCAL_NETWORK_PERMISSION) },
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                castState.devices.isEmpty() && castState.isScanning -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.5.dp,
                            color = MewBoxTheme.colors.panelAccent,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "正在搜索局域网 DLNA 设备…",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 13.sp,
                        )
                    }
                }

                castState.devices.isEmpty() -> {
                    CastEmptyState(
                        title = "未发现可用投屏设备\n请确认手机与电视处于同一 Wi-Fi",
                        actionText = "重新搜索",
                        onAction = onStartScan,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = castState.devices,
                            key = { it.udn },
                        ) { device ->
                            val isActive = activeDevice?.udn == device.udn
                            val isConnecting = castState.connectingDeviceId == device.udn
                            DlnaDeviceRow(
                                device = device,
                                isActive = isActive,
                                isConnecting = isConnecting,
                                onClick = {
                                    if (!isConnecting) {
                                        onSelectDevice(device)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveCastDeviceCard(
    device: DlnaDevice,
    onStopCast: () -> Unit,
) {
    val accent = MewBoxTheme.colors.panelAccent
    Surface(
        color = accent.copy(alpha = 0.16f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.CastConnected,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "正在投屏 · ${device.friendlyName}",
                    color = Color.White,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = device.host,
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onStopCast)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "退出投屏",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun DlnaDeviceRow(
    device: DlnaDevice,
    isActive: Boolean,
    isConnecting: Boolean,
    onClick: () -> Unit,
) {
    val accent = PanelAccent
    Surface(
        onClick = onClick,
        color = if (isActive) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = if (isActive) accent else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.friendlyName,
                    color = if (isActive) accent else Color.White,
                    fontSize = 14.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildString {
                    append(device.host)
                    if (device.modelName.isNotBlank() && device.modelName != device.friendlyName) {
                        append(" · ").append(device.modelName)
                    }
                }
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isConnecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = accent,
                )
            } else if (isActive) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "已连接",
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CastEmptyState(
    title: String,
    actionText: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MewBoxTheme.colors.panelAccent.copy(alpha = 0.24f))
                .clickable(onClick = onAction)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = actionText,
                color = MewBoxTheme.colors.panelAccent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * 投屏中全屏遥控浮层：
 * 接管本地播放视窗交互，提供远端进度拖动、播放/暂停、快进快退、选集续投、换设备与退出投屏控制。
 */
@Composable
internal fun PlayerCastingOverlay(
    castState: DlnaCastState,
    vodName: String,
    currentEpisodeName: String,
    showEpisodeEntry: Boolean,
    fallbackDurationMs: Long,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onOpenEpisodeDrawer: () -> Unit,
    onSwitchDevice: () -> Unit,
    onStopCast: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeDevice = castState.activeDevice ?: return
    val insets = rememberPlayerSafeInsets()
    val accent = MewBoxTheme.colors.panelAccent
    val durationMs = castState.remoteDurationMs.takeIf { it > 0L }
        ?: fallbackDurationMs.coerceAtLeast(0L)

    var userDragging by remember { mutableStateOf(false) }
    var sliderRatio by remember { mutableFloatStateOf(0f) }
    var pendingSeekTarget by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(castState.remotePositionMs, pendingSeekTarget) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        if (abs(castState.remotePositionMs - target) <= 2000L) {
            pendingSeekTarget = null
        }
    }

    LaunchedEffect(pendingSeekTarget) {
        if (pendingSeekTarget != null) {
            delay(3000L)
            pendingSeekTarget = null
        }
    }

    val displayedPosition = when {
        userDragging -> (sliderRatio * durationMs).toLong()
        pendingSeekTarget != null -> pendingSeekTarget ?: castState.remotePositionMs
        else -> castState.remotePositionMs
    }
    val progressRatio = when {
        userDragging -> sliderRatio
        durationMs > 0L -> (displayedPosition.toFloat() / durationMs).coerceIn(0f, 1f)
        else -> 0f
    }

    val isRemotePlaying = castState.transportState == DlnaTransportState.PLAYING ||
        castState.transportState == DlnaTransportState.TRANSITIONING
    val statusText = when (castState.transportState) {
        DlnaTransportState.PLAYING -> "电视播放中"
        DlnaTransportState.PAUSED -> "电视已暂停"
        DlnaTransportState.TRANSITIONING -> "电视缓冲中…"
        DlnaTransportState.STOPPED -> "电视已停止"
        DlnaTransportState.IDLE -> "已连接电视"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xEB0B0C11)),
    ) {
        // 顶部返回与选集入口
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(
                    start = insets.horizontal + 10.dp,
                    end = insets.horizontal + 14.dp,
                    top = insets.top + 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            val title = buildString {
                append(castState.activeMediaTitle.ifBlank { vodName })
                if (currentEpisodeName.isNotBlank() && !castState.activeMediaTitle.contains(currentEpisodeName)) {
                    append(" · ").append(currentEpisodeName)
                }
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showEpisodeEntry) {
                Spacer(modifier = Modifier.width(10.dp))
                BottomCapsuleButton(
                    text = "选集/线路",
                    onClick = onOpenEpisodeDrawer,
                )
            }
        }

        // 中央远端遥控面板
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .padding(horizontal = insets.horizontal + 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CastConnected,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "正在投屏 · ${activeDevice.friendlyName}",
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = statusText,
                color = accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            )

            Spacer(modifier = Modifier.height(20.dp))

            // 远端进度与总时长
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Medium)) {
                            append(Players.formatDuration(displayedPosition))
                        }
                        withStyle(SpanStyle(color = Color.White.copy(alpha = 0.55f))) {
                            append(" / ")
                            append(if (durationMs > 0L) Players.formatDuration(durationMs) else "--:--")
                        }
                    },
                    style = TextStyle(
                        fontSize = 12.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            VideoPlayerProgressBar(
                progress = progressRatio,
                bufferedProgress = 0f,
                onSeekStart = { userDragging = true },
                onSeek = { ratio ->
                    userDragging = true
                    sliderRatio = ratio
                },
                onSeekFinished = { ratio ->
                    userDragging = false
                    if (durationMs > 0L) {
                        val target = (ratio * durationMs).toLong()
                        pendingSeekTarget = target
                        onSeekTo(target)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(18.dp))

            // 快退 15 秒 / 播放暂停 / 快进 15 秒
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                CastRoundControlButton(
                    icon = Icons.Rounded.Replay10,
                    contentDescription = "快退15秒",
                    sizeDp = 44,
                    iconSizeDp = 24,
                    backgroundColor = Color.White.copy(alpha = 0.1f),
                    onClick = { onSeekBy(-CAST_SEEK_STEP_MS) },
                )
                CastRoundControlButton(
                    icon = if (isRemotePlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isRemotePlaying) "暂停" else "播放",
                    sizeDp = 56,
                    iconSizeDp = 30,
                    backgroundColor = accent.copy(alpha = 0.28f),
                    iconTint = Color.White,
                    onClick = onTogglePlayPause,
                )
                CastRoundControlButton(
                    icon = Icons.Rounded.Forward10,
                    contentDescription = "快进15秒",
                    sizeDp = 44,
                    iconSizeDp = 24,
                    backgroundColor = Color.White.copy(alpha = 0.1f),
                    onClick = { onSeekBy(CAST_SEEK_STEP_MS) },
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            // 切换设备与退出投屏
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CastActionPill(
                    text = "切换设备",
                    backgroundColor = Color.White.copy(alpha = 0.12f),
                    textColor = Color.White,
                    onClick = onSwitchDevice,
                )
                CastActionPill(
                    text = "退出投屏",
                    backgroundColor = Color(0x33FF5252),
                    textColor = Color(0xFFFF8A80),
                    onClick = onStopCast,
                )
            }
        }
    }
}

@Composable
private fun CastRoundControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    sizeDp: Int,
    iconSizeDp: Int,
    backgroundColor: Color,
    iconTint: Color = Color.White,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(backgroundColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(iconSizeDp.dp),
        )
    }
}

@Composable
private fun CastActionPill(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(backgroundColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
