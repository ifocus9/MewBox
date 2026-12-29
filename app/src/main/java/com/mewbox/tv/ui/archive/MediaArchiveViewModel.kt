package com.mewbox.tv.ui.archive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.domain.archive.DoubanWatchSyncResult
import com.mewbox.tv.domain.archive.DoubanWatchSyncer
import com.mewbox.tv.domain.book.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

enum class ArchiveStatusFilter(val label: String) {
    All("全部"),
    InProgress("进行中"),
    Completed("已完成"),
}

enum class ArchiveSortMode(val label: String) {
    Time("按时间"),
    Progress("按进度"),
}

data class ArchiveCounts(
    val total: Int = 0,
    val inProgress: Int = 0,
    val completed: Int = 0,
) {
    fun countFor(filter: ArchiveStatusFilter): Int = when (filter) {
        ArchiveStatusFilter.All -> total
        ArchiveStatusFilter.InProgress -> inProgress
        ArchiveStatusFilter.Completed -> completed
    }
}

data class DoubanSyncUiState(
    val isSyncing: Boolean = false,
    val phaseLabel: String = "",
    val fetchedInPhase: Int = 0,
    val totalInPhase: Int = 0,
    val totalFetched: Int = 0,
)

data class MediaArchiveUiState(
    val watchRecords: List<WatchRecordEntity> = emptyList(),
    val readingRecords: List<ReadingRecordEntity> = emptyList(),
    val localBookByHash: Map<String, BookEntity> = emptyMap(),
    val watchFilter: ArchiveStatusFilter = ArchiveStatusFilter.All,
    val readingFilter: ArchiveStatusFilter = ArchiveStatusFilter.All,
    val watchSort: ArchiveSortMode = ArchiveSortMode.Time,
    val readingSort: ArchiveSortMode = ArchiveSortMode.Time,
    val watchCounts: ArchiveCounts = ArchiveCounts(),
    val readingCounts: ArchiveCounts = ArchiveCounts(),
    val doubanUid: String = "",
    val doubanSync: DoubanSyncUiState = DoubanSyncUiState(),
    val message: String? = null,
) {
    val filteredWatchRecords: List<WatchRecordEntity>
        get() {
            val filtered = when (watchFilter) {
                ArchiveStatusFilter.All -> watchRecords
                ArchiveStatusFilter.InProgress -> watchRecords.filter { it.status == WatchRecordEntity.STATUS_WATCHING }
                ArchiveStatusFilter.Completed -> watchRecords.filter { it.status == WatchRecordEntity.STATUS_WATCHED }
            }
            return when (watchSort) {
                ArchiveSortMode.Time -> filtered
                ArchiveSortMode.Progress -> filtered.sortedWith(
                    compareByDescending<WatchRecordEntity> { it.progress }
                        .thenByDescending { it.lastWatchedAt }
                        .thenByDescending { it.updatedAt },
                )
            }
        }

    val filteredReadingRecords: List<ReadingRecordEntity>
        get() {
            val filtered = when (readingFilter) {
                ArchiveStatusFilter.All -> readingRecords
                ArchiveStatusFilter.InProgress -> readingRecords.filter { it.status == ReadingRecordEntity.STATUS_READING }
                ArchiveStatusFilter.Completed -> readingRecords.filter { it.status == ReadingRecordEntity.STATUS_FINISHED }
            }
            return when (readingSort) {
                ArchiveSortMode.Time -> filtered
                ArchiveSortMode.Progress -> filtered.sortedWith(
                    compareByDescending<ReadingRecordEntity> { it.progress }
                        .thenByDescending { it.lastReadAt }
                        .thenByDescending { it.updatedAt },
                )
            }
        }
}

