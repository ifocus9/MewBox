package com.mewbox.tv.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.ReaderPageMode
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.ui.theme.rememberReaderColors
import com.mewbox.tv.util.AppToast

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
            ReaderReturnToTtsFab(
                onClick = {
                    isFollowingTts = true
                    if (ttsState.chapterIndex != uiState.chapterIndex) {
                        viewModel.syncChapterFromTts(ttsState.chapterIndex)
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }

        // 顶部工具栏
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            ReaderTopChromeBar(
                bookTitle = uiState.book?.title.orEmpty(),
                chapterTitle = uiState.chapterContent?.title.orEmpty(),
                isTtsForThisBook = isTtsForThisBook,
                readerColors = readerColors,
                onBack = attemptBack,
                onToggleTts = {
                    isFollowingTts = true
                    viewModel.toggleOrStartTts()
                },
                onOpenChapters = { showChapters = true; showChrome = false },
            )
        }

        // 底部工具栏（含听书快捷控制条）
        AnimatedVisibility(
            visible = showChrome && !showStyleSheet,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ReaderBottomChromeBar(
                chapterIndex = uiState.chapterIndex,
                totalChapters = uiState.chapters.size,
                isTtsForThisBook = isTtsForThisBook,
                ttsState = ttsState,
                readerColors = readerColors,
                onPrevChapter = { viewModel.prevChapter(jumpToEnd = false) },
                onOpenChapters = { showChapters = true; showChrome = false },
                onOpenStyleSheet = { showStyleSheet = true; showChrome = false },
                onOpenSettings = onOpenSettings,
                onNextChapter = { viewModel.nextChapter() },
                onPrevTtsSentence = viewModel::prevTtsSentence,
                onToggleTtsPlayPause = viewModel::toggleTtsPlayPause,
                onNextTtsSentence = viewModel::nextTtsSentence,
                onCycleTtsRate = viewModel::cycleTtsRate,
                onCycleTtsEngine = {
                    val next = viewModel.cycleTtsEngine()
                    AppToast.show("已切换：${next.label}")
                },
                onStopTts = viewModel::stopTts,
            )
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
        ReaderExitTtsSheet(
            onKeepPlayingAndExit = {
                showExitTtsDialog = false
                onBack()
            },
            onStopAndExit = {
                showExitTtsDialog = false
                viewModel.stopTts()
                onBack()
            },
            onDismiss = { showExitTtsDialog = false },
        )
    }
}
