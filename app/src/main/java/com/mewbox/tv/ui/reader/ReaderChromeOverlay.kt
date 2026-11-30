package com.mewbox.tv.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetPrimaryButton
import com.mewbox.tv.ui.components.MewSheetSecondaryButton
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.theme.ReaderColors
import java.util.Locale

@Composable
internal fun ReaderReturnToTtsFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .navigationBarsPadding()
            .padding(end = 18.dp, bottom = 48.dp)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "回到朗读位置",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

@Composable
internal fun ReaderTopChromeBar(
    bookTitle: String,
    chapterTitle: String,
    isTtsForThisBook: Boolean,
    readerColors: ReaderColors,
    onBack: () -> Unit,
    onToggleTts: () -> Unit,
    onOpenChapters: () -> Unit,
) {
    Surface(
        color = readerColors.chromeBg,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(54.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = readerColors.onBackground,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bookTitle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readerColors.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = chapterTitle,
                    fontSize = 11.5.sp,
                    color = readerColors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleTts) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = "听书",
                    tint = if (isTtsForThisBook) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        readerColors.onBackground
                    },
                )
            }
            IconButton(onClick = onOpenChapters) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.List,
                    contentDescription = "目录",
                    tint = readerColors.onBackground,
                )
            }
        }
    }
}

@Composable
internal fun ReaderBottomChromeBar(
    chapterIndex: Int,
    totalChapters: Int,
    isTtsForThisBook: Boolean,
    ttsState: TtsUiState,
    readerColors: ReaderColors,
    onPrevChapter: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenStyleSheet: () -> Unit,
    onOpenSettings: () -> Unit,
    onNextChapter: () -> Unit,
    onPrevTtsSentence: () -> Unit,
    onToggleTtsPlayPause: () -> Unit,
    onNextTtsSentence: () -> Unit,
    onCycleTtsRate: () -> Unit,
    onCycleTtsEngine: () -> Unit,
    onStopTts: () -> Unit,
) {
    Surface(
        color = readerColors.chromeBg,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isTtsForThisBook) {
                TtsInlineControlBar(
                    ttsState = ttsState,
                    readerColors = readerColors,
                    onPrev = onPrevTtsSentence,
                    onToggle = onToggleTtsPlayPause,
                    onNext = onNextTtsSentence,
                    onCycleRate = onCycleTtsRate,
                    onCycleEngine = onCycleTtsEngine,
                    onStop = onStopTts,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onPrevChapter,
                    enabled = chapterIndex > 0,
                ) { Text("上一章") }

                TextButton(onClick = onOpenChapters) {
                    Text("目录 ${chapterIndex + 1}/${totalChapters.coerceAtLeast(1)}")
                }

                TextButton(onClick = onOpenStyleSheet) { Text("排版") }

                TextButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("语音")
                }

                TextButton(
                    onClick = onNextChapter,
                    enabled = chapterIndex + 1 < totalChapters,
                ) { Text("下一章") }
            }
        }
    }
}

@Composable
internal fun ReaderExitTtsSheet(
    onKeepPlayingAndExit: () -> Unit,
    onStopAndExit: () -> Unit,
    onDismiss: () -> Unit,
) {
    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        val dismiss = LocalMewOverlayDismiss.current ?: onDismiss
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = "正在听书",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "退出阅读界面后，是否保持在后台继续朗读？",
                fontSize = 14.sp,
                color = OverlayTokens.TextSecondary,
            )
            Spacer(Modifier.height(18.dp))
            MewSheetPrimaryButton(
                text = "后台继续听",
                onClick = onKeepPlayingAndExit,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(OverlayTokens.ButtonSpacing))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OverlayTokens.ButtonSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MewSheetSecondaryButton(
                    text = "取消",
                    onClick = dismiss,
                    modifier = Modifier.weight(1f),
                )
                MewSheetSecondaryButton(
                    text = "停止并退出",
                    onClick = onStopAndExit,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun TtsInlineControlBar(
    ttsState: TtsUiState,
    readerColors: ReaderColors,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onCycleRate: () -> Unit,
    onCycleEngine: () -> Unit,
    onStop: () -> Unit,
) {
    val isPlaying = ttsState.isPlayingOrLoading
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = readerColors.background.copy(alpha = 0.7f),
        border = BorderStroke(0.5.dp, readerColors.divider),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrev, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一句", tint = readerColors.onBackground)
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "下一句", tint = readerColors.onBackground)
            }

            Spacer(Modifier.weight(1f))

            TextButton(onClick = onCycleRate) {
                Text(
                    text = String.format(Locale.US, "%.1fx", ttsState.rate),
                    fontSize = 12.5.sp,
                    color = readerColors.onBackground,
                )
            }
            TextButton(onClick = onCycleEngine) {
                Text(
                    text = when (ttsState.engineType) {
                        TtsEngineType.Edge -> "Edge"
                        TtsEngineType.OpenAi -> "HTTP"
                        TtsEngineType.System -> "系统"
                    },
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Stop, contentDescription = "停止听书", tint = readerColors.secondaryText)
            }
        }
    }
}
