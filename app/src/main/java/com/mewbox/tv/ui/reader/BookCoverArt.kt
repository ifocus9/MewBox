package com.mewbox.tv.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mewbox.tv.bean.BookEntity
import java.io.File
import kotlin.math.abs

private data class ClassicCoverPalette(
    val topColor: Color,
    val bottomColor: Color,
    val accentColor: Color,
    val titleColor: Color,
    val subtleColor: Color,
)

private val CLASSIC_COVER_PALETTES = listOf(
    // 黛青布面
    ClassicCoverPalette(
        topColor = Color(0xFF2B4154),
        bottomColor = Color(0xFF1A2937),
        accentColor = Color(0xFFA7C7E7),
        titleColor = Color(0xFFF3F6F9),
        subtleColor = Color(0xFFBAC8D6),
    ),
    // 松烟墨绿
    ClassicCoverPalette(
        topColor = Color(0xFF2A473E),
        bottomColor = Color(0xFF1A2E28),
        accentColor = Color(0xFFA6D1BD),
        titleColor = Color(0xFFF2F7F4),
        subtleColor = Color(0xFFB5CEC2),
    ),
    // 暖陶棕褐
    ClassicCoverPalette(
        topColor = Color(0xFF6B463B),
        bottomColor = Color(0xFF472C24),
        accentColor = Color(0xFFE7BFA9),
        titleColor = Color(0xFFFAF4F0),
        subtleColor = Color(0xFFD9C0B5),
    ),
    // 砚墨雅灰
    ClassicCoverPalette(
        topColor = Color(0xFF393E4A),
        bottomColor = Color(0xFF22262F),
        accentColor = Color(0xFFC2C9D6),
        titleColor = Color(0xFFF4F5F8),
        subtleColor = Color(0xFFB3B9C5),
    ),
    // 藏蓝书衣
    ClassicCoverPalette(
        topColor = Color(0xFF2B355B),
        bottomColor = Color(0xFF1A203B),
        accentColor = Color(0xFFB2BEF0),
        titleColor = Color(0xFFF3F5FC),
        subtleColor = Color(0xFFB9C1DF),
    ),
    // 素麻古铜
    ClassicCoverPalette(
        topColor = Color(0xFF5A4A3A),
        bottomColor = Color(0xFF3B3025),
        accentColor = Color(0xFFE2CCA8),
        titleColor = Color(0xFFFAF6F0),
        subtleColor = Color(0xFFD3C5B2),
    ),
)

/**
 * 精装实体书质感封面：
 * - EPUB 加载原书封面；TXT / 无封面书籍按 ID 稳定分配 6 套低饱和典籍布面配色
 * - 统一叠加左侧书脊压痕高光与阴影，塑造实体精装质感
 */
@Composable
fun BookCoverArt(
    book: BookEntity,
    modifier: Modifier = Modifier,
    isListening: Boolean = false,
    progressBadge: String? = null,
    compact: Boolean = false,
    cornerRadius: Dp = 11.dp,
) {
    val coverFile = remember(book.coverPath) {
        book.coverPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
    }
    val shape = RoundedCornerShape(cornerRadius)

    Surface(
        modifier = modifier.aspectRatio(2f / 3f),
        shape = shape,
        shadowElevation = if (compact) 2.dp else 5.dp,
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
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
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // 实体精装书左侧书脊压痕光影（沟槽阴影 + 细高光）
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .width(if (compact) 4.dp else 7.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.22f),
                                    Color.Black.copy(alpha = 0.05f),
                                ),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.18f)),
                )
                Box(
                    modifier = Modifier
                        .width(if (compact) 2.dp else 4.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.14f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                )
            }

            // 顶部细腻高光边缘
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .align(Alignment.TopCenter)
                    .background(Color.White.copy(alpha = 0.2f)),
            )

            // 封面底部阅读进度条与轻量化胶囊角标（仅已开始阅读时展示）
            if (!progressBadge.isNullOrBlank() && !compact) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.18f)),
                            ),
                        ),
                )
                Surface(
                    color = Color.Black.copy(alpha = 0.28f),
                    shape = CircleShape,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 5.dp, bottom = 5.dp),
                ) {
                    Text(
                        text = progressBadge,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .align(Alignment.BottomCenter)
                        .background(Color.White.copy(alpha = 0.20f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(book.progress.coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
                    )
                }
            }

            if (isListening) {
                val badgeAlign = if (!progressBadge.isNullOrBlank() && !compact) {
                    Alignment.TopEnd
                } else {
                    Alignment.BottomEnd
                }
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = CircleShape,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(badgeAlign)
                        .padding(if (compact) 4.dp else 7.dp)
                        .size(if (compact) 20.dp else 26.dp),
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

@Composable
private fun ClassicClothCover(
    book: BookEntity,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = remember(book.id) {
        val idx = abs(book.id.hashCode()) % CLASSIC_COVER_PALETTES.size
        CLASSIC_COVER_PALETTES[idx]
    }
    Box(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    listOf(palette.topColor, palette.bottomColor),
                ),
            )
            .padding(
                start = if (compact) 8.dp else 14.dp,
                end = if (compact) 6.dp else 10.dp,
                top = if (compact) 8.dp else 14.dp,
                bottom = if (compact) 7.dp else 12.dp,
            ),
    ) {
        if (!compact) {
            // 典雅内框装饰线
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(
                        width = 0.6.dp,
                        color = palette.accentColor.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(4.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .width(18.dp)
                                .height(2.dp)
                                .clip(CircleShape)
                                .background(palette.accentColor.copy(alpha = 0.85f)),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = book.title,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.titleColor,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 18.sp,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = book.author.ifBlank { book.bookFormat.label },
                            fontSize = 10.sp,
                            color = palette.subtleColor.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (book.author.isNotBlank()) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = book.bookFormat.label,
                                fontSize = 9.sp,
                                color = palette.accentColor.copy(alpha = 0.75f),
                            )
                        }
                    }
                }
            }
        } else {
            // 列表缩略小图或紧凑态
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = book.title,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.titleColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 12.sp,
                )
                Text(
                    text = book.bookFormat.label,
                    fontSize = 8.sp,
                    color = palette.accentColor.copy(alpha = 0.8f),
                )
            }
        }
    }
}
