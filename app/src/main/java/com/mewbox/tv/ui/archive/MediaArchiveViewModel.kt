package com.mewbox.tv.ui.archive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.domain.book.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

enum class ArchiveStatusFilter(val label: String) {
    All("全部"),
    Completed("已完成"),
    InProgress("进行中"),
}

data class ArchiveStats(
    val completedTotal: Int = 0,
    val completedThisYear: Int = 0,
    val inProgressCount: Int = 0,
)

data class MediaArchiveUiState(
    val watchRecords: List<WatchRecordEntity> = emptyList(),
    val readingRecords: List<ReadingRecordEntity> = emptyList(),
    val localBookByHash: Map<String, BookEntity> = emptyMap(),
    val watchFilter: ArchiveStatusFilter = ArchiveStatusFilter.All,
    val readingFilter: ArchiveStatusFilter = ArchiveStatusFilter.All,
    val watchStats: ArchiveStats = ArchiveStats(),
    val readingStats: ArchiveStats = ArchiveStats(),
    val message: String? = null,
) {
    val filteredWatchRecords: List<WatchRecordEntity>
        get() = when (watchFilter) {
            ArchiveStatusFilter.All -> watchRecords
            ArchiveStatusFilter.Completed -> watchRecords.filter { it.status == WatchRecordEntity.STATUS_WATCHED }
            ArchiveStatusFilter.InProgress -> watchRecords.filter { it.status == WatchRecordEntity.STATUS_WATCHING }
        }

    val filteredReadingRecords: List<ReadingRecordEntity>
        get() = when (readingFilter) {
            ArchiveStatusFilter.All -> readingRecords
            ArchiveStatusFilter.Completed -> readingRecords.filter { it.status == ReadingRecordEntity.STATUS_FINISHED }
            ArchiveStatusFilter.InProgress -> readingRecords.filter { it.status == ReadingRecordEntity.STATUS_READING }
        }
}

@HiltViewModel
class MediaArchiveViewModel @Inject constructor(
    private val archiveRepository: ArchiveRepository,
    bookRepository: BookRepository,
) : ViewModel() {

    private val watchFilterFlow = MutableStateFlow(ArchiveStatusFilter.All)
    private val readingFilterFlow = MutableStateFlow(ArchiveStatusFilter.All)
    private val messageFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<MediaArchiveUiState> = combine(
        archiveRepository.observeWatchRecords(),
        archiveRepository.observeReadingRecords(),
        bookRepository.observeBooks(),
        combine(watchFilterFlow, readingFilterFlow, messageFlow) { wf, rf, msg -> Triple(wf, rf, msg) },
    ) { watches, readings, books, (wf, rf, msg) ->
        val bookByHash = LinkedHashMap<String, BookEntity>(books.size)
        for (book in books) {
            if (book.contentHash.isNotBlank() && !bookByHash.containsKey(book.contentHash)) {
                bookByHash[book.contentHash] = book
            }
        }
        MediaArchiveUiState(
            watchRecords = watches,
            readingRecords = readings,
            localBookByHash = bookByHash,
            watchFilter = wf,
            readingFilter = rf,
            watchStats = computeWatchStats(watches),
            readingStats = computeReadingStats(readings),
            message = msg,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        MediaArchiveUiState(),
    )

    fun setWatchFilter(filter: ArchiveStatusFilter) {
        watchFilterFlow.value = filter
    }

    fun setReadingFilter(filter: ArchiveStatusFilter) {
        readingFilterFlow.value = filter
    }

    fun deleteWatchRecord(id: String) {
        viewModelScope.launch {
            archiveRepository.deleteWatchRecord(id)
            messageFlow.value = "已删除观影记录"
        }
    }

    fun deleteReadingRecord(id: String) {
        viewModelScope.launch {
            archiveRepository.deleteReadingRecord(id)
            messageFlow.value = "已删除阅读记录"
        }
    }

    fun consumeMessage() {
        messageFlow.value = null
    }

    private fun computeWatchStats(records: List<WatchRecordEntity>): ArchiveStats {
        val currentYear = Instant.now().atZone(ZoneId.systemDefault()).year
        var completed = 0
        var thisYear = 0
        var inProgress = 0
        for (item in records) {
            if (item.status == WatchRecordEntity.STATUS_WATCHED) {
                completed++
                val ts = item.finishedAt.takeIf { it > 0L } ?: item.lastWatchedAt
                if (ts > 0L && yearOf(ts, item.timezoneId) == currentYear) {
                    thisYear++
                }
            } else {
                inProgress++
            }
        }
        return ArchiveStats(
            completedTotal = completed,
            completedThisYear = thisYear,
            inProgressCount = inProgress,
        )
    }

    private fun computeReadingStats(records: List<ReadingRecordEntity>): ArchiveStats {
        val currentYear = Instant.now().atZone(ZoneId.systemDefault()).year
        var completed = 0
        var thisYear = 0
        var inProgress = 0
        for (item in records) {
            if (item.status == ReadingRecordEntity.STATUS_FINISHED) {
                completed++
                val ts = item.finishedAt.takeIf { it > 0L } ?: item.lastReadAt
                if (ts > 0L && yearOf(ts, item.timezoneId) == currentYear) {
                    thisYear++
                }
            } else {
                inProgress++
            }
        }
        return ArchiveStats(
            completedTotal = completed,
            completedThisYear = thisYear,
            inProgressCount = inProgress,
        )
    }

    private fun yearOf(epochMs: Long, timezoneId: String): Int {
        val zone = runCatching {
            if (timezoneId.isNotBlank()) ZoneId.of(timezoneId) else ZoneId.systemDefault()
        }.getOrDefault(ZoneId.systemDefault())
        return Instant.ofEpochMilli(epochMs).atZone(zone).year
    }
}
