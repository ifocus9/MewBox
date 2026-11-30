package com.mewbox.tv.domain.archive

import androidx.room.withTransaction
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.db.AppDatabase
import com.mewbox.tv.db.ReadingRecordDao
import com.mewbox.tv.db.SyncTombstoneDao
import com.mewbox.tv.db.WatchRecordDao
import com.mewbox.tv.domain.sync.SyncCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/** 观影会话采集输入 */
data class WatchSessionInput(
    val rawTitle: String,
    val fallbackPosterUrl: String = "",
    val episodeName: String = "",
    val episodeIndex: Int = 0,
    val totalEpisodes: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val accumulatedWatchSeconds: Long = 0L,
    val reachedEndOrEndingSkip: Boolean = false,
    val tmdbDetail: TmdbDetail? = null,
    val tmdbImageBase: String = "",
)

/**
 * 纯函数自动入库与状态流转规则引擎（方便单元测试覆盖）。
 */
object ArchiveRules {
    const val MIN_WATCH_SECONDS = 120L
    const val MIN_WATCH_PROGRESS = 0.15f
    const val WATCHED_PROGRESS_THRESHOLD = 0.85f
    const val REWATCH_INTERVAL_MS = 24L * 60L * 60L * 1000L
    const val READ_FINISHED_PROGRESS_THRESHOLD = 0.98f

    fun calculateProgress(positionMs: Long, durationMs: Long): Float =
        if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    fun shouldRecordWatch(
        accumulatedWatchSeconds: Long,
        progress: Float,
        reachedEndOrEndingSkip: Boolean,
    ): Boolean =
        accumulatedWatchSeconds >= MIN_WATCH_SECONDS ||
            progress >= MIN_WATCH_PROGRESS ||
            reachedEndOrEndingSkip

    fun shouldMarkWatched(
        mediaType: String,
        episodeIndex: Int,
        totalEpisodes: Int,
        progress: Float,
        reachedEndOrEndingSkip: Boolean,
    ): Boolean {
        val reachedThreshold = progress >= WATCHED_PROGRESS_THRESHOLD || reachedEndOrEndingSkip
        if (!reachedThreshold) return false
        return if (mediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE || totalEpisodes <= 1) {
            true
        } else {
            episodeIndex >= totalEpisodes - 1
        }
    }

    fun shouldMarkReadFinished(
        chapterIndex: Int,
        totalChapters: Int,
        progress: Float,
    ): Boolean {
        if (totalChapters <= 0) return false
        return chapterIndex >= totalChapters - 1 && progress >= READ_FINISHED_PROGRESS_THRESHOLD
    }

