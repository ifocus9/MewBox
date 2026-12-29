package com.mewbox.tv.ui.smb

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.ui.player.FullScreenEpisodeDrawer
import com.mewbox.tv.ui.player.LocalPipState
import com.mewbox.tv.ui.player.PlayerAdaptiveSheetHost
import com.mewbox.tv.ui.player.PlayerToastPill
import com.mewbox.tv.ui.player.PlayerWindowEffects
import com.mewbox.tv.ui.player.RegisterPipPlayback
import com.mewbox.tv.ui.player.VideoPlayerViewport
import com.mewbox.tv.ui.theme.MewBoxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * SMB 电脑视频零拷贝全屏直连播放页：
 * 直接复用 [VideoPlayerViewport] 与 [FullScreenEpisodeDrawer]，支持同目录视频连播与音轨/字幕/倍速控制。
 */
@Composable
fun SmbPlayScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SmbPlayViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playerState by viewModel.players.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showEpisodeDrawer by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    val isInPipMode = LocalPipState.current.isInPipMode
    var playerBounds by remember { mutableStateOf<android.graphics.Rect?>(null) }

    LaunchedEffect(isInPipMode) {
        if (isInPipMode) {
            showEpisodeDrawer = false
        }
    }

    fun exit() {
        if (showEpisodeDrawer) {
            showEpisodeDrawer = false
            return
        }
        if (isExiting) return
        isExiting = true
        viewModel.players.stop()
        onBack()
    }

    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { msg ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val job = launch {
                snackbarHostState.showSnackbar(
                    message = msg,
                    duration = SnackbarDuration.Indefinite,
                )
            }
            delay(1800)
            snackbarHostState.currentSnackbarData?.dismiss()
            job.cancel()
            viewModel.clearToast()
        }
    }

    BackHandler { exit() }

    MewBoxTheme(darkTheme = true) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            PlayerWindowEffects(
                isFullscreen = true,
                playerState = playerState,
                keepScreenOnExtra = state.isLoading,
            )

            RegisterPipPlayback(
                isActive = !isExiting,
                playerState = playerState,
                isExiting = isExiting,
                sourceRect = playerBounds,
            )

            VideoPlayerViewport(
                vod = state.vod,
                players = viewModel.players,
                playerState = playerState,
                currentEpisodeName = state.currentEpisode?.name.orEmpty(),
                hasPrevEpisode = state.hasPrevious,
                hasNextEpisode = state.hasNext,
                isResolvingPlay = state.isLoading,
                isAutoSearching = false,
                autoSearchMessage = null,
                onBack = { exit() },
                onPlayPauseToggle = { viewModel.players.togglePlayPause() },
                onSeekTo = { viewModel.players.seekTo(it) },
                onPlayPrevious = { viewModel.playPrevious() },
                onPlayNext = { viewModel.playNext() },
                onRefreshPlayback = { viewModel.refreshPlayback() },
                onOpenEpisodeDrawer = { showEpisodeDrawer = true },
                onSelectTrack = { viewModel.selectTrack(it) },
                onDisableTrack = { viewModel.setTrackTypeDisabled(it, true) },
                onResetToDefault = { viewModel.resetTrackTypeToDefault(it) },
                onPlayerBoundsChanged = { playerBounds = it },
                modifier = Modifier.fillMaxSize(),
            )

            if (!isInPipMode) {
                PlayerAdaptiveSheetHost(
                    visible = showEpisodeDrawer,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    FullScreenEpisodeDrawer(
                        flags = state.vod.playFlags,
                        currentFlag = state.flag,
                        episodes = state.episodes,
                        currentEpisode = state.currentEpisode,
                        isReversed = state.isEpisodeReversed,
                        isCompactEpisodeTitle = state.isCompactEpisodeTitle,
                        onToggleSort = { viewModel.toggleEpisodeSort() },
                        onToggleCompact = { viewModel.toggleEpisodeCompact() },
                        onSelectEpisode = { ep ->
                            viewModel.selectEpisode(ep)
                            showEpisodeDrawer = false
                        },
                        onClose = { showEpisodeDrawer = false },
                    )
                }
            }

            if (isExiting) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                )
            }

            if (!isInPipMode) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(bottom = 96.dp),
                ) { data ->
                    PlayerToastPill(message = data.visuals.message)
                }
            }
        }
    }
}