@HiltViewModel
class MediaArchiveViewModel @Inject constructor(
    private val archiveRepository: ArchiveRepository,
    bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
    private val doubanWatchSyncer: DoubanWatchSyncer,
) : ViewModel() {

    private val watchFilterFlow = MutableStateFlow(ArchiveStatusFilter.All)
    private val readingFilterFlow = MutableStateFlow(ArchiveStatusFilter.All)
    private val watchSortFlow = MutableStateFlow(ArchiveSortMode.Time)
    private val readingSortFlow = MutableStateFlow(ArchiveSortMode.Time)
    private val messageFlow = MutableStateFlow<String?>(null)
    private val doubanSyncFlow = MutableStateFlow(DoubanSyncUiState())
    private var doubanSyncJob: Job? = null

    private data class ArchiveControls(
        val watchFilter: ArchiveStatusFilter,
        val readingFilter: ArchiveStatusFilter,
        val watchSort: ArchiveSortMode,
        val readingSort: ArchiveSortMode,
        val message: String?,
    )

    private data class DoubanSnapshot(
        val uid: String,
        val sync: DoubanSyncUiState,
    )

    private val controlsFlow = combine(
        watchFilterFlow,
        readingFilterFlow,
        watchSortFlow,
        readingSortFlow,
        messageFlow,
    ) { wf, rf, ws, rs, msg ->
        ArchiveControls(
            watchFilter = wf,
            readingFilter = rf,
            watchSort = ws,
            readingSort = rs,
            message = msg,
        )
    }

    private val doubanSnapshotFlow = combine(
        settingsRepository.doubanUidFlow,
        doubanSyncFlow,
    ) { uid, sync ->
        DoubanSnapshot(uid = uid, sync = sync)
    }

    val uiState: StateFlow<MediaArchiveUiState> = combine(
        archiveRepository.observeWatchRecords(),
        archiveRepository.observeReadingRecords(),
        bookRepository.observeBooks(),
        controlsFlow,
        doubanSnapshotFlow,
    ) { watches, readings, books, controls, douban ->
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
            watchFilter = controls.watchFilter,
            readingFilter = controls.readingFilter,
            watchSort = controls.watchSort,
            readingSort = controls.readingSort,
            watchCounts = computeCounts(watches) { it.status == WatchRecordEntity.STATUS_WATCHED },
            readingCounts = computeCounts(readings) { it.status == ReadingRecordEntity.STATUS_FINISHED },
            doubanUid = douban.uid,
            doubanSync = douban.sync,
            message = controls.message,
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

    fun toggleWatchSort() {
        watchSortFlow.value = if (watchSortFlow.value == ArchiveSortMode.Time) {
            ArchiveSortMode.Progress
        } else {
            ArchiveSortMode.Time
        }
    }

    fun toggleReadingSort() {
        readingSortFlow.value = if (readingSortFlow.value == ArchiveSortMode.Time) {
            ArchiveSortMode.Progress
        } else {
            ArchiveSortMode.Time
        }
    }

    fun setWatchRecordStatus(id: String, watched: Boolean) {
        viewModelScope.launch {
            if (archiveRepository.setWatchRecordStatus(id, watched)) {
                messageFlow.value = if (watched) "已标记为已看" else "已改为在看"
            }
        }
    }

    fun setReadingRecordStatus(id: String, finished: Boolean) {
        viewModelScope.launch {
            if (archiveRepository.setReadingRecordStatus(id, finished)) {
                messageFlow.value = if (finished) "已标记为已读" else "已改为在读"
            }
        }
    }

    fun markWatchRecordsWatched(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val updated = archiveRepository.setWatchRecordsStatus(ids, watched = true)
            messageFlow.value = if (updated > 0) {
                "已将 $updated 项标记为已看"
            } else {
                "所选记录均已是已看状态"
            }
        }
    }

    fun markReadingRecordsFinished(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val updated = archiveRepository.setReadingRecordsStatus(ids, finished = true)
            messageFlow.value = if (updated > 0) {
                "已将 $updated 项标记为已读"
            } else {
                "所选记录均已是已读状态"
            }
        }
    }

    fun deleteWatchRecord(id: String) {
        viewModelScope.launch {
            archiveRepository.deleteWatchRecord(id)
            messageFlow.value = "已删除观影记录"
        }
    }

    fun deleteWatchRecords(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val deleted = archiveRepository.deleteWatchRecords(ids)
            if (deleted > 0) {
                messageFlow.value = "已删除 $deleted 条观影记录"
            }
        }
    }

    fun deleteReadingRecord(id: String) {
        viewModelScope.launch {
            archiveRepository.deleteReadingRecord(id)
            messageFlow.value = "已删除阅读记录"
        }
    }

    fun deleteReadingRecords(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val deleted = archiveRepository.deleteReadingRecords(ids)
            if (deleted > 0) {
                messageFlow.value = "已删除 $deleted 条阅读记录"
            }
        }
    }

    fun startDoubanSync(explicitUid: String? = null) {
        if (doubanSyncJob?.isActive == true) return
        val uid = (explicitUid ?: uiState.value.doubanUid).trim()
        if (uid.isEmpty()) return

        doubanSyncFlow.value = DoubanSyncUiState(isSyncing = true, phaseLabel = "看过")
        doubanSyncJob = viewModelScope.launch {
            try {
                val result = doubanWatchSyncer.sync(uid) { progress ->
                    doubanSyncFlow.value = DoubanSyncUiState(
                        isSyncing = true,
                        phaseLabel = progress.phase.label,
                        fetchedInPhase = progress.fetchedInPhase,
                        totalInPhase = progress.totalInPhase,
                        totalFetched = progress.totalFetched,
                    )
                }
                messageFlow.value = formatDoubanSyncSummary(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "豆瓣观影同步失败")
                messageFlow.value = e.message?.takeIf { it.isNotBlank() } ?: "豆瓣同步失败，请稍后重试"
            } finally {
                doubanSyncFlow.value = DoubanSyncUiState()
                doubanSyncJob = null
            }
        }
    }

    fun saveDoubanUidAndSync(uid: String) {
        viewModelScope.launch {
            settingsRepository.setDoubanUid(uid)
            if (uid.isNotBlank()) {
                startDoubanSync(uid)
            } else {
                messageFlow.value = "已清除豆瓣 uid"
            }
        }
    }

    fun cancelDoubanSync() {
        val job = doubanSyncJob ?: return
        if (job.isActive) {
            job.cancel()
            doubanSyncFlow.value = DoubanSyncUiState()
            doubanSyncJob = null
            messageFlow.value = "已取消豆瓣同步"
        }
    }

    fun consumeMessage() {
        messageFlow.value = null
    }

    private fun formatDoubanSyncSummary(result: DoubanWatchSyncResult): String {
        if (result.totalFetched == 0) {
            return "豆瓣暂无看过或在看记录"
        }
        val suffix = if (result.reachedPageLimit) "（已达单次上限）" else ""
        return when {
            result.addedCount > 0 && result.updatedCount > 0 ->
                "同步完成：新增 ${result.addedCount} 条，更新 ${result.updatedCount} 条$suffix"
            result.addedCount > 0 ->
                "同步完成：新增 ${result.addedCount} 条$suffix"
            result.updatedCount > 0 ->
                "同步完成：更新 ${result.updatedCount} 条$suffix"
            else ->
                "已是最新，共核对 ${result.totalFetched} 条豆瓣记录$suffix"
        }
    }

    private inline fun <T> computeCounts(
        records: List<T>,
        isCompleted: (T) -> Boolean,
    ): ArchiveCounts {
        var completed = 0
        var inProgress = 0
        for (item in records) {
            if (isCompleted(item)) completed++ else inProgress++
        }
        return ArchiveCounts(
            total = records.size,
            inProgress = inProgress,
            completed = completed,
        )
    }
}