    fun computeUpdatedWatchRecord(
        existing: WatchRecordEntity?,
        upgradedFromTitle: WatchRecordEntity?,
        input: WatchSessionInput,
        cleanedTitle: String,
        nowMs: Long,
        timezoneId: String,
    ): WatchRecordEntity? {
        val detail = input.tmdbDetail
        val targetId = if (detail != null && detail.id > 0) {
            SyncKeys.watchTmdbKey(detail.mediaType, detail.id)
        } else {
            if (cleanedTitle.isBlank()) return null
            SyncKeys.watchTitleKey(cleanedTitle)
        }

        val resolvedMediaType = when {
            detail?.mediaType == WatchRecordEntity.MEDIA_TYPE_TV -> WatchRecordEntity.MEDIA_TYPE_TV
            detail?.mediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE -> WatchRecordEntity.MEDIA_TYPE_MOVIE
            input.totalEpisodes > 1 -> WatchRecordEntity.MEDIA_TYPE_TV
            existing != null && existing.mediaType != WatchRecordEntity.MEDIA_TYPE_UNKNOWN -> existing.mediaType
            input.totalEpisodes == 1 -> WatchRecordEntity.MEDIA_TYPE_MOVIE
            else -> WatchRecordEntity.MEDIA_TYPE_UNKNOWN
        }

        val resolvedTotalEpisodes = when {
            resolvedMediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE -> 1
            detail != null && detail.numberOfEpisodes > 0 -> detail.numberOfEpisodes
            input.totalEpisodes > 0 -> input.totalEpisodes
            else -> existing?.totalEpisodes ?: upgradedFromTitle?.totalEpisodes ?: 0
        }

        val progress = calculateProgress(input.positionMs, input.durationMs)
        val base = existing ?: upgradedFromTitle
        val prevFinished = base?.status == WatchRecordEntity.STATUS_WATCHED
        val reachedWatchedNow = shouldMarkWatched(
            mediaType = resolvedMediaType,
            episodeIndex = input.episodeIndex,
            totalEpisodes = resolvedTotalEpisodes,
            progress = progress,
            reachedEndOrEndingSkip = input.reachedEndOrEndingSkip,
        )

        val resolvedStatus = if (prevFinished || reachedWatchedNow) {
            WatchRecordEntity.STATUS_WATCHED
        } else {
            WatchRecordEntity.STATUS_WATCHING
        }

        val resolvedTitle = detail?.displayTitle?.takeIf { it.isNotBlank() }
            ?: cleanedTitle.ifBlank { base?.title.orEmpty() }
        if (resolvedTitle.isBlank()) return null

        val resolvedYear = detail?.year?.takeIf { it.isNotBlank() }
            ?: base?.year.orEmpty()

        val tmdbPoster = detail?.posterPath?.let { path ->
            val imgBase = input.tmdbImageBase.ifBlank { TmdbClient.DEFAULT_IMAGE_BASE }
            TmdbClient.imageUrl(imgBase, path, "w780")
        }.orEmpty()
        val resolvedPoster = tmdbPoster.ifBlank {
            input.fallbackPosterUrl.ifBlank { base?.posterUrl.orEmpty() }
        }

        val prevFirstWatched = listOfNotNull(
            existing?.firstWatchedAt?.takeIf { it > 0L },
            upgradedFromTitle?.firstWatchedAt?.takeIf { it > 0L },
        ).minOrNull() ?: nowMs

        val prevLastWatched = maxOf(
            existing?.lastWatchedAt ?: 0L,
            upgradedFromTitle?.lastWatchedAt ?: 0L,
        )
        val baseWatchCount = maxOf(
            existing?.watchCount ?: 0,
            upgradedFromTitle?.watchCount ?: 0,
        )
        val isRewatch = base != null && (
            (prevLastWatched > 0L && nowMs - prevLastWatched >= REWATCH_INTERVAL_MS) ||
                (prevFinished && reachedWatchedNow)
            )
        val nextWatchCount = when {
            baseWatchCount <= 0 -> 1
            isRewatch -> baseWatchCount + 1
            else -> baseWatchCount
        }

        val prevSeconds = (existing?.totalWatchedSeconds ?: 0L) +
            (if (existing == null) upgradedFromTitle?.totalWatchedSeconds ?: 0L else 0L)
        val nextSeconds = prevSeconds + input.accumulatedWatchSeconds.coerceAtLeast(0L)

        val prevFinishedAt = existing?.finishedAt?.takeIf { it > 0L }
            ?: upgradedFromTitle?.finishedAt?.takeIf { it > 0L }
            ?: 0L
        val nextFinishedAt = when {
            prevFinishedAt > 0L -> prevFinishedAt
            resolvedStatus == WatchRecordEntity.STATUS_WATCHED -> nowMs
            else -> 0L
        }

        return WatchRecordEntity(
            id = targetId,
            title = resolvedTitle,
            year = resolvedYear,
            mediaType = resolvedMediaType,
            posterUrl = resolvedPoster,
            tmdbId = detail?.id?.takeIf { it > 0 } ?: base?.tmdbId,
            status = resolvedStatus,
            lastEpisodeName = input.episodeName.ifBlank { base?.lastEpisodeName.orEmpty() },
            lastEpisodeIndex = input.episodeIndex.coerceAtLeast(0),
            totalEpisodes = resolvedTotalEpisodes,
            progress = progress,
            watchCount = nextWatchCount,
            totalWatchedSeconds = nextSeconds,
            timezoneId = base?.timezoneId?.ifBlank { timezoneId } ?: timezoneId,
            firstWatchedAt = prevFirstWatched,
            lastWatchedAt = nowMs,
            finishedAt = nextFinishedAt,
            updatedAt = nowMs,
        )
    }

