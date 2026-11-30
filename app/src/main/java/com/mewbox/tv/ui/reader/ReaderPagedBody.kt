package com.mewbox.tv.ui.reader

import android.graphics.BitmapFactory
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.ui.theme.ReaderColors
import com.mewbox.tv.util.AppToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAP_PREV_ZONE_RATIO = 0.32f
private const val TAP_NEXT_ZONE_RATIO = 0.68f

@Composable
internal fun PagedChapterBody(
    chapterIndex: Int,
    totalChapters: Int,
    chapterTitle: String,
    paragraphs: List<String>,
    initialCharOffset: Int,
    initialJumpToEnd: Boolean,
    jumpNonce: Int,
    fontSizeSp: Float,
    lineHeightMultiplier: Float,
    readerColors: ReaderColors,
    activeSentence: TtsSentence?,
    isFollowingTts: Boolean,
    onUserManualTurnPage: () -> Unit,
    onToggleChrome: () -> Unit,
    onPositionChanged: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val horizontalPadPx = with(density) { 20.dp.roundToPx() }
        val verticalPadPx = with(density) { 16.dp.roundToPx() }
        val viewportWidthPx = (constraints.maxWidth - horizontalPadPx * 2).coerceAtLeast(100)
        val viewportHeightPx = (constraints.maxHeight - verticalPadPx * 2).coerceAtLeast(100)

        val bodyStyle = TextStyle(
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
        )
        val titleStyle = TextStyle(
            fontSize = (fontSizeSp + 4f).sp,
            lineHeight = ((fontSizeSp + 4f) * 1.4f).sp,
            fontWeight = FontWeight.Bold,
        )
        val paragraphSpacingPx = with(density) { (fontSizeSp * 0.65f).dp.toPx() }
        val titleSpacingPx = with(density) { 18.dp.toPx() }

        var pages by remember { mutableStateOf<List<ReaderPage>>(emptyList()) }

        LaunchedEffect(
            chapterIndex,
            paragraphs,
            viewportWidthPx,
            viewportHeightPx,
            fontSizeSp,
            lineHeightMultiplier,
        ) {
            val computed = withContext(Dispatchers.Default) {
                val aspectCache = HashMap<String, Float?>()
                ReaderPaginator.paginate(
                    title = chapterTitle,
                    paragraphs = paragraphs,
                    textMeasurer = textMeasurer,
                    viewportWidthPx = viewportWidthPx,
                    viewportHeightPx = viewportHeightPx,
                    bodyStyle = bodyStyle,
                    titleStyle = titleStyle,
                    paragraphSpacingPx = paragraphSpacingPx,
                    titleBottomSpacingPx = titleSpacingPx,
                    imageAspectProvider = { path ->
                        aspectCache.getOrPut(path) { readImageAspectRatio(path) }
                    },
                )
            }
            pages = computed
        }

        if (pages.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@BoxWithConstraints
        }

        val pagerState = rememberPagerState(pageCount = { pages.size })
        var programmaticPageChange by remember { mutableStateOf(false) }

        // 切章或重分页后定位到对应字符偏移所在页
        LaunchedEffect(pages, jumpNonce) {
            programmaticPageChange = true
            val targetPage = if (initialJumpToEnd) {
                pages.lastIndex
            } else {
                pages.indexOfLast { it.startCharOffset <= initialCharOffset }.coerceIn(0, pages.lastIndex)
            }
            pagerState.scrollToPage(targetPage)
            programmaticPageChange = false
        }

        // 记录当前页起始字符偏移，并检测手动翻页
        LaunchedEffect(pagerState, pages) {
            snapshotFlow { pagerState.isScrollInProgress to pagerState.currentPage }
                .distinctUntilChanged()
                .collect { (scrolling, pageIdx) ->
                    if (scrolling && !programmaticPageChange) {
                        onUserManualTurnPage()
                    }
                    val page = pages.getOrNull(pageIdx) ?: return@collect
                    onPositionChanged(page.startCharOffset)
                }
        }

        // 听书时自动翻到包含当前句的页
        LaunchedEffect(activeSentence?.index, pages, isFollowingTts) {
            val sent = activeSentence ?: return@LaunchedEffect
            if (!isFollowingTts) return@LaunchedEffect
            val targetPageIdx = pages.indexOfFirst { page ->
                page.slices.any { s ->
                    s.paragraphIndex == sent.paragraphIndex &&
                        sent.startInParagraph < s.endChar &&
                        sent.endInParagraph > s.startChar
                }
            }
            if (targetPageIdx >= 0 && targetPageIdx != pagerState.currentPage) {
                programmaticPageChange = true
                runCatching { pagerState.animateScrollToPage(targetPageIdx) }
                programmaticPageChange = false
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pages.size, chapterIndex) {
                    detectTapGestures { offset ->
                        val ratio = offset.x / size.width.toFloat().coerceAtLeast(1f)
                        when {
                            ratio < TAP_PREV_ZONE_RATIO -> {
                                onUserManualTurnPage()
                                if (pagerState.currentPage > 0) {
                                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                                } else if (chapterIndex > 0) {
                                    onPrevChapter()
                                } else {
                                    AppToast.show("已是第一页")
                                }
                            }
                            ratio > TAP_NEXT_ZONE_RATIO -> {
                                onUserManualTurnPage()
                                if (pagerState.currentPage < pages.lastIndex) {
                                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                                } else if (chapterIndex + 1 < totalChapters) {
                                    onNextChapter()
                                } else {
                                    AppToast.show("已是最后一页")
                                }
                            }
                            else -> onToggleChrome()
                        }
                    }
                },
        ) { pageIdx ->
            val page = pages[pageIdx]
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                if (page.showChapterTitle && chapterTitle.isNotBlank()) {
                    Text(
                        text = chapterTitle,
                        style = titleStyle,
                        color = readerColors.onBackground,
                        modifier = Modifier.padding(bottom = 18.dp),
                    )
                }
                page.slices.forEachIndexed { idx, slice ->
                    val bottomPad = if (idx < page.slices.lastIndex) {
                        val isLastSliceOfParagraph =
                            slice.endChar >= (paragraphs.getOrNull(slice.paragraphIndex)?.length ?: 0)
                        if (isLastSliceOfParagraph) (fontSizeSp * 0.65f).dp else 0.dp
                    } else {
                        0.dp
                    }
                    if (slice.imagePath != null) {
                        ReaderInlineImage(
                            imagePath = slice.imagePath,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .padding(bottom = bottomPad),
                        )
                    } else {
                        val annotated = buildHighlightedParagraph(
                            rawParagraph = slice.text,
                            isFirstSlice = slice.isFirstSlice,
                            sliceStartInRaw = slice.startChar,
                            sliceEndInRaw = slice.endChar,
                            paragraphIndex = slice.paragraphIndex,
                            activeSentence = activeSentence,
                            readerColors = readerColors,
                        )
                        Text(
                            text = annotated,
                            style = bodyStyle,
                            color = readerColors.onBackground,
                            modifier = Modifier.padding(bottom = bottomPad),
                        )
                    }
                }
            }
        }
    }
}

private fun readImageAspectRatio(path: String): Float? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    return opts.outWidth.toFloat() / opts.outHeight.toFloat()
}
