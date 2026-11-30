package com.mewbox.tv.ui.reader

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.mewbox.tv.api.config.ReaderSettingsRepository
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import com.mewbox.tv.bean.ReaderPageMode
import com.mewbox.tv.bean.ReaderPaperTheme
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.domain.book.BookRepository
import com.mewbox.tv.reader.tts.ReaderTtsController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LoadedScrollChapter(
    val content: ChapterContent,
    val paragraphCharOffsets: List<Int>,
)

data class ReaderUiState(
    val book: BookEntity? = null,
    val chapters: List<ChapterIndex> = emptyList(),
    val chapterIndex: Int = 0,
    val chapterContent: ChapterContent? = null,
    val paragraphCharOffsets: List<Int> = emptyList(),
    val scrollChapters: List<LoadedScrollChapter> = emptyList(),
    val currentCharOffset: Int = 0,
    val initialJumpToEnd: Boolean = false,
    val jumpNonce: Int = 0,
    val settings: ReaderSettings = ReaderSettings(),
    val isLoading: Boolean = true,
    val error: String? = null,
)

@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val readerSettingsRepository: ReaderSettingsRepository,
    private val ttsController: ReaderTtsController,
) : ViewModel() {

    private val bookId: String = savedStateHandle.get<String>("bookId").orEmpty()

    private data class InternalState(
        val book: BookEntity? = null,
        val chapters: List<ChapterIndex> = emptyList(),
        val chapterIndex: Int = 0,
        val chapterContent: ChapterContent? = null,
        val paragraphCharOffsets: List<Int> = emptyList(),
        val scrollChapters: List<LoadedScrollChapter> = emptyList(),
        val currentCharOffset: Int = 0,
        val initialJumpToEnd: Boolean = false,
        val jumpNonce: Int = 0,
        val isLoading: Boolean = true,
        val error: String? = null,
    )

    private val internal = MutableStateFlow(InternalState())
    private var saveProgressJob: Job? = null
    private var isLoadingAdjacent = false
    private val sessionOpenedElapsedMs: Long = SystemClock.elapsedRealtime()
    private val exitFlushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val ttsState: StateFlow<TtsUiState> = ttsController.state

    val uiState: StateFlow<ReaderUiState> = combine(
        internal,
        readerSettingsRepository.settingsFlow,
    ) { state, settings ->
        ReaderUiState(
            book = state.book,
            chapters = state.chapters,
            chapterIndex = state.chapterIndex,
            chapterContent = state.chapterContent,
            paragraphCharOffsets = state.paragraphCharOffsets,
            scrollChapters = state.scrollChapters,
            currentCharOffset = state.currentCharOffset,
            initialJumpToEnd = state.initialJumpToEnd,
            jumpNonce = state.jumpNonce,
            settings = settings,
            isLoading = state.isLoading,
            error = state.error,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ReaderUiState(),
    )

    init {
        loadInitial()
    }

    private fun loadInitial() {
        if (bookId.isBlank()) {
            internal.update { it.copy(isLoading = false, error = "书籍参数缺失") }
            return
        }
        viewModelScope.launch {
            val book = bookRepository.getBook(bookId)
            if (book == null) {
                internal.update { it.copy(isLoading = false, error = "书籍不存在或已被删除") }
                return@launch
            }
            val chapters = bookRepository.getChapters(bookId)
            val activeTts = ttsController.state.value
            val startChapter = if (activeTts.isActive && activeTts.bookId == bookId) {
                activeTts.chapterIndex
            } else {
                book.lastChapterIndex
            }.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))

            val startCharOffset = if (activeTts.isActive && activeTts.bookId == bookId) {
                0
            } else {
                book.lastCharOffset
            }

            internal.update {
                it.copy(
                    book = book,
                    chapters = chapters,
                    chapterIndex = startChapter,
                    currentCharOffset = startCharOffset,
                )
            }
            loadChapterInternal(book, chapters, startChapter, startCharOffset, jumpToEnd = false)
        }
    }

    fun goToChapter(index: Int, jumpToEnd: Boolean = false) {
        val snap = internal.value
        val book = snap.book ?: return
        if (snap.chapters.isEmpty()) return
        val target = index.coerceIn(0, snap.chapters.lastIndex)
        viewModelScope.launch {
            loadChapterInternal(book, snap.chapters, target, targetCharOffset = 0, jumpToEnd = jumpToEnd)
        }
    }

    /** 后台听书自动续章时，同步阅读器当前展示的章节 */
    fun syncChapterFromTts(chapterIndex: Int) {
        val snap = internal.value
        val book = snap.book ?: return
        if (chapterIndex == snap.chapterIndex || chapterIndex !in snap.chapters.indices) return
        viewModelScope.launch {
            loadChapterInternal(book, snap.chapters, chapterIndex, targetCharOffset = 0, jumpToEnd = false)
        }
    }

    fun nextChapter() {
        val snap = internal.value
        if (snap.chapterIndex + 1 < snap.chapters.size) {
            goToChapter(snap.chapterIndex + 1, jumpToEnd = false)
        }
    }

    fun prevChapter(jumpToEnd: Boolean = false) {
        val snap = internal.value
        if (snap.chapterIndex > 0) {
            goToChapter(snap.chapterIndex - 1, jumpToEnd = jumpToEnd)
        }
    }

    private suspend fun loadChapterInternal(
        book: BookEntity,
        chapters: List<ChapterIndex>,
        chapterIndex: Int,
        targetCharOffset: Int,
        jumpToEnd: Boolean,
    ) {
        internal.update { it.copy(isLoading = true, error = null) }
        val content = runCatching { bookRepository.loadChapter(book, chapterIndex) }
            .getOrElse { err ->
                internal.update { it.copy(isLoading = false, error = "章节加载失败：${err.message}") }
                return
            }
        val offsets = computeParagraphOffsets(content.paragraphs)
        val safeOffset = if (jumpToEnd) {
            offsets.lastOrNull() ?: 0
        } else {
            targetCharOffset.coerceAtLeast(0)
        }
        internal.update {
            it.copy(
                chapterIndex = chapterIndex,
                chapterContent = content,
                paragraphCharOffsets = offsets,
                scrollChapters = listOf(LoadedScrollChapter(content, offsets)),
                currentCharOffset = safeOffset,
                initialJumpToEnd = jumpToEnd,
                jumpNonce = it.jumpNonce + 1,
                isLoading = false,
            )
        }
        persistProgressNow(book.id, chapterIndex, safeOffset, chapters.size)
    }

    fun appendNextScrollChapter() {
        if (isLoadingAdjacent) return
        val snap = internal.value
        val book = snap.book ?: return
        val lastLoaded = snap.scrollChapters.lastOrNull()?.content?.chapterIndex ?: return
        val nextIdx = lastLoaded + 1
        if (nextIdx !in snap.chapters.indices) return
        isLoadingAdjacent = true
        viewModelScope.launch {
            try {
                val content = runCatching { bookRepository.loadChapter(book, nextIdx) }.getOrNull() ?: return@launch
                val offsets = computeParagraphOffsets(content.paragraphs)
                internal.update { cur ->
                    if (cur.scrollChapters.any { it.content.chapterIndex == nextIdx }) {
                        cur
                    } else {
                        cur.copy(scrollChapters = cur.scrollChapters + LoadedScrollChapter(content, offsets))
                    }
                }
            } finally {
                isLoadingAdjacent = false
            }
        }
    }

    fun prependPrevScrollChapter() {
        if (isLoadingAdjacent) return
        val snap = internal.value
        val book = snap.book ?: return
        val firstLoaded = snap.scrollChapters.firstOrNull()?.content?.chapterIndex ?: return
        val prevIdx = firstLoaded - 1
        if (prevIdx !in snap.chapters.indices) return
        isLoadingAdjacent = true
        viewModelScope.launch {
            try {
                val content = runCatching { bookRepository.loadChapter(book, prevIdx) }.getOrNull() ?: return@launch
                val offsets = computeParagraphOffsets(content.paragraphs)
                internal.update { cur ->
                    if (cur.scrollChapters.any { it.content.chapterIndex == prevIdx }) {
                        cur
                    } else {
                        cur.copy(scrollChapters = listOf(LoadedScrollChapter(content, offsets)) + cur.scrollChapters)
                    }
                }
            } finally {
                isLoadingAdjacent = false
            }
        }
    }

    fun onScrollPositionChanged(chapterIndex: Int, charOffset: Int) {
        val snap = internal.value
        val book = snap.book ?: return
        val safeOffset = charOffset.coerceAtLeast(0)
        if (chapterIndex == snap.chapterIndex && safeOffset == snap.currentCharOffset) return

        val targetLoaded = snap.scrollChapters.firstOrNull { it.content.chapterIndex == chapterIndex }
        internal.update { cur ->
            if (targetLoaded != null && chapterIndex != cur.chapterIndex) {
                cur.copy(
                    chapterIndex = chapterIndex,
                    chapterContent = targetLoaded.content,
                    paragraphCharOffsets = targetLoaded.paragraphCharOffsets,
                    currentCharOffset = safeOffset,
                )
            } else {
                cur.copy(currentCharOffset = safeOffset)
            }
        }

        saveProgressJob?.cancel()
        saveProgressJob = viewModelScope.launch {
            delay(500L)
            persistProgressNow(book.id, chapterIndex, safeOffset, snap.chapters.size)
        }
    }

    fun onReadingPositionChanged(charOffset: Int) {
        val snap = internal.value
        val book = snap.book ?: return
        val safeOffset = charOffset.coerceAtLeast(0)
        if (safeOffset == snap.currentCharOffset) return
        internal.update { it.copy(currentCharOffset = safeOffset) }

        saveProgressJob?.cancel()
        saveProgressJob = viewModelScope.launch {
            delay(500L)
            persistProgressNow(book.id, snap.chapterIndex, safeOffset, snap.chapters.size)
        }
    }

    private suspend fun persistProgressNow(
        bookId: String,
        chapterIndex: Int,
        charOffset: Int,
        totalChapters: Int,
    ) {
        val ttsIdx = if (ttsController.state.value.bookId == bookId) {
            ttsController.state.value.sentenceIndex.coerceAtLeast(0)
        } else {
            0
        }
        bookRepository.updateProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            charOffset = charOffset,
            ttsSentenceIndex = ttsIdx,
            totalChapters = totalChapters,
        )
    }

    fun toggleOrStartTts() {
        val snap = internal.value
        val book = snap.book ?: return
        val content = snap.chapterContent ?: return
        val tts = ttsController.state.value
        if (tts.isActive && tts.bookId == book.id && tts.chapterIndex == snap.chapterIndex) {
            ttsController.togglePlayPause()
        } else {
            ttsController.startBook(
                book = book.copy(chapterCount = snap.chapters.size.coerceAtLeast(1)),
                chapterIndex = snap.chapterIndex,
                chapterTitle = content.title,
                paragraphs = content.paragraphs,
                startSentenceIndex = 0,
                startFromCharOffset = snap.currentCharOffset,
            )
        }
    }

    fun toggleTtsPlayPause() = ttsController.togglePlayPause()

    fun prevTtsSentence() = ttsController.previousSentence()

    fun nextTtsSentence() = ttsController.nextSentence()

    fun stopTts() = ttsController.stop()

    fun setTtsRate(rate: Float) = ttsController.updateRate(rate)

    fun setTtsEngine(engine: TtsEngineType) {
        viewModelScope.launch { readerSettingsRepository.setTtsEngine(engine) }
    }

    fun cycleTtsRate() {
        val currentRate = ttsController.state.value.rate
        val nextRate = when {
            currentRate < 1.15f -> 1.2f
            currentRate < 1.45f -> 1.5f
            currentRate < 1.95f -> 2.0f
            else -> 1.0f
        }
        setTtsRate(nextRate)
    }

    fun cycleTtsEngine(): TtsEngineType {
        val entries = TtsEngineType.entries
        val current = ttsController.state.value.engineType
        val next = entries[(entries.indexOf(current) + 1) % entries.size]
        setTtsEngine(next)
        return next
    }

    fun setFontSizeSp(size: Float) {
        viewModelScope.launch { readerSettingsRepository.setFontSizeSp(size) }
    }

    fun setLineHeightMultiplier(multiplier: Float) {
        viewModelScope.launch { readerSettingsRepository.setLineHeightMultiplier(multiplier) }
    }

    fun setPageMode(mode: ReaderPageMode) {
        viewModelScope.launch { readerSettingsRepository.setPageMode(mode) }
    }

    fun setPaperTheme(theme: ReaderPaperTheme) {
        viewModelScope.launch { readerSettingsRepository.setPaperTheme(theme) }
    }

    fun isListeningCurrentBook(): Boolean {
        val tts = ttsController.state.value
        return tts.bookId == bookId &&
            (tts.status == TtsPlaybackStatus.Playing || tts.status == TtsPlaybackStatus.Loading)
    }

    private fun computeParagraphOffsets(paragraphs: List<String>): List<Int> {
        val offsets = ArrayList<Int>(paragraphs.size)
        var acc = 0
        for (p in paragraphs) {
            offsets.add(acc)
            acc += p.length + 1
        }
        return offsets
    }

    override fun onCleared() {
        super.onCleared()
        saveProgressJob?.cancel()
        if (bookId.isNotBlank() && internal.value.book != null) {
            val deltaSeconds = ((SystemClock.elapsedRealtime() - sessionOpenedElapsedMs) / 1000L).coerceAtLeast(0L)
            val snap = internal.value
            exitFlushScope.launch {
                bookRepository.updateProgress(
                    bookId = bookId,
                    chapterIndex = snap.chapterIndex,
                    charOffset = snap.currentCharOffset,
                    ttsSentenceIndex = if (ttsController.state.value.bookId == bookId) {
                        ttsController.state.value.sentenceIndex.coerceAtLeast(0)
                    } else {
                        snap.book?.lastTtsSentenceIndex ?: 0
                    },
                    totalChapters = snap.chapters.size,
                )
                bookRepository.finishReadingSession(bookId, deltaSeconds)
            }
        }
    }
}