    /** 手动修正观影记录的完成状态，保留原有进度与统计数据 */
    fun applyManualWatchStatus(
        record: WatchRecordEntity,
        watched: Boolean,
        nowMs: Long,
    ): WatchRecordEntity? {
        val targetStatus = if (watched) {
            WatchRecordEntity.STATUS_WATCHED
        } else {
            WatchRecordEntity.STATUS_WATCHING
        }
        if (record.status == targetStatus) return null
        val nextFinishedAt = if (watched) {
            record.finishedAt.takeIf { it > 0L }
                ?: record.lastWatchedAt.takeIf { it > 0L }
                ?: nowMs
        } else {
            0L
        }
        return record.copy(
            status = targetStatus,
            finishedAt = nextFinishedAt,
            updatedAt = nowMs,
        )
    }

    /** 手动修正阅读记录的完成状态，保留原有进度与统计数据 */
    fun applyManualReadingStatus(
        record: ReadingRecordEntity,
        finished: Boolean,
        nowMs: Long,
    ): ReadingRecordEntity? {
        val targetStatus = if (finished) {
            ReadingRecordEntity.STATUS_FINISHED
        } else {
            ReadingRecordEntity.STATUS_READING
        }
        if (record.status == targetStatus) return null
        val nextFinishedAt = if (finished) {
            record.finishedAt.takeIf { it > 0L }
                ?: record.lastReadAt.takeIf { it > 0L }
                ?: nowMs
        } else {
            0L
        }
        return record.copy(
            status = targetStatus,
            finishedAt = nextFinishedAt,
            updatedAt = nowMs,
        )
    }
}

/**
 * 个人永久观影/阅读档案仓储：
 * 负责自动入库门槛判定、TMDB 主键升级去重、阅读进度镜像与软删除墓碑管理。
 */
