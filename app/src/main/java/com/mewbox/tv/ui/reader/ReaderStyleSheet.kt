package com.mewbox.tv.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.ReaderPageMode
import com.mewbox.tv.bean.ReaderPaperTheme
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.theme.ReaderColors
import com.mewbox.tv.ui.theme.rememberReaderColors
import java.util.Locale
import kotlin.math.roundToInt

/** 阅读器底部排版样式调节面板（字号 / 行距 / 翻页模式 / 纸张主题） */
@Composable
fun ReaderStyleSheet(
    settings: ReaderSettings,
    readerColors: ReaderColors,
    onFontSizeChange: (Float) -> Unit,
    onLineHeightChange: (Float) -> Unit,
    onPageModeChange: (ReaderPageMode) -> Unit,
    onPaperThemeChange: (ReaderPaperTheme) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = OverlayTokens.SheetCorner, topEnd = OverlayTokens.SheetCorner),
        color = readerColors.chromeBg,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 字号调节
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "字号",
                    fontSize = 14.sp,
                    color = readerColors.secondaryText,
                    modifier = Modifier.width(48.dp),
                )
                StyleStepButton(
                    label = "A-",
                    enabled = settings.fontSizeSp > 14f,
                    readerColors = readerColors,
                    onClick = { onFontSizeChange((settings.fontSizeSp - 1f).coerceAtLeast(14f)) },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${settings.fontSizeSp.toInt()}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readerColors.onBackground,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                StyleStepButton(
                    label = "A+",
                    enabled = settings.fontSizeSp < 32f,
                    readerColors = readerColors,
                    onClick = { onFontSizeChange((settings.fontSizeSp + 1f).coerceAtMost(32f)) },
                    modifier = Modifier.weight(1f),
                )
            }

            // 行距调节
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "行距",
                    fontSize = 14.sp,
                    color = readerColors.secondaryText,
                    modifier = Modifier.width(48.dp),
                )
                StyleStepButton(
                    label = "-",
                    enabled = settings.lineHeightMultiplier > 1.201f,
                    readerColors = readerColors,
                    onClick = {
                        val next = ((settings.lineHeightMultiplier - 0.05f) * 20f).roundToInt() / 20f
                        onLineHeightChange(next.coerceAtLeast(1.2f))
                    },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = String.format(Locale.US, "%.2f", settings.lineHeightMultiplier),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readerColors.onBackground,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                StyleStepButton(
                    label = "+",
                    enabled = settings.lineHeightMultiplier < 2.299f,
                    readerColors = readerColors,
                    onClick = {
                        val next = ((settings.lineHeightMultiplier + 0.05f) * 20f).roundToInt() / 20f
                        onLineHeightChange(next.coerceAtMost(2.3f))
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            // 翻页模式
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "翻页",
                    fontSize = 14.sp,
                    color = readerColors.secondaryText,
                    modifier = Modifier.width(48.dp),
                )
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderPageMode.entries.forEach { mode ->
                        OptionChip(
                            label = mode.label,
                            selected = settings.pageMode == mode,
                            readerColors = readerColors,
                            onClick = { onPageModeChange(mode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 纸张主题
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "主题",
                    fontSize = 14.sp,
                    color = readerColors.secondaryText,
                    modifier = Modifier.width(48.dp),
                )
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderPaperTheme.entries.forEach { theme ->
                        val previewColors = rememberReaderColors(theme)
                        val selected = settings.paperTheme == theme
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPaperThemeChange(theme) },
                            shape = RoundedCornerShape(10.dp),
                            color = previewColors.background,
                            border = BorderStroke(
                                width = if (selected) 1.75.dp else 0.75.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else readerColors.divider,
                            ),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = theme.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = previewColors.onBackground,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StyleStepButton(
    label: String,
    enabled: Boolean,
    readerColors: ReaderColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
        shape = shape,
        color = readerColors.onBackground.copy(alpha = if (readerColors.isDark) 0.08f else 0.06f),
        border = BorderStroke(0.75.dp, readerColors.divider),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    readerColors.onBackground
                } else {
                    readerColors.secondaryText.copy(alpha = 0.45f)
                },
            )
        }
    }
}

@Composable
private fun OptionChip(
    label: String,
    selected: Boolean,
    readerColors: ReaderColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        } else {
            readerColors.background.copy(alpha = 0.6f)
        },
        border = BorderStroke(
            width = if (selected) 1.2.dp else 0.75.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else readerColors.divider,
        ),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary else readerColors.onBackground,
                maxLines = 1,
            )
        }
    }
}
