package com.mewbox.tv.ui.reader

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.config.ReaderSettingsRepository
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.BookshelfFilter
import com.mewbox.tv.bean.BookshelfLayoutMode
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.domain.book.BookRepository
import com.mewbox.tv.reader.tts.ReaderTtsController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BookshelfUiState(
    /** DAO 原始顺序（最近阅读优先），供空状态判断、计数与听书浮条使用 */
    val books: List<BookEntity> = emptyList(),
    /** 「在读」书脊：固定只按最近阅读排，最多 5 本 */
    val readingBooks: List<BookEntity> = emptyList(),
    /** 筛选后的书单：固定按最近阅读优先 */
    val filteredBooks: List<BookEntity> = emptyList(),
    val chapterTitles: Map<String, String> = emptyMap(),
    val layoutMode: BookshelfLayoutMode = BookshelfLayoutMode.Grid,
    val filterMode: BookshelfFilter = BookshelfFilter.All,
    val importing: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val readerSettingsRepository: ReaderSettingsRepository,
    private val ttsController: ReaderTtsController,
) : ViewModel() {

    private val transient = MutableStateFlow(Pair(false, null as String?))
    private val chapterTitlesFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val filterFlow = MutableStateFlow(BookshelfFilter.All)

    val uiState: StateFlow<BookshelfUiState> = combine(
        bookRepository.observeBooks(),
        chapterTitlesFlow,
        readerSettingsRepository.settingsFlow,
        filterFlow,
        transient,
    ) { books, titles, settings, filter, (importing, message) ->
        // 最近阅读顺序：与 BookDao 的 ORDER BY lastReadAt DESC, addedAt DESC 保持一致
        val recentOrder = books.sortedWith(
            compareByDescending<BookEntity> { it.lastReadAt }
                .thenByDescending { it.addedAt }
        )
        // 「在读」固定只按最近阅读，最多 5 本
        val inProgress = recentOrder.filter { it.progress > 0f && it.progress < 1f }
        val reading = inProgress.take(5)
        val filtered = when (filter) {
            BookshelfFilter.All -> recentOrder
            BookshelfFilter.Reading -> recentOrder.filter { it.progress > 0f && it.progress < 1f }
            BookshelfFilter.Unread -> recentOrder.filter { it.progress <= 0f }
            BookshelfFilter.Finished -> recentOrder.filter { it.progress >= 1f }
        }
        BookshelfUiState(
            books = recentOrder,
            readingBooks = reading,
            filteredBooks = filtered,
            chapterTitles = titles,
            layoutMode = settings.bookshelfLayout,
            filterMode = filter,
            importing = importing,
            message = message,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        BookshelfUiState(),
    )

    val ttsState: StateFlow<TtsUiState> = ttsController.state

    init {
        viewModelScope.launch {
            bookRepository.observeBooks().collect { books ->
                val resolved = LinkedHashMap<String, String>(books.size)
                for (book in books) {
                    val chapters = bookRepository.getChapters(book.id)
                    val title = chapters.getOrNull(book.lastChapterIndex)?.title.orEmpty()
                    if (title.isNotBlank()) {
                        resolved[book.id] = title
                    }
                }
                chapterTitlesFlow.value = resolved
            }
        }
    }

    fun toggleLayoutMode() {
        val next = if (uiState.value.layoutMode == BookshelfLayoutMode.Grid) {
            BookshelfLayoutMode.List
        } else {
            BookshelfLayoutMode.Grid
        }
        viewModelScope.launch {
            readerSettingsRepository.setBookshelfLayout(next)
        }
    }

    fun setFilterMode(filter: BookshelfFilter) {
        filterFlow.value = filter
    }

    fun startOrToggleBookTts(book: BookEntity) {
        val active = ttsController.state.value
        if (active.isActive && active.bookId == book.id) {
            ttsController.togglePlayPause()
            return
        }
        viewModelScope.launch {
            val content = runCatching {
                bookRepository.loadChapter(book, book.lastChapterIndex)
            }.getOrElse { err ->
                transient.update { it.copy(second = "章节加载失败：${err.message}") }
                return@launch
            }
            ttsController.startBook(
                book = book,
                chapterIndex = book.lastChapterIndex,
                chapterTitle = content.title,
                paragraphs = content.paragraphs,
                startSentenceIndex = book.lastTtsSentenceIndex,
                startFromCharOffset = book.lastCharOffset,
            )
        }
    }

    fun pinBookToTop(book: BookEntity) {
        viewModelScope.launch {
            bookRepository.updateProgress(
                bookId = book.id,
                chapterIndex = book.lastChapterIndex,
                charOffset = book.lastCharOffset,
                ttsSentenceIndex = book.lastTtsSentenceIndex,
                totalChapters = book.chapterCount.coerceAtLeast(1),
            )
            transient.update { it.copy(second = "已置顶《${book.title}》") }
        }
    }

    fun importBooks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            transient.value = true to null
            var successCount = 0
            var restoredCount = 0
            var lastError: String? = null
            for (uri in uris) {
                val res = bookRepository.importFromUri(uri)
                val imported = res.getOrNull()
                if (imported != null) {
                    successCount++
                    if (imported.restoredFromCloud) restoredCount++
                } else {
                    lastError = res.exceptionOrNull()?.message
                }
            }
            val msg = when {
                successCount == uris.size && restoredCount > 0 ->
                    "已导入 $successCount 本书籍，已恢复云端阅读进度"
                successCount == uris.size -> "已导入 $successCount 本书籍"
                successCount > 0 && restoredCount > 0 ->
                    "已导入 $successCount 本（含云端进度恢复），部分文件未能解析"
                successCount > 0 -> "已导入 $successCount 本，部分文件未能解析"
                else -> lastError ?: "导入失败：仅支持 TXT 与 EPUB 文件"
            }
            transient.value = false to msg
        }
    }

    fun renameBook(bookId: String, newTitle: String) {
        viewModelScope.launch {
            bookRepository.renameBook(bookId, newTitle)
            transient.update { it.copy(second = "已重命名") }
        }
    }

    fun deleteBook(book: BookEntity) {
        viewModelScope.launch {
            if (ttsController.state.value.bookId == book.id) {
                ttsController.stop()
            }
            bookRepository.deleteBook(book.id)
            transient.update { it.copy(second = "已移除《${book.title}》") }
        }
    }

    fun toggleTtsPlayPause() = ttsController.togglePlayPause()

    fun stopTts() = ttsController.stop()

    fun consumeMessage() {
        transient.update { it.copy(second = null) }
    }
}
