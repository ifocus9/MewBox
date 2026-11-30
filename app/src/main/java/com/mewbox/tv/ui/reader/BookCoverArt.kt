package com.mewbox.tv.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.ui.theme.bookClothToneOf
import java.io.File
import kotlin.math.roundToInt

internal enum class BookshelfShadowLevel {
    ReadingCard,
    ListCard,
    Cover,
    CompactCover,
}

private val BookshelfLightShadowTint = Color(0xFF0F172A)

/** 书架卡片与封面专用柔和扩散投影，替代原生硬边 elevation 阴影 */
@Composable
internal fun Modifier.bookshelfShadow(
    shape: Shape,
    level: BookshelfShadowLevel,
): Modifier {
    val isDark = MewBoxTheme.isDark
    return when (level) {
        BookshelfShadowLevel.ReadingCard -> if (isDark) {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 14.dp,
                    spread = (-2).dp,
                    offset = DpOffset(0.dp, 4.dp),
                    color = Color.Black,
                    alpha = 0.24f,
                ),
            )
        } else {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 16.dp,
                    spread = (-2).dp,
                    offset = DpOffset(0.dp, 5.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.055f,
                ),
            ).dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 3.dp,
                    offset = DpOffset(0.dp, 1.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.03f,
                ),
            )
        }

        BookshelfShadowLevel.ListCard -> if (isDark) {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 10.dp,
                    spread = (-2).dp,
                    offset = DpOffset(0.dp, 3.dp),
                    color = Color.Black,
                    alpha = 0.20f,
                ),
            )
        } else {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 12.dp,
                    spread = (-2).dp,
                    offset = DpOffset(0.dp, 3.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.045f,
                ),
            ).dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 2.dp,
                    offset = DpOffset(0.dp, 1.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.025f,
                ),
            )
        }

        BookshelfShadowLevel.Cover -> if (isDark) {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 8.dp,
                    spread = (-1).dp,
                    offset = DpOffset(0.dp, 3.dp),
                    color = Color.Black,
                    alpha = 0.28f,
                ),
            )
        } else {
            dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 10.dp,
                    spread = (-1).dp,
                    offset = DpOffset(0.dp, 4.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.08f,
                ),
            ).dropShadow(
                shape = shape,
                shadow = Shadow(
                    radius = 2.dp,
                    offset = DpOffset(0.dp, 1.dp),
                    color = BookshelfLightShadowTint,
                    alpha = 0.04f,
                ),
            )
        }

        BookshelfShadowLevel.CompactCover -> dropShadow(
            shape = shape,
            shadow = Shadow(
                radius = 5.dp,
                spread = (-1).dp,
                offset = DpOffset(0.dp, 2.dp),
                color = if (isDark) Color.Black else BookshelfLightShadowTint,
                alpha = if (isDark) 0.22f else 0.07f,
            ),
        )
    }
}

/**
 * 纸感实体书封面：
 * - EPUB 加载原书封面；TXT / 无封面书籍按 ID 稳定分配低饱和布面纸色，书名用衬线体
 * - 小圆角 + 轻阴影 + 细描边，启用 [showProgressBadge] 时在右下角叠加圆形饼图进度角标
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookCoverArt(
    book: BookEntity,
    modifier: Modifier = Modifier,
    isListening: Boolean = false,
    compact: Boolean = false,
    showProgressBadge: Boolean = false,
    cornerRadius: Dp = 5.dp,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val coverFile = remember(book.coverPath) {
        book.coverPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    }
    val shape = RoundedCornerShape(cornerRadius)
    val clickModifier = if (onClick != null || onLongClick != null) {
        Modifier.combinedClickable(
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick,
        )
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .bookshelfShadow(
                shape = shape,
                level = if (compact) BookshelfShadowLevel.CompactCover else BookshelfShadowLevel.Cover,
            ),
        shape = shape,
        color = MewBoxTheme.colors.posterPlaceholderBg,
        shadowElevation = 0.dp,
        border = BorderStroke(0.5.dp, MewBoxTheme.colors.subtleBorder),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(clickModifier),
        ) {
            if (coverFile != null) {
                AsyncImage(
                    model = coverFile,
                    contentDescription = book.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ClassicClothCover(
                    book = book,
                    compact = compact,
                    isDark = MewBoxTheme.isDark,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (showProgressBadge) {
                BookProgressPieBadge(
                    progress = book.progress,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp),
                )
            }

            if (isListening) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = CircleShape,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .align(if (showProgressBadge) Alignment.TopEnd else Alignment.BottomEnd)
                        .padding(if (compact) 4.dp else 7.dp)
                        .size(if (compact) 20.dp else 26.dp)
                        .dropShadow(
                            shape = CircleShape,
                            shadow = Shadow(
                                radius = 4.dp,
                                offset = DpOffset(0.dp, 1.dp),
                                color = Color.Black,
                                alpha = 0.16f,
                            ),
                        ),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Headphones,
                            contentDescription = "正在听书",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(if (compact) 11.dp else 14.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 封面右下角圆形饼图进度角标：浅灰半透明底圆 + 深灰已读扇形 + 居中白色百分比（未读 0% 不显示） */