@Singleton
class ArchiveRepository @Inject constructor(
    private val database: AppDatabase,
    private val watchRecordDao: WatchRecordDao,
    private val readingRecordDao: ReadingRecordDao,
    private val syncTombstoneDao: SyncTombstoneDao,
    private val webDavConfigRepository: WebDavConfigRepository,
    private val syncCoordinator: SyncCoordinator,
) {
    fun observeWatchRecords(): Flow<List<WatchRecordEntity>> = watchRecordDao.observeAll()

    fun observeReadingRecords(): Flow<List<ReadingRecordEntity>> = readingRecordDao.observeAll()

    fun observeTotalArchiveCount(): Flow<Int> =
        combine(watchRecordDao.observeCount(), readingRecordDao.observeCount()) { w, r -> w + r }

    suspend fun findReadingRecordByHash(contentHash: String): ReadingRecordEntity? =
        withContext(Dispatchers.IO) {
            if (contentHash.isBlank()) null else readingRecordDao.getById(contentHash)
        }

    suspend fun recordWatchSession(input: WatchSessionInput): Boolean = withContext(Dispatchers.IO) {
        val progress = ArchiveRules.calculateProgress(input.positionMs, input.durationMs)
        if (!ArchiveRules.shouldRecordWatch(input.accumulatedWatchSeconds, progress, input.reachedEndOrEndingSkip)) {
            return@withContext false
        }

        val cleaned = TmdbClient.cleanTitle(input.rawTitle).ifBlank { input.rawTitle.trim() }
        val nowMs = System.currentTimeMillis()
        val tzId = TimeZone.getDefault().id
        val detail = input.tmdbDetail
        val tmdbKey = detail?.id?.takeIf { it > 0 }?.let { SyncKeys.watchTmdbKey(detail.mediaType, it) }
        val titleKey = cleaned.takeIf { it.isNotBlank() }?.let { SyncKeys.watchTitleKey(it) }

        val existingTarget = tmdbKey?.let { watchRecordDao.getById(it) }
            ?: titleKey?.let { watchRecordDao.getById(it) }
        val upgradedFromTitle = if (tmdbKey != null && titleKey != null && tmdbKey != titleKey) {
            watchRecordDao.getById(titleKey)
        } else {
            null
        }

        val updated = ArchiveRules.computeUpdatedWatchRecord(
            existing = existingTarget,
            upgradedFromTitle = upgradedFromTitle,
            input = input,
            cleanedTitle = cleaned,
            nowMs = nowMs,
            timezoneId = tzId,
        ) ?: return@withContext false

        database.withTransaction {
            if (upgradedFromTitle != null && updated.id != upgradedFromTitle.id) {
                watchRecordDao.deleteById(upgradedFromTitle.id)
                syncTombstoneDao.upsert(
                    SyncTombstoneEntity(
                        entityType = SyncTombstoneEntity.TYPE_WATCH,
                        syncKey = upgradedFromTitle.id,
                        deletedAt = nowMs,
                    ),
                )
            }
            watchRecordDao.upsert(updated)
            syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_WATCH, updated.id)
        }
        webDavConfigRepository.markArchiveDirty()
        true
    }

    /**
     * 当 TMDB 详情延迟返回或用户手动修正匹配时，若已有同名 `title:` 档案则无缝升级为 `tmdb:` 主键。
     */
    suspend fun upgradeTitleToTmdbIfExists(
        rawTitle: String,
        tmdbDetail: TmdbDetail,
        tmdbImageBase: String,
    ) = withContext(Dispatchers.IO) {
        if (tmdbDetail.id <= 0) return@withContext
        val cleaned = TmdbClient.cleanTitle(rawTitle).ifBlank { rawTitle.trim() }
        if (cleaned.isBlank()) return@withContext
        val oldKey = SyncKeys.watchTitleKey(cleaned)
        val oldRecord = watchRecordDao.getById(oldKey) ?: return@withContext

        val newKey = SyncKeys.watchTmdbKey(tmdbDetail.mediaType, tmdbDetail.id)
        if (newKey == oldKey) return@withContext

        val nowMs = System.currentTimeMillis()
        val existingNew = watchRecordDao.getById(newKey)
        val tmdbPoster = tmdbDetail.posterPath?.let { path ->
            val base = tmdbImageBase.ifBlank { TmdbClient.DEFAULT_IMAGE_BASE }
            TmdbClient.imageUrl(base, path, "w780")
        }.orEmpty()

        val merged = if (existingNew == null) {
            oldRecord.copy(
                id = newKey,
                title = tmdbDetail.displayTitle.ifBlank { oldRecord.title },
                year = tmdbDetail.year.ifBlank { oldRecord.year },
                mediaType = if (tmdbDetail.mediaType == WatchRecordEntity.MEDIA_TYPE_TV) {
                    WatchRecordEntity.MEDIA_TYPE_TV
                } else {
                    WatchRecordEntity.MEDIA_TYPE_MOVIE
                },
                posterUrl = tmdbPoster.ifBlank { oldRecord.posterUrl },
                tmdbId = tmdbDetail.id,
                totalEpisodes = if (tmdbDetail.mediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE) {
                    1
                } else {
                    tmdbDetail.numberOfEpisodes.takeIf { it > 0 } ?: oldRecord.totalEpisodes
                },
                updatedAt = nowMs,
            )
        } else {
            existingNew.copy(
                title = tmdbDetail.displayTitle.ifBlank { existingNew.title },
                year = tmdbDetail.year.ifBlank { existingNew.year },
                posterUrl = tmdbPoster.ifBlank { existingNew.posterUrl.ifBlank { oldRecord.posterUrl } },
                tmdbId = tmdbDetail.id,
                firstWatchedAt = listOf(existingNew.firstWatchedAt, oldRecord.firstWatchedAt)
                    .filter { it > 0L }.minOrNull() ?: nowMs,
                lastWatchedAt = maxOf(existingNew.lastWatchedAt, oldRecord.lastWatchedAt),
                watchCount = existingNew.watchCount + oldRecord.watchCount,
                totalWatchedSeconds = existingNew.totalWatchedSeconds + oldRecord.totalWatchedSeconds,
                status = if (existingNew.status == WatchRecordEntity.STATUS_WATCHED ||
                    oldRecord.status == WatchRecordEntity.STATUS_WATCHED
                ) {
                    WatchRecordEntity.STATUS_WATCHED
                } else {
                    existingNew.status
                },
                finishedAt = maxOf(existingNew.finishedAt, oldRecord.finishedAt),
                updatedAt = nowMs,
            )
        }

        database.withTransaction {
            watchRecordDao.deleteById(oldKey)
            syncTombstoneDao.upsert(
                SyncTombstoneEntity(
                    entityType = SyncTombstoneEntity.TYPE_WATCH,
                    syncKey = oldKey,
                    deletedAt = nowMs,
                ),
            )
            watchRecordDao.upsert(merged)
            syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_WATCH, newKey)
        }
        webDavConfigRepository.markArchiveDirty()
    }

    /** 镜像本地阅读/听书进度至 `reading_record`（纯本地 Room 操作，不触发网络） */
    suspend fun upsertReadingProgress(
        book: BookEntity,
        chapterIndex: Int,
        chapterTitle: String,
        charOffset: Int,
        ttsSentenceIndex: Int,
        progress: Float,
        totalChapters: Int,
        deltaReadSeconds: Long = 0L,
    ) = withContext(Dispatchers.IO) {
        val hash = book.contentHash
        if (hash.isBlank()) return@withContext

        val nowMs = System.currentTimeMillis()
        val tzId = TimeZone.getDefault().id
        val existing = readingRecordDao.getById(hash)
        val prevFinished = existing?.status == ReadingRecordEntity.STATUS_FINISHED
        val reachedFinished = ArchiveRules.shouldMarkReadFinished(chapterIndex, totalChapters, progress)
        val status = if (prevFinished || reachedFinished) {
            ReadingRecordEntity.STATUS_FINISHED
        } else {
            ReadingRecordEntity.STATUS_READING
        }
        val finishedAt = when {
            existing != null && existing.finishedAt > 0L -> existing.finishedAt
            status == ReadingRecordEntity.STATUS_FINISHED -> nowMs
            else -> 0L
        }

        val updated = ReadingRecordEntity(
            id = hash,
            title = book.title,
            author = book.author.ifBlank { existing?.author.orEmpty() },
            format = book.format,
            status = status,
            chapterCount = totalChapters.coerceAtLeast(book.chapterCount),
            lastChapterIndex = chapterIndex.coerceAtLeast(0),
            lastChapterTitle = chapterTitle.ifBlank { existing?.lastChapterTitle.orEmpty() },
            lastCharOffset = charOffset.coerceAtLeast(0),
            lastTtsSentenceIndex = ttsSentenceIndex.coerceAtLeast(0),
            progress = progress.coerceIn(0f, 1f),
            totalReadSeconds = (existing?.totalReadSeconds ?: 0L) + deltaReadSeconds.coerceAtLeast(0L),
            timezoneId = existing?.timezoneId?.ifBlank { tzId } ?: tzId,
            firstReadAt = existing?.firstReadAt?.takeIf { it > 0L } ?: book.addedAt.takeIf { it > 0L } ?: nowMs,
            lastReadAt = nowMs,
            finishedAt = finishedAt,
            updatedAt = nowMs,
        )
        database.withTransaction {
            readingRecordDao.upsert(updated)
            syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_READING, hash)
        }
        webDavConfigRepository.markArchiveDirty()
    }

    suspend fun setWatchRecordStatus(id: String, watched: Boolean): Boolean =
        setWatchRecordsStatus(listOf(id), watched) > 0

    suspend fun setWatchRecordsStatus(ids: Collection<String>, watched: Boolean): Int = withContext(Dispatchers.IO) {
        val uniqueIds = ids.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return@withContext 0
        val nowMs = System.currentTimeMillis()
        val updatedList = uniqueIds.mapNotNull { id ->
            watchRecordDao.getById(id)?.let { current ->
                ArchiveRules.applyManualWatchStatus(current, watched, nowMs)
            }
        }
        if (updatedList.isEmpty()) return@withContext 0
        database.withTransaction {
            watchRecordDao.upsertAll(updatedList)
            updatedList.forEach { item ->
                syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_WATCH, item.id)
            }
        }
        webDavConfigRepository.markArchiveDirty()
        syncCoordinator.scheduleDebouncedSync(includeBackup = false)
        updatedList.size
    }

    suspend fun setReadingRecordStatus(id: String, finished: Boolean): Boolean =
        setReadingRecordsStatus(listOf(id), finished) > 0

    suspend fun setReadingRecordsStatus(ids: Collection<String>, finished: Boolean): Int = withContext(Dispatchers.IO) {
        val uniqueIds = ids.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return@withContext 0
        val nowMs = System.currentTimeMillis()
        val updatedList = uniqueIds.mapNotNull { id ->
            readingRecordDao.getById(id)?.let { current ->
                ArchiveRules.applyManualReadingStatus(current, finished, nowMs)
            }
        }
        if (updatedList.isEmpty()) return@withContext 0
        database.withTransaction {
            readingRecordDao.upsertAll(updatedList)
            updatedList.forEach { item ->
                syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_READING, item.id)
            }
        }
        webDavConfigRepository.markArchiveDirty()
        syncCoordinator.scheduleDebouncedSync(includeBackup = false)
        updatedList.size
    }

    suspend fun deleteWatchRecord(id: String) {
        deleteWatchRecords(listOf(id))
    }

    suspend fun deleteWatchRecords(ids: Collection<String>): Int = withContext(Dispatchers.IO) {
        val uniqueIds = ids.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return@withContext 0
        val nowMs = System.currentTimeMillis()
        database.withTransaction {
            uniqueIds.forEach { id -> watchRecordDao.deleteById(id) }
            syncTombstoneDao.upsertAll(
                uniqueIds.map { id ->
                    SyncTombstoneEntity(
                        entityType = SyncTombstoneEntity.TYPE_WATCH,
                        syncKey = id,
                        deletedAt = nowMs,
                    )
                },
            )
        }
        webDavConfigRepository.markArchiveDirty()
        syncCoordinator.scheduleDebouncedSync(includeBackup = false)
        uniqueIds.size
    }

    suspend fun deleteReadingRecord(id: String) {
        deleteReadingRecords(listOf(id))
    }

    suspend fun deleteReadingRecords(ids: Collection<String>): Int = withContext(Dispatchers.IO) {
        val uniqueIds = ids.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return@withContext 0
        val nowMs = System.currentTimeMillis()
        database.withTransaction {
            uniqueIds.forEach { id -> readingRecordDao.deleteById(id) }
            syncTombstoneDao.upsertAll(
                uniqueIds.map { id ->
                    SyncTombstoneEntity(
                        entityType = SyncTombstoneEntity.TYPE_READING,
                        syncKey = id,
                        deletedAt = nowMs,
                    )
                },
            )
        }
        webDavConfigRepository.markArchiveDirty()
        syncCoordinator.scheduleDebouncedSync(includeBackup = false)
        uniqueIds.size
    }
}
