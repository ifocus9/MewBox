package com.mewbox.tv.ui.player

import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Rational
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.common.util.UnstableApi
import com.mewbox.tv.player.PlaybackState
import com.mewbox.tv.player.PlayerState

internal const val ACTION_PIP_CONTROL = "com.mewbox.tv.action.PIP_CONTROL"
internal const val EXTRA_PIP_COMMAND = "command"
internal const val PIP_CMD_PLAY_PAUSE = 1
internal const val PIP_CMD_REWIND = 2
internal const val PIP_CMD_FAST_FORWARD = 3
internal const val PIP_SEEK_STEP_MS = 10_000L

/**
 * 画中画（PiP）纯逻辑策略：
 * - 宽高比钳位在 Android 系统合法区间内，防止超宽/极窄视频触发 IllegalArgumentException
 * - 自动进小窗与退出暂停判定集中收敛，便于单测直接验证
 */
internal object PipPolicy {
    const val DEFAULT_ASPECT_WIDTH = 16
    const val DEFAULT_ASPECT_HEIGHT = 9

    // Android 系统要求宽高比处于 [1/2.39, 2.39/1]；保留浮点余量避免边界误差抛异常
    const val MIN_ASPECT_RATIO = 100f / 238f
    const val MAX_ASPECT_RATIO = 238f / 100f

    fun computeClampedAspectRatio(videoWidth: Int, videoHeight: Int): Pair<Int, Int> {
        if (videoWidth <= 0 || videoHeight <= 0) {
            return DEFAULT_ASPECT_WIDTH to DEFAULT_ASPECT_HEIGHT
        }
        val ratio = videoWidth.toFloat() / videoHeight.toFloat()
        return when {
            ratio > MAX_ASPECT_RATIO -> 238 to 100
            ratio < MIN_ASPECT_RATIO -> 100 to 238
            else -> videoWidth to videoHeight
        }
    }

    fun toRational(videoWidth: Int, videoHeight: Int): Rational {
        val (w, h) = computeClampedAspectRatio(videoWidth, videoHeight)
        return Rational(w, h)
    }

    fun shouldAutoEnterPip(
        isPlayerActive: Boolean,
        isPlaying: Boolean,
        playbackState: PlaybackState,
        isSettingEnabled: Boolean,
        isExiting: Boolean,
    ): Boolean {
        return isSettingEnabled &&
            isPlayerActive &&
            !isExiting &&
            (isPlaying || playbackState == PlaybackState.BUFFERING)
    }

    fun shouldPauseOnStop(
        isInPipMode: Boolean,
        isChangingConfigurations: Boolean,
        isPlaying: Boolean,
    ): Boolean {
        return !isInPipMode && !isChangingConfigurations && isPlaying
    }
}

/** 播放页面向宿主 Activity 上报的画中画实时状态快照。 */
data class PipRegistration(
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isPlaying: Boolean = false,
    val playbackState: PlaybackState = PlaybackState.IDLE,
    val isExiting: Boolean = false,
    val sourceRect: Rect? = null,
)

/** Activity 向下透传给 Compose 树的只读 PiP 状态与调度入口。 */
data class PipHostState(
    val isInPipMode: Boolean = false,
    val isPipSupported: Boolean = false,
    val requestEnterPip: () -> Unit = {},
    val updateRegistration: (PipRegistration?) -> Unit = {},
)

val LocalPipState = staticCompositionLocalOf { PipHostState() }

@OptIn(UnstableApi::class)
internal fun buildPictureInPictureParams(
    context: Context,
    registration: PipRegistration?,
    autoEnterEnabled: Boolean,
): PictureInPictureParams {
    val isPlaying = registration?.isPlaying == true
    val actions = listOf(
        createPipRemoteAction(
            context = context,
            command = PIP_CMD_REWIND,
            iconResId = androidx.media3.ui.R.drawable.exo_icon_rewind,
            title = "快退 10 秒",
        ),
        createPipRemoteAction(
            context = context,
            command = PIP_CMD_PLAY_PAUSE,
            iconResId = if (isPlaying) {
                androidx.media3.ui.R.drawable.exo_icon_pause
            } else {
                androidx.media3.ui.R.drawable.exo_icon_play
            },
            title = if (isPlaying) "暂停" else "播放",
        ),
        createPipRemoteAction(
            context = context,
            command = PIP_CMD_FAST_FORWARD,
            iconResId = androidx.media3.ui.R.drawable.exo_icon_fastforward,
            title = "快进 10 秒",
        ),
    )

    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(
            PipPolicy.toRational(
                videoWidth = registration?.videoWidth ?: 0,
                videoHeight = registration?.videoHeight ?: 0,
            ),
        )
        .setActions(actions)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setAutoEnterEnabled(autoEnterEnabled)
        builder.setSeamlessResizeEnabled(true)
        registration?.sourceRect?.takeIf { !it.isEmpty }?.let { rect ->
            builder.setSourceRectHint(rect)
        }
    }

    return builder.build()
}

private fun createPipRemoteAction(
    context: Context,
    command: Int,
    iconResId: Int,
    title: String,
): RemoteAction {
    val intent = Intent(ACTION_PIP_CONTROL)
        .setPackage(context.packageName)
        .putExtra(EXTRA_PIP_COMMAND, command)
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        command,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return RemoteAction(
        Icon.createWithResource(context, iconResId),
        title,
        title,
        pendingIntent,
    )
}

internal fun isPipPermissionAllowed(context: Context): Boolean {
    return runCatching {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return@runCatching true
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                Process.myUid(),
                context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                Process.myUid(),
                context.packageName,
            )
        }
        mode != AppOpsManager.MODE_IGNORED && mode != AppOpsManager.MODE_ERRORED
    }.getOrDefault(true)
}

/**
 * 在活跃视频播放页中注册画中画状态；切出播放页时自动注销。
 * 注意：仅订阅低频关键字段（播放态、宽高、视窗边界），避免每 500ms 进度轮询重建 PiP 参数。
 */
@Composable
fun RegisterPipPlayback(
    isActive: Boolean,
    playerState: PlayerState,
    isExiting: Boolean,
    sourceRect: Rect?,
) {
    val pipState = LocalPipState.current

    LaunchedEffect(
        pipState,
        isActive,
        isExiting,
        playerState.isPlaying,
        playerState.playbackState,
        playerState.videoWidth,
        playerState.videoHeight,
        sourceRect,
    ) {
        if (isActive && !isExiting) {
            pipState.updateRegistration(
                PipRegistration(
                    videoWidth = playerState.videoWidth,
                    videoHeight = playerState.videoHeight,
                    isPlaying = playerState.isPlaying,
                    playbackState = playerState.playbackState,
                    isExiting = false,
                    sourceRect = sourceRect,
                ),
            )
        } else {
            pipState.updateRegistration(null)
        }
    }

    DisposableEffect(pipState) {
        onDispose {
            pipState.updateRegistration(null)
        }
    }
}