@Composable
private fun BookProgressPieBadge(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = progress.coerceIn(0f, 1f)
    val pct = (clamped * 100f).roundToInt()
    if (pct <= 0) return

    Box(
        modifier = modifier.size(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(color = Color.Black.copy(alpha = 0.28f))
            drawArc(
                color = Color.Black.copy(alpha = 0.56f),
                startAngle = -90f,
                sweepAngle = 360f * clamped,
                useCenter = true,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.25f),
                style = Stroke(width = 0.5.dp.toPx()),
            )
        }
        Text(
            text = "$pct%",
            fontSize = if (pct >= 100) 7.5.sp else 8.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            color = Color.White,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 无封面时的纸布扉页：左侧书脊压痕 + 衬线书名 + 作者 + 格式角标 */
@Composable
private fun ClassicClothCover(
    book: BookEntity,
    compact: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val tone = remember(book.id, isDark) { bookClothToneOf(book.id, isDark) }
    Box(
        modifier = modifier
            .background(tone.background)
            .padding(
                start = if (compact) 9.dp else 15.dp,
                end = if (compact) 6.dp else 11.dp,
                top = if (compact) 8.dp else 13.dp,
                bottom = if (compact) 7.dp else 12.dp,
            ),
    ) {
        // 布面书脊：左侧压痕渐变，随深浅模式换色
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(if (compact) 4.dp else 8.dp)
                .align(Alignment.CenterStart)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            tone.spine.copy(alpha = 0.85f),
                            tone.spine.copy(alpha = 0.25f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = book.title,
                    fontFamily = FontFamily.Serif,
                    fontSize = if (compact) 10.sp else 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tone.title,
                    maxLines = if (compact) 3 else 4,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = if (compact) 12.sp else 18.sp,
                )
                if (!compact && book.author.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = book.author,
                        fontFamily = FontFamily.Serif,
                        fontSize = 9.5.sp,
                        color = tone.subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = book.bookFormat.label,
                fontFamily = FontFamily.Serif,
                fontSize = if (compact) 8.sp else 9.sp,
                color = tone.subtitle,
                maxLines = 1,
            )
        }
    }
}

/**
 * 「在读」区的书脊 / 展开封面：
 * 窄条状态下取封面中央竖条（无封面则布面色 + 竖排书名），展开后显示完整封面。
 * 宽高由调用方控制，展开动画在 BookshelfScreen 里驱动。
 */
@Composable
internal fun BookSpineFace(
    book: BookEntity,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    val coverFile = remember(book.coverPath) {
        book.coverPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    }
    val isDark = MewBoxTheme.isDark
    val tone = remember(book.id, isDark) { bookClothToneOf(book.id, isDark) }
    val shape = RoundedCornerShape(4.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(tone.background)
            .border(0.5.dp, MewBoxTheme.colors.subtleBorder, shape),
    ) {
        if (coverFile != null) {
            AsyncImage(
                model = coverFile,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(6.dp)
                    .align(Alignment.CenterStart)
                    .background(
                        Brush.horizontalGradient(
                            listOf(tone.spine.copy(alpha = 0.85f), Color.Transparent),
                        ),
                    ),
            )
            if (expanded) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 10.dp, end = 8.dp, top = 10.dp),
                ) {
                    Text(
                        text = book.title,
                        fontFamily = FontFamily.Serif,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tone.title,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp,
                    )
                    if (book.author.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = book.author,
                            fontFamily = FontFamily.Serif,
                            fontSize = 9.sp,
                            color = tone.subtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = book.bookFormat.label,
                    fontFamily = FontFamily.Serif,
                    fontSize = 8.5.sp,
                    color = tone.subtitle,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, bottom = 8.dp),
                )
            } else {
                SpineTitle(book.title, tone.title)
            }
        }
    }
}

/** 书脊上的书名：中文逐字竖排，西文旋转横排 */
@Composable
private fun BoxScope.SpineTitle(title: String, ink: Color) {
    val trimmed = title.trim()
    val isCjk = trimmed.any { it.code in 0x3000..0x9FFF || it.code in 0xF900..0xFAFF }
    if (isCjk) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.5.dp),
        ) {
            trimmed.filter { !it.isWhitespace() }.take(7).forEach { ch ->
                Text(
                    text = ch.toString(),
                    fontFamily = FontFamily.Serif,
                    fontSize = 10.5.sp,
                    color = ink,
                )
            }
        }
    } else {
        Text(
            text = trimmed,
            fontFamily = FontFamily.Serif,
            fontSize = 10.5.sp,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .width(102.dp)
                .rotate(90f),
        )
    }
}
