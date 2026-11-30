package com.mewbox.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.mewbox.tv.bean.ReaderPaperTheme

/** 阅读器纸张与控件配色快照 */
@Immutable
data class ReaderColors(
    val background: Color,
    val onBackground: Color,
    val secondaryText: Color,
    val highlightBg: Color,
    val highlightText: Color,
    val chromeBg: Color,
    val divider: Color,
    val isDark: Boolean,
)

@Composable
@ReadOnlyComposable
fun rememberReaderColors(paperTheme: ReaderPaperTheme): ReaderColors {
    val scheme = MaterialTheme.colorScheme
    val systemDark = scheme.background.luminance() < 0.5f
    return when (paperTheme) {
        ReaderPaperTheme.System -> ReaderColors(
            background = scheme.background,
            onBackground = scheme.onBackground,
            secondaryText = scheme.onSurfaceVariant,
            highlightBg = scheme.primary.copy(alpha = if (systemDark) 0.28f else 0.16f),
            highlightText = scheme.onBackground,
            chromeBg = scheme.surface,
            divider = scheme.outlineVariant,
            isDark = systemDark,
        )
        ReaderPaperTheme.Sepia -> ReaderColors(
            background = Color(0xFFF4ECD8),
            onBackground = Color(0xFF3A2E1F),
            secondaryText = Color(0xFF7B6B54),
            highlightBg = scheme.primary.copy(alpha = 0.18f),
            highlightText = Color(0xFF2B2012),
            chromeBg = Color(0xFFEBE0C6),
            divider = Color(0xFFD7C8AA),
            isDark = false,
        )
        ReaderPaperTheme.Green -> ReaderColors(
            background = Color(0xFFE3EDCD),
            onBackground = Color(0xFF223020),
            secondaryText = Color(0xFF5A6E57),
            highlightBg = scheme.primary.copy(alpha = 0.18f),
            highlightText = Color(0xFF162214),
            chromeBg = Color(0xFFD5E4B8),
            divider = Color(0xFFC1D4A0),
            isDark = false,
        )
        ReaderPaperTheme.Night -> ReaderColors(
            background = Color(0xFF101216),
            onBackground = Color(0xFFB7BDC8),
            secondaryText = Color(0xFF747B88),
            highlightBg = scheme.primary.copy(alpha = 0.28f),
            highlightText = Color(0xFFE6EAF2),
            chromeBg = Color(0xFF181B21),
            divider = Color(0xFF262A33),
            isDark = true,
        )
    }
}
