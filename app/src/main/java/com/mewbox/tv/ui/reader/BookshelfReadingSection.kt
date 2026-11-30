package com.mewbox.tv.ui.reader

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.ui.theme.MewBoxTheme
import kotlin.math.roundToInt

private val ReadingStripWidth = 28.dp
private val ReadingCoverWidth = 82.dp
private val ReadingStripHeight = 118.dp
private val ReadingStripGap = 5.dp

/** 顶部「在读」：独立卡片承载书脊与墨线阅读进度，与下方筛选分区明确切分 */
@Composable
internal fun ReadingShelfSection(
    books: List<BookEntity>,
    chapterTitles: Map<String, String>,
    ttsState: TtsUiState,
    onRead: (String) -> Unit,
    onListen: (BookEntity) -> Unit,
    onLongClick: (BookEntity) -> Unit,
) {
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val current = books.firstOrNull { it.id == expandedId } ?: books.firstOrNull() ?: return
    val isListening = ttsState.isActive && ttsState.bookId == current.id && ttsState.isPlayingOrLoading

    val cardShape = RoundedCornerShape(16.dp)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bookshelfShadow(cardShape, BookshelfShadowLevel.ReadingCard),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = if (MewBoxTheme.isDark) BorderStroke(0.5.dp, MewBoxTheme.colors.subtleBorder) else null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(width = 3.dp, height = 12.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "在读",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${books.size} 本",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(ReadingStripGap)) {
                books.forEach { book ->
                    key(book.id) {
                        ReadingStrip(
                            book = book,
                            expanded = book.id == current.id,
                            isListening = ttsState.isActive && ttsState.bookId == book.id,
                            onClick = {
                                if (book.id == current.id) onRead(book.id) else expandedId = book.id
                            },
                            onLongClick = { onLongClick(book) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            ReadingLine(
                book = current,
                chapterTitle = chapterTitles[current.id].orEmpty(),
                isListening = isListening,
                onRead = { onRead(current.id) },
                onListen = { onListen(current) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReadingStrip(
    book: BookEntity,
    expanded: Boolean,
    isListening: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val width by animateDpAsState(
        targetValue = if (expanded) ReadingCoverWidth else ReadingStripWidth,
    )
    Box(
        modifier = Modifier
            .size(width, ReadingStripHeight)
            .clip(RoundedCornerShape(4.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        BookSpineFace(book = book, expanded = expanded, modifier = Modifier.fillMaxSize())
        if (isListening) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 6.dp)
                    .size(20.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = "正在听书",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReadingLine(
    book: BookEntity,
    chapterTitle: String,
    isListening: Boolean,
    onRead: () -> Unit,
    onListen: () -> Unit,
) {
    val progressPct = (book.progress * 100f).roundToInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onRead),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalIconButton(
                onClick = onListen,
                modifier = Modifier.size(30.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (isListening) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (isListening) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
            ) {
                Icon(
                    imageVector = if (isListening) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                    contentDescription = if (isListening) "暂停听书" else "开始听书",
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = book.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$progressPct%",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(7.dp))
        BookInkProgressBar(
            progress = book.progress,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = buildString {
                append(chapterTitle.ifBlank { "第 ${book.lastChapterIndex + 1} 章" })
                append(" · 共 ${book.chapterCount} 章")
                append(" · ${book.bookFormat.label}")
            },
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
