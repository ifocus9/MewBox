package com.mewbox.tv.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.ChapterIndex
import com.mewbox.tv.ui.theme.ReaderColors

/** 章节目录侧边/底部抽屉 */
@Composable
fun ReaderChapterDrawer(
    bookTitle: String,
    chapters: List<ChapterIndex>,
    currentChapterIndex: Int,
    readerColors: ReaderColors,
    onSelectChapter: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(currentChapterIndex, chapters.size) {
        if (currentChapterIndex in chapters.indices) {
            listState.scrollToItem((currentChapterIndex - 3).coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .clickable(onClick = onDismiss),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .fillMaxHeight()
                .align(Alignment.CenterStart)
                .clickable(enabled = false) { },
            shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
            color = readerColors.chromeBg,
            tonalElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = bookTitle,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = readerColors.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "共 ${chapters.size} 章",
                            fontSize = 12.sp,
                            color = readerColors.secondaryText,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭目录",
                            tint = readerColors.secondaryText,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(readerColors.divider),
                )
                val hasHierarchy = chapters.any { it.level > 0 }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(chapters, key = { it.index }) { ch ->
                        val isCurrent = ch.index == currentChapterIndex
                        val startPad = (18 + ch.level.coerceIn(0, 3) * 16).dp
                        val isTopLevel = hasHierarchy && ch.level == 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectChapter(ch.index) }
                                .padding(start = startPad, end = 18.dp, top = 13.dp, bottom = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = ch.title,
                                fontSize = if (isTopLevel) 15.sp else 14.sp,
                                fontWeight = when {
                                    isCurrent -> FontWeight.SemiBold
                                    isTopLevel -> FontWeight.Medium
                                    else -> FontWeight.Normal
                                },
                                color = when {
                                    isCurrent -> MaterialTheme.colorScheme.primary
                                    ch.level > 0 -> readerColors.onBackground.copy(alpha = 0.88f)
                                    else -> readerColors.onBackground
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isCurrent) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "当前",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = startPad, end = 18.dp)
                                .height(0.5.dp)
                                .background(readerColors.divider.copy(alpha = 0.6f)),
                        )
                    }
                }
            }
        }
    }
}
