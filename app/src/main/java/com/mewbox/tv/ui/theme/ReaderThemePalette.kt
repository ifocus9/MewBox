package com.mewbox.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.mewbox.tv.bean.ReaderPaperTheme
import kotlin.math.abs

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

/** 一套布面纸封面配色：底色、书脊压痕色、书名色、次级文字色 */
@Immutable
data class BookClothTone(
    val background: Color,
    val spine: Color,
    val title: Color,
    val subtitle: Color,
)

/** 低饱和纸布色（对齐 yuyue 书架：亚麻 / 雾绿 / 石板蓝 / 陶土 / 藤紫 / 赭黄） */
private val LIGHT_CLOTH_TONES = listOf(
    BookClothTone(Color(0xFFE9E3D7), Color(0xFFD6CEC1), Color(0xFF3A342B), Color(0xFF7A7266)),
    BookClothTone(Color(0xFFDDE5E1), Color(0xFFC7D2CC), Color(0xFF2C3A34), Color(0xFF6E7C74)),
    BookClothTone(Color(0xFFDEE3EC), Color(0xFFC4CBDA), Color(0xFF333B47), Color(0xFF6B7686)),
    BookClothTone(Color(0xFFEBE0DA), Color(0xFFD6C6BD), Color(0xFF4A3A33), Color(0xFF8A7469)),
    BookClothTone(Color(0xFFE5E1EB), Color(0xFFD0C9DC), Color(0xFF3B3542), Color(0xFF7A7186)),
    BookClothTone(Color(0xFFEBE6D6), Color(0xFFD8CFB6), Color(0xFF413B2C), Color(0xFF7C735C)),
)

private val DARK_CLOTH_TONES = listOf(
    BookClothTone(Color(0xFF322D27), Color(0xFF241F1A), Color(0xFFF2EDE3), Color(0xFFB3A99A)),
    BookClothTone(Color(0xFF27302D), Color(0xFF1B2320), Color(0xFFEDF3EF), Color(0xFFA7B6AE)),
    BookClothTone(Color(0xFF282D36), Color(0xFF1C2028), Color(0xFFEEF1F7), Color(0xFFA8B0C0)),
    BookClothTone(Color(0xFF362B27), Color(0xFF271E1B), Color(0xFFF6EDE8), Color(0xFFC0A79C)),
    BookClothTone(Color(0xFF2F2B35), Color(0xFF221F27), Color(0xFFF1ECF6), Color(0xFFB3ACC0)),
    BookClothTone(Color(0xFF343025), Color(0xFF252219), Color(0xFFF3EFE0), Color(0xFFB9B096)),
)

fun bookClothToneOf(bookId: String, isDark: Boolean): BookClothTone {
    val tones = if (isDark) DARK_CLOTH_TONES else LIGHT_CLOTH_TONES
    return tones[abs(bookId.hashCode()) % tones.size]
}
