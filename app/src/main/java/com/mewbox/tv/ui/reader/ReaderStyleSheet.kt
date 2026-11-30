package com.mewbox.tv.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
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
                OutlinedButton(
                    onClick = { onFontSizeChange((settings.fontSizeSp - 1f).coerceAtLeast(14f)) },
                    modifier = Modifier.weight(1f),
                ) { Text("A-", color = readerColors.onBackground) }
                Text(
                    text = "${settings.fontSizeSp.toInt()}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readerColors.onBackground,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                OutlinedButton(
                    onClick = { onFontSizeChange((settings.fontSizeSp + 1f).coerceAtMost(32f)) },
                    modifier = Modifier.weight(1f),
                ) { Text("A+", color = readerColors.onBackground) }
            }

            // 行距调节
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "行距",
                    fontSize = 14.sp,
                    color = readerColors.secondaryText,
                    modifier = Modifier.width(48.dp),
                )
                OutlinedButton(
                    onClick = {
                        val next = ((settings.lineHeightMultiplier - 0.05f) * 20f).roundToInt() / 20f
                        onLineHeightChange(next.coerceAtLeast(1.2f))
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("-", fontSize = 16.sp, color = readerColors.onBackground) }
                Text(
                    text = String.format(Locale.US, "%.2f", settings.lineHeightMultiplier),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = readerColors.onBackground,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                OutlinedButton(
                    onClick = {
                        val next = ((settings.lineHeightMultiplier + 0.05f) * 20f).roundToInt() / 20f
                        onLineHeightChange(next.coerceAtMost(2.3f))
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("+", fontSize = 16.sp, color = readerColors.onBackground) }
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
private fun OptionChip(
    label: String,
    selected: Boolean,
    readerColors: ReaderColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(34.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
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
