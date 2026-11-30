package com.mewbox.tv.ui.reader

import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.mewbox.tv.bean.ReaderImageToken
import com.mewbox.tv.bean.ReaderPageMode
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.theme.ReaderColors
import com.mewbox.tv.ui.theme.rememberReaderColors
import com.mewbox.tv.util.AppToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 流式书籍阅读器：
 * - 支持上下滚动 + 左右翻页双模式，切换不丢位置
 * - 支持听书句粒度主题色高亮、自动跟随与手动浏览解耦
 */
@Composable
fun ReaderScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()
    val readerColors = rememberReaderColors(uiState.settings.paperTheme)

    var showChrome by remember { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var showStyleSheet by remember { mutableStateOf(false) }
    var showExitTtsDialog by remember { mutableStateOf(false) }
    var isFollowingTts by remember { mutableStateOf(true) }

    val activeBookId = uiState.book?.id.orEmpty()
    val isTtsForThisBook = ttsState.isActive && ttsState.bookId == activeBookId
    val activeSentence: TtsSentence? = if (
        isTtsForThisBook && ttsState.chapterIndex == uiState.chapterIndex
    ) {
        ttsState.currentSentence
    } else {
        null
    }

    // 听书自动续章时同步阅读器章节
    LaunchedEffect(ttsState.bookId, ttsState.chapterIndex, isFollowingTts) {
        if (isTtsForThisBook && isFollowingTts && ttsState.chapterIndex != uiState.chapterIndex) {
            viewModel.syncChapterFromTts(ttsState.chapterIndex)
        }
    }

    LaunchedEffect(ttsState.errorMessage) {
        if (isTtsForThisBook && !ttsState.errorMessage.isNullOrBlank()) {
            AppToast.show(ttsState.errorMessage ?: "朗读出错", isLong = true)
        }
    }

    val attemptBack: () -> Unit = {
        when {
            showStyleSheet -> showStyleSheet = false
            showChapters -> showChapters = false
            viewModel.isListeningCurrentBook() -> showExitTtsDialog = true
            else -> onBack()
        }
    }
    BackHandler(onBack = attemptBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(readerColors.background),
    ) {
        when {
            uiState.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            uiState.error != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(uiState.error.orEmpty(), color = readerColors.onBackground)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onBack) { Text("返回书架") }
                }
            }
            uiState.chapterContent != null -> {
                val chapter = uiState.chapterContent ?: return@Box
                val footerHeight = 32.dp
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = footerHeight),
                    ) {
                        when (uiState.settings.pageMode) {
                            ReaderPageMode.Scroll -> {
                                ScrollChapterBody(
                                    scrollChapters = uiState.scrollChapters,
                                    currentChapterIndex = uiState.chapterIndex,
                                    totalChapters = uiState.chapters.size,
                                    initialCharOffset = uiState.currentCharOffset,
                                    initialJumpToEnd = uiState.initialJumpToEnd,
                                    jumpNonce = uiState.jumpNonce,
                                    fontSizeSp = uiState.settings.fontSizeSp,
                                    lineHeightMultiplier = uiState.settings.lineHeightMultiplier,
                                    readerColors = readerColors,
                                    activeSentence = activeSentence,
                                    isFollowingTts = isFollowingTts,
                                    onUserManualScroll = {
                                        if (isTtsForThisBook) isFollowingTts = false
                                    },
                                    onToggleChrome = {
                                        showStyleSheet = false
                                        showChrome = !showChrome
                                    },
                                    onScrollPositionChanged = viewModel::onScrollPositionChanged,
                                    onLoadPrevChapter = viewModel::prependPrevScrollChapter,
                                    onLoadNextChapter = viewModel::appendNextScrollChapter,
                                )
                            }
                            ReaderPageMode.Paged -> {
                                PagedChapterBody(
                                    chapterIndex = uiState.chapterIndex,
                                    totalChapters = uiState.chapters.size,
                                    chapterTitle = chapter.title,
                                    paragraphs = chapter.paragraphs,
                                    initialCharOffset = uiState.currentCharOffset,
                                    initialJumpToEnd = uiState.initialJumpToEnd,
                                    jumpNonce = uiState.jumpNonce,
                                    fontSizeSp = uiState.settings.fontSizeSp,
                                    lineHeightMultiplier = uiState.settings.lineHeightMultiplier,
                                    readerColors = readerColors,
                                    activeSentence = activeSentence,
                                    isFollowingTts = isFollowingTts,
                                    onUserManualTurnPage = {
                                        if (isTtsForThisBook) isFollowingTts = false
                                    },
                                    onToggleChrome = {
                                        showStyleSheet = false
                                        showChrome = !showChrome
                                    },
                                    onPositionChanged = viewModel::onReadingPositionChanged,
                                    onPrevChapter = { viewModel.prevChapter(jumpToEnd = true) },
                                    onNextChapter = { viewModel.nextChapter() },
                                )
                            }
                        }
                    }

                    // 沉浸页脚（与正文严格隔离不重叠）
                    ReaderFooter(
                        chapterTitle = chapter.title,
                        chapterIndex = uiState.chapterIndex,
                        totalChapters = uiState.chapters.size,
                        readerColors = readerColors,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(footerHeight)
                            .padding(horizontal = 18.dp),
                    )
                }
            }
        }

        // 「回到朗读位置」悬浮胶囊（仅在听书且用户手动滑离当前朗读位置时显示）
        if (isTtsForThisBook && !isFollowingTts && !showChrome && !showStyleSheet) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 18.dp, bottom = 48.dp)
                    .clickable {
                        isFollowingTts = true
                        if (ttsState.chapterIndex != uiState.chapterIndex) {
                            viewModel.syncChapterFromTts(ttsState.chapterIndex)
                        }
                    },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "回到朗读位置",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }

        // 顶部工具栏
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = readerColors.chromeBg,
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(54.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = attemptBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = readerColors.onBackground,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.book?.title.orEmpty(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = readerColors.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = uiState.chapterContent?.title.orEmpty(),
                            fontSize = 11.5.sp,
                            color = readerColors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            isFollowingTts = true
                            viewModel.toggleOrStartTts()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Headphones,
                            contentDescription = "听书",
                            tint = if (isTtsForThisBook) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                readerColors.onBackground
                            },
                        )
                    }
                    IconButton(onClick = { showChapters = true; showChrome = false }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.List,
                            contentDescription = "目录",
                            tint = readerColors.onBackground,
                        )
                    }
                }
            }
        }

        // 底部工具栏（含听书快捷控制条）
        AnimatedVisibility(
            visible = showChrome && !showStyleSheet,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = readerColors.chromeBg,
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isTtsForThisBook) {
                        TtsInlineControlBar(
                            ttsState = ttsState,
                            readerColors = readerColors,
                            onPrev = viewModel::prevTtsSentence,
                            onToggle = viewModel::toggleTtsPlayPause,
                            onNext = viewModel::nextTtsSentence,
                            onCycleRate = {
                                val nextRate = when {
                                    ttsState.rate < 1.15f -> 1.2f
                                    ttsState.rate < 1.45f -> 1.5f
                                    ttsState.rate < 1.95f -> 2.0f
                                    else -> 1.0f
                                }
                                viewModel.setTtsRate(nextRate)
                            },
                            onCycleEngine = {
                                val entries = TtsEngineType.entries
                                val next = entries[(entries.indexOf(ttsState.engineType) + 1) % entries.size]
                                viewModel.setTtsEngine(next)
                                AppToast.show("已切换：${next.label}")
                            },
                            onStop = viewModel::stopTts,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { viewModel.prevChapter(jumpToEnd = false) },
                            enabled = uiState.chapterIndex > 0,
                        ) { Text("上一章") }

                        TextButton(onClick = { showChapters = true; showChrome = false }) {
                            Text("目录 ${uiState.chapterIndex + 1}/${uiState.chapters.size.coerceAtLeast(1)}")
                        }

                        TextButton(
                            onClick = { showStyleSheet = true; showChrome = false },
                        ) { Text("排版") }

                        TextButton(
                            onClick = onOpenSettings,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("语音")
                        }

                        TextButton(
                            onClick = { viewModel.nextChapter() },
                            enabled = uiState.chapterIndex + 1 < uiState.chapters.size,
                        ) { Text("下一章") }
                    }
                }
            }
        }

        // 排版设置面板
        AnimatedVisibility(
            visible = showStyleSheet,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ReaderStyleSheet(
                settings = uiState.settings,
                readerColors = readerColors,
                onFontSizeChange = viewModel::setFontSizeSp,
                onLineHeightChange = viewModel::setLineHeightMultiplier,
                onPageModeChange = viewModel::setPageMode,
                onPaperThemeChange = viewModel::setPaperTheme,
            )
        }

        // 目录抽屉
        if (showChapters) {
            ReaderChapterDrawer(
                bookTitle = uiState.book?.title.orEmpty(),
                chapters = uiState.chapters,
                currentChapterIndex = uiState.chapterIndex,
                readerColors = readerColors,
                onSelectChapter = { idx ->
                    showChapters = false
                    viewModel.goToChapter(idx, jumpToEnd = false)
                },
                onDismiss = { showChapters = false },
            )
        }
    }

    if (showExitTtsDialog) {
        MewSheetShell(
            onDismiss = { showExitTtsDialog = false },
            variant = MewOverlayVariant.Light,
        ) { focusModifier ->
            val dismiss = LocalMewOverlayDismiss.current ?: { showExitTtsDialog = false }
            Column(
                modifier = focusModifier
                    .fillMaxWidth()
                    .padding(horizontal = OverlayTokens.Padding)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "正在听书",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "退出阅读界面后，是否保持在后台继续朗读？",
                    fontSize = 14.sp,
                    color = OverlayTokens.TextSecondary,
                )
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = {
                        showExitTtsDialog = false
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("后台继续听") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        showExitTtsDialog = false
                        viewModel.stopTts()
                        onBack()
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("停止并退出") }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = dismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("取消") }
            }
        }
    }
}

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
private fun ScrollChapterBody(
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

@Composable
private fun PagedChapterBody(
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
                            ratio < 0.32f -> {
                                onUserManualTurnPage()
                                if (pagerState.currentPage > 0) {
                                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                                } else if (chapterIndex > 0) {
                                    onPrevChapter()
                                } else {
                                    AppToast.show("已是第一页")
                                }
                            }
                            ratio > 0.68f -> {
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

@Composable
private fun ReaderInlineImage(
    imagePath: String,
    modifier: Modifier = Modifier,
) {
    val file = remember(imagePath) { File(imagePath) }
    AsyncImage(
        model = file,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .clip(RoundedCornerShape(8.dp)),
    )
}

private fun buildHighlightedParagraph(
    rawParagraph: String,
    isFirstSlice: Boolean,
    sliceStartInRaw: Int,
    sliceEndInRaw: Int,
    paragraphIndex: Int,
    activeSentence: TtsSentence?,
    readerColors: ReaderColors,
): AnnotatedString {
    val prefix = if (isFirstSlice) ReaderPaginator.PARAGRAPH_INDENT else ""
    val fullDisplay = prefix + rawParagraph
    if (activeSentence == null || activeSentence.paragraphIndex != paragraphIndex) {
        return AnnotatedString(fullDisplay)
    }
    val overlapStart = maxOf(activeSentence.startInParagraph, sliceStartInRaw)
    val overlapEnd = minOf(activeSentence.endInParagraph, sliceEndInRaw)
    if (overlapStart >= overlapEnd) {
        return AnnotatedString(fullDisplay)
    }
    val hlStart = (overlapStart - sliceStartInRaw + prefix.length).coerceIn(0, fullDisplay.length)
    val hlEnd = (overlapEnd - sliceStartInRaw + prefix.length).coerceIn(hlStart, fullDisplay.length)
    return buildAnnotatedString {
        append(fullDisplay)
        addStyle(
            style = SpanStyle(
                background = readerColors.highlightBg,
                color = readerColors.highlightText,
            ),
            start = hlStart,
            end = hlEnd,
        )
    }
}

@Composable
private fun ReaderFooter(
    chapterTitle: String,
    chapterIndex: Int,
    totalChapters: Int,
    readerColors: ReaderColors,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val formatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var timeText by remember { mutableStateOf(formatter.format(Date())) }
    val batteryPercent = remember(context) {
        runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else -1
        }.getOrDefault(-1)
    }

    LaunchedEffect(formatter) {
        while (isActive) {
            timeText = formatter.format(Date())
            delay(15_000L)
        }
    }

    val progressPct = if (totalChapters > 0) {
        ((chapterIndex + 1) * 100f / totalChapters.toFloat()).roundToInt()
    } else {
        0
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = chapterTitle,
            fontSize = 11.sp,
            color = readerColors.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = buildString {
                append("$progressPct%")
                append(" · ")
                append(timeText)
                if (batteryPercent >= 0) {
                    append(" · $batteryPercent%")
                }
            },
            fontSize = 11.sp,
            color = readerColors.secondaryText,
        )
    }
}

@Composable
private fun TtsInlineControlBar(
    ttsState: TtsUiState,
    readerColors: ReaderColors,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onCycleRate: () -> Unit,
    onCycleEngine: () -> Unit,
    onStop: () -> Unit,
) {
    val isPlaying = ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = readerColors.background.copy(alpha = 0.7f),
        border = BorderStroke(0.5.dp, readerColors.divider),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrev, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一句", tint = readerColors.onBackground)
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "下一句", tint = readerColors.onBackground)
            }

            Spacer(Modifier.weight(1f))

            TextButton(onClick = onCycleRate) {
                Text(
                    text = String.format(Locale.US, "%.1fx", ttsState.rate),
                    fontSize = 12.5.sp,
                    color = readerColors.onBackground,
                )
            }
            TextButton(onClick = onCycleEngine) {
                Text(
                    text = when (ttsState.engineType) {
                        TtsEngineType.Edge -> "Edge"
                        TtsEngineType.OpenAi -> "HTTP"
                        TtsEngineType.System -> "系统"
                    },
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Stop, contentDescription = "停止听书", tint = readerColors.secondaryText)
            }
        }
    }
}
