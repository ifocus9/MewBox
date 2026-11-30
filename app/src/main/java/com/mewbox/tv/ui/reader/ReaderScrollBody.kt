package com.mewbox.tv.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.ReaderImageToken
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.ui.theme.ReaderColors
import kotlinx.coroutines.flow.distinctUntilChanged

private sealed interface ScrollRowItem {
    val key: String
    val chapterIndex: Int

    data class ChapterDivider(
        override val chapterIndex: Int,
    ) : ScrollRowItem {
        override val key: String = "ch_div_$chapterIndex"
    }

    data class ChapterTitle(
        override val chapterIndex: Int,
        val title: String,
    ) : ScrollRowItem {
        override val key: String = "ch_title_$chapterIndex"
    }

    data class Paragraph(
        override val chapterIndex: Int,
        val paragraphIndex: Int,
        val text: String,
    ) : ScrollRowItem {
        override val key: String = "ch_${chapterIndex}_p_$paragraphIndex"
    }

    data class BookEnd(
        override val chapterIndex: Int,
    ) : ScrollRowItem {
        override val key: String = "book_end_$chapterIndex"
    }
}

@Composable
internal fun ScrollChapterBody(
    scrollChapters: List<LoadedScrollChapter>,
    currentChapterIndex: Int,
    totalChapters: Int,
    initialCharOffset: Int,
    initialJumpToEnd: Boolean,
    jumpNonce: Int,
    fontSizeSp: Float,
    lineHeightMultiplier: Float,
    readerColors: ReaderColors,
    activeSentence: TtsSentence?,
    isFollowingTts: Boolean,
    onUserManualScroll: () -> Unit,
    onToggleChrome: () -> Unit,
    onScrollPositionChanged: (chapterIndex: Int, charOffset: Int) -> Unit,
    onLoadPrevChapter: () -> Unit,
    onLoadNextChapter: () -> Unit,
) {
    val listState = rememberLazyListState()
    var programmaticScroll by remember { mutableStateOf(false) }

    val scrollItems = remember(scrollChapters, totalChapters) {
        buildList {
            scrollChapters.forEachIndexed { idx, ch ->
                if (idx > 0) {
                    add(ScrollRowItem.ChapterDivider(ch.content.chapterIndex))
                }
                add(ScrollRowItem.ChapterTitle(ch.content.chapterIndex, ch.content.title))
                ch.content.paragraphs.forEachIndexed { pIdx, text ->
                    add(ScrollRowItem.Paragraph(ch.content.chapterIndex, pIdx, text))
                }
            }
            val lastIdx = scrollChapters.lastOrNull()?.content?.chapterIndex
            if (lastIdx != null && totalChapters > 0 && lastIdx >= totalChapters - 1) {
                add(ScrollRowItem.BookEnd(lastIdx))
            }
        }
    }

    // 记录上一次首个章节索引，用于在顶部无感拼接上一章时补偿滚动偏移
    var prevFirstChapter by remember { mutableStateOf<Int?>(null) }
    var prevItemCount by remember { mutableStateOf(0) }
    var lastHandledJumpNonce by remember { mutableStateOf(-1) }

    // 显式切章 / 首次打开 / 切换模式恢复阅读位置
    LaunchedEffect(jumpNonce, scrollItems) {
        if (scrollItems.isEmpty()) return@LaunchedEffect
        if (lastHandledJumpNonce != jumpNonce) {
            lastHandledJumpNonce = jumpNonce
            prevFirstChapter = scrollChapters.firstOrNull()?.content?.chapterIndex
            prevItemCount = scrollItems.size
            programmaticScroll = true
            val targetCh = scrollChapters.firstOrNull { it.content.chapterIndex == currentChapterIndex }
            val targetItem = if (initialJumpToEnd) {
                scrollItems.indexOfLast { it.chapterIndex == currentChapterIndex }.coerceAtLeast(0)
            } else if (initialCharOffset == 0 || targetCh == null) {
                scrollItems.indexOfFirst {
                    it is ScrollRowItem.ChapterTitle && it.chapterIndex == currentChapterIndex
                }.coerceAtLeast(0)
            } else {
                val pIdx = targetCh.paragraphCharOffsets.indexOfLast { it <= initialCharOffset }.coerceAtLeast(0)
                scrollItems.indexOfFirst {
                    it is ScrollRowItem.Paragraph &&
                        it.chapterIndex == currentChapterIndex &&
                        it.paragraphIndex == pIdx
                }.takeIf { it >= 0 } ?: 0
            }
            listState.scrollToItem(targetItem)
            programmaticScroll = false
            return@LaunchedEffect
        }

        // 在顶部拼接上一章时，保持当前屏幕内容静止不跳动
        val newFirstChapter = scrollChapters.firstOrNull()?.content?.chapterIndex
        val oldFirst = prevFirstChapter
        if (oldFirst != null && newFirstChapter != null && newFirstChapter < oldFirst) {
            val added = (scrollItems.size - prevItemCount).coerceAtLeast(0)
            if (added > 0) {
                programmaticScroll = true
                listState.scrollToItem(
                    index = (listState.firstVisibleItemIndex + added).coerceAtMost(scrollItems.lastIndex),
                    scrollOffset = listState.firstVisibleItemScrollOffset,
                )
                programmaticScroll = false
            }
        }
        prevFirstChapter = newFirstChapter
        prevItemCount = scrollItems.size
    }

    // 监听滚动：同步当前章节/字符偏移，并在接近首尾时自动预加载相邻章节
    LaunchedEffect(listState, scrollItems, scrollChapters) {
        if (scrollItems.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val firstIdx = listState.firstVisibleItemIndex
            val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: firstIdx
            Triple(listState.isScrollInProgress, firstIdx, lastVisibleIdx)
        }
            .distinctUntilChanged()
            .collect { (scrolling, firstIdx, lastVisibleIdx) ->
                if (scrolling && !programmaticScroll) {
                    onUserManualScroll()
                }
                val item = scrollItems.getOrNull(firstIdx)
                if (item != null) {
                    val ch = scrollChapters.firstOrNull { it.content.chapterIndex == item.chapterIndex }
                    val offset = when (item) {
                        is ScrollRowItem.Paragraph ->
                            ch?.paragraphCharOffsets?.getOrNull(item.paragraphIndex) ?: 0
                        else -> 0
                    }
                    onScrollPositionChanged(item.chapterIndex, offset)
                }
                if (lastVisibleIdx >= scrollItems.lastIndex - 3) {
                    onLoadNextChapter()
                }
                if (firstIdx <= 1 && (scrollChapters.firstOrNull()?.content?.chapterIndex ?: 0) > 0) {
                    onLoadPrevChapter()
                }
            }
    }

    // 听书句粒度自动滚动跟随
    LaunchedEffect(activeSentence?.index, isFollowingTts, currentChapterIndex, scrollItems) {
        val sent = activeSentence ?: return@LaunchedEffect
        if (!isFollowingTts) return@LaunchedEffect
        val targetItem = scrollItems.indexOfFirst {
            it is ScrollRowItem.Paragraph &&
                it.chapterIndex == currentChapterIndex &&
                it.paragraphIndex == sent.paragraphIndex
        }
        if (targetItem >= 0) {
            programmaticScroll = true
            runCatching { listState.animateScrollToItem(targetItem) }
            programmaticScroll = false
        }
    }

    val lineHeightSp = (fontSizeSp * lineHeightMultiplier).sp
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggleChrome,
            ),
    ) {
        itemsIndexed(
            items = scrollItems,
            key = { _, item -> item.key },
        ) { _, item ->
            when (item) {
                is ScrollRowItem.ChapterDivider -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp, bottom = 24.dp)
                            .height(0.5.dp)
                            .background(readerColors.divider),
                    )
                }
                is ScrollRowItem.ChapterTitle -> {
                    Text(
                        text = item.title,
                        fontSize = (fontSizeSp + 4f).sp,
                        fontWeight = FontWeight.Bold,
                        color = readerColors.onBackground,
                        lineHeight = ((fontSizeSp + 4f) * 1.4f).sp,
                        modifier = Modifier.padding(bottom = 18.dp),
                    )
                }
                is ScrollRowItem.Paragraph -> {
                    val imagePath = ReaderImageToken.decode(item.text)
                    if (imagePath != null) {
                        ReaderInlineImage(
                            imagePath = imagePath,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = (fontSizeSp * 0.65f).dp),
                        )
                    } else {
                        val sentenceForChapter = if (item.chapterIndex == currentChapterIndex) activeSentence else null
                        val displayText = buildHighlightedParagraph(
                            rawParagraph = item.text,
                            isFirstSlice = true,
                            sliceStartInRaw = 0,
                            sliceEndInRaw = item.text.length,
                            paragraphIndex = item.paragraphIndex,
                            activeSentence = sentenceForChapter,
                            readerColors = readerColors,
                        )
                        Text(
                            text = displayText,
                            fontSize = fontSizeSp.sp,
                            lineHeight = lineHeightSp,
                            color = readerColors.onBackground,
                            modifier = Modifier.padding(bottom = (fontSizeSp * 0.65f).dp),
                        )
                    }
                }
                is ScrollRowItem.BookEnd -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "— 全书完 —",
                            fontSize = 12.5.sp,
                            color = readerColors.secondaryText,
                        )
                    }
                }
            }
        }
    }
}
