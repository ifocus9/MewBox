package com.mewbox.tv.domain.archive

import androidx.room.withTransaction
import com.mewbox.tv.api.douban.DoubanApi
import com.mewbox.tv.api.douban.DoubanApiException
import com.mewbox.tv.api.douban.DoubanApiException.Kind
import com.mewbox.tv.api.douban.DoubanInterest
import com.mewbox.tv.api.douban.DoubanInterestStatus
import com.mewbox.tv.api.douban.DoubanInterestsResponse
import com.mewbox.tv.api.douban.DoubanSubject
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.db.AppDatabase
import com.mewbox.tv.db.SyncTombstoneDao
import com.mewbox.tv.db.WatchRecordDao
import com.mewbox.tv.domain.sync.SyncCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/** 豆瓣观影同步阶段 */
enum class DoubanWatchSyncPhase(val label: String) {
    DONE("看过"),
    DOING("在看"),
}

/** 同步过程中的进度快照 */
data class DoubanWatchSyncProgress(
    val phase: DoubanWatchSyncPhase,
    val fetchedInPhase: Int,
    val totalInPhase: Int,
    val totalFetched: Int,
)

/** 同步完成统计结果 */
data class DoubanWatchSyncResult(
    val fetchedDone: Int,
    val fetchedDoing: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val reachedPageLimit: Boolean = false,
) {
    val totalFetched: Int get() = fetchedDone + fetchedDoing
}

/**
 * 豆瓣「看过 / 在看」→ 本地观影档案纯函数合并规则（无副作用，便于单测全覆盖）。
 */
object DoubanWatchSyncRules {
    private val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    data class SyncPlan(
        val toUpsert: List<WatchRecordEntity>,
        val addedCount: Int,
        val updatedCount: Int,
        val skippedCount: Int,
    )

    /**
     * 解析豆瓣 `create_time`（常见为 `yyyy-MM-dd HH:mm:ss`，偶发 `yyyy-MM-dd`）为毫秒时间戳。
     * 解析失败返回 0L，由调用方回落至当前时刻。
     */
    fun parseDoubanCreateTimeMs(raw: String, zoneId: ZoneId = SHANGHAI_ZONE): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0L
        runCatching {
            LocalDateTime.parse(text, DATE_TIME_FORMATTER).atZone(zoneId).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
        runCatching {
            LocalDate.parse(text.take(10), DATE_FORMATTER).atStartOfDay(zoneId).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
        return 0L
    }

    fun resolveMediaType(subject: DoubanSubject): String = when {
        subject.type.equals("tv", ignoreCase = true) ||
            subject.subtype.equals("tv", ignoreCase = true) -> WatchRecordEntity.MEDIA_TYPE_TV

        subject.type.equals("movie", ignoreCase = true) ||
            subject.subtype.equals("movie", ignoreCase = true) -> WatchRecordEntity.MEDIA_TYPE_MOVIE

        else -> WatchRecordEntity.MEDIA_TYPE_UNKNOWN
    }

    fun resolvePosterUrl(subject: DoubanSubject): String =
        subject.pic?.large?.trim()?.takeIf { it.isNotEmpty() }
            ?: subject.pic?.normal?.trim().orEmpty()

    /**
     * 计算本次同步需要写入（新增或增量更新）的观影记录：
     * - 先处理「看过」再处理「在看」，同一部片子若同时出现，以「看过」优先；
     * - 与本地记录按清洗后片名（含已匹配的 `tmdb:` 记录）比对去重，保留本地播放统计；
     * - 本地已是「已完成」的记录不会被豆瓣「在看」降级；
     * - 不检查软删除墓碑，允许曾删除的条目重新导入。
     */
    fun planSync(
        existingRecords: List<WatchRecordEntity>,
        doneInterests: List<DoubanInterest>,
        doingInterests: List<DoubanInterest>,
        nowMs: Long,
        timezoneId: String,
        zoneId: ZoneId = SHANGHAI_ZONE,
    ): SyncPlan {
        val byId = LinkedHashMap<String, WatchRecordEntity>(existingRecords.size)
        val byTitleKey = LinkedHashMap<String, MutableList<WatchRecordEntity>>()

        fun indexRecord(record: WatchRecordEntity) {
            byId[record.id] = record
            val cleaned = TmdbClient.cleanTitle(record.title).ifBlank { record.title.trim() }
            if (cleaned.isNotEmpty()) {
                val key = SyncKeys.watchTitleKey(cleaned)
                val list = byTitleKey.getOrPut(key) { mutableListOf() }
                val idx = list.indexOfFirst { it.id == record.id }
                if (idx >= 0) list[idx] = record else list.add(record)
            }
        }
        existingRecords.forEach(::indexRecord)

        val processedTitleKeys = HashSet<String>()
        val upsertsById = LinkedHashMap<String, WatchRecordEntity>()
        var addedCount = 0
        var updatedCount = 0
        var skippedCount = 0

        fun applyInterest(interest: DoubanInterest, isDone: Boolean) {
            val rawTitle = interest.subject.title.trim()
            if (rawTitle.isEmpty()) return

            val cleanedTitle = TmdbClient.cleanTitle(rawTitle).ifBlank { rawTitle }
            val titleKey = SyncKeys.watchTitleKey(cleanedTitle)
            if (!processedTitleKeys.add(titleKey)) {
                skippedCount++
                return
            }

            val doubanYear = interest.subject.year.trim()
            val doubanMediaType = resolveMediaType(interest.subject)
            val doubanPoster = resolvePosterUrl(interest.subject)
            val markedMs = parseDoubanCreateTimeMs(interest.createTime, zoneId).takeIf { it > 0L } ?: nowMs

            val existing = findMatchingExisting(
                titleKey = titleKey,
                doubanYear = doubanYear,
                byId = byId,
                byTitleKey = byTitleKey,
            )

            if (existing == null) {
                val created = WatchRecordEntity(
                    id = titleKey,
                    title = rawTitle,
                    year = doubanYear,
                    mediaType = doubanMediaType,
                    posterUrl = doubanPoster,
                    tmdbId = null,
                    status = if (isDone) WatchRecordEntity.STATUS_WATCHED else WatchRecordEntity.STATUS_WATCHING,
                    lastEpisodeName = "",
                    lastEpisodeIndex = 0,
                    totalEpisodes = if (doubanMediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE) 1 else 0,
                    progress = if (isDone) 1f else 0f,
                    watchCount = 1,
                    totalWatchedSeconds = 0L,
                    timezoneId = timezoneId,
                    firstWatchedAt = markedMs,
                    lastWatchedAt = markedMs,
                    finishedAt = if (isDone) markedMs else 0L,
                    updatedAt = nowMs,
                )
                indexRecord(created)
                upsertsById[created.id] = created
                addedCount++
                return
            }

            val upgradedToWatched = isDone && existing.status != WatchRecordEntity.STATUS_WATCHED
            val nextStatus = if (isDone) WatchRecordEntity.STATUS_WATCHED else existing.status
            val nextYear = existing.year.ifBlank { doubanYear }
            val nextMediaType = if (existing.mediaType == WatchRecordEntity.MEDIA_TYPE_UNKNOWN) {
                doubanMediaType
            } else {
                existing.mediaType
            }
            val nextPoster = existing.posterUrl.ifBlank { doubanPoster }
            val nextTotalEpisodes = if (existing.totalEpisodes == 0 && nextMediaType == WatchRecordEntity.MEDIA_TYPE_MOVIE) {
                1
            } else {
                existing.totalEpisodes
            }
            val nextProgress = if (upgradedToWatched && existing.progress <= 0f) 1f else existing.progress
            val nextFirstWatchedAt = listOf(existing.firstWatchedAt, markedMs)
                .filter { it > 0L }
                .minOrNull()
                ?: nowMs
            val nextLastWatchedAt = when {
                existing.lastWatchedAt <= 0L -> markedMs
                upgradedToWatched -> maxOf(existing.lastWatchedAt, markedMs)
                else -> existing.lastWatchedAt
            }
            val nextFinishedAt = when {
                existing.finishedAt > 0L -> existing.finishedAt
                nextStatus == WatchRecordEntity.STATUS_WATCHED -> markedMs
                else -> 0L
            }

            val candidate = existing.copy(
                year = nextYear,
                mediaType = nextMediaType,
                posterUrl = nextPoster,
                status = nextStatus,
                totalEpisodes = nextTotalEpisodes,
                progress = nextProgress,
                firstWatchedAt = nextFirstWatchedAt,
                lastWatchedAt = nextLastWatchedAt,
                finishedAt = nextFinishedAt,
            )

            if (candidate == existing) {
                skippedCount++
            } else {
                val updated = candidate.copy(updatedAt = nowMs)
                indexRecord(updated)
                upsertsById[updated.id] = updated
                updatedCount++
            }
        }

        for (interest in doneInterests) {
            applyInterest(interest, isDone = true)
        }
        for (interest in doingInterests) {
            applyInterest(interest, isDone = false)
        }

        return SyncPlan(
            toUpsert = upsertsById.values.toList(),
            addedCount = addedCount,
            updatedCount = updatedCount,
            skippedCount = skippedCount,
        )
    }

    private fun findMatchingExisting(
        titleKey: String,
        doubanYear: String,
        byId: Map<String, WatchRecordEntity>,
        byTitleKey: Map<String, List<WatchRecordEntity>>,
    ): WatchRecordEntity? {
        // 优先匹配已升级为 tmdb: 的同名记录（年份兼容），避免已看电影/剧集因主键形式不同而重复入库
        val candidates = byTitleKey[titleKey].orEmpty()
        val compatibleTmdb = candidates.firstOrNull { record ->
            record.tmdbId != null && isYearCompatible(record.year, doubanYear)
        }
        if (compatibleTmdb != null) return compatibleTmdb

        byId[titleKey]?.let { return it }

        return candidates.firstOrNull { record -> isYearCompatible(record.year, doubanYear) }
    }

    private fun isYearCompatible(existingYear: String, doubanYear: String): Boolean {
        val a = existingYear.trim()
        val b = doubanYear.trim()
        return a.isEmpty() || b.isEmpty() || a == b
    }
}

/**
 * 豆瓣「看过 + 在看」同步执行器：
 * - 复用 Frodo `/interests` 分页接口，内置请求节流（800ms）与限流指数退避重试；
 * - 全量拉取完成后单事务落库至 `watch_record`，并清理对应软删除墓碑（允许曾删除记录重新导入）；
 * - 有数据变更时自动标脏并调度 WebDAV 增量同步。
 */
@Singleton
class DoubanWatchSyncer @Inject constructor(
    private val doubanApi: DoubanApi,
    private val database: AppDatabase,
    private val watchRecordDao: WatchRecordDao,
    private val syncTombstoneDao: SyncTombstoneDao,
    private val webDavConfigRepository: WebDavConfigRepository,
    private val syncCoordinator: SyncCoordinator,
) {
    private val mutex = Mutex()
    private var lastRequestAt = 0L

    suspend fun sync(
        uid: String,
        onProgress: (DoubanWatchSyncProgress) -> Unit = {},
    ): DoubanWatchSyncResult = mutex.withLock {
        val cleanUid = uid.trim()
        require(cleanUid.isNotEmpty()) { "豆瓣 uid 不能为空" }

        withContext(Dispatchers.IO) {
            var totalFetched = 0
            var reachedPageLimit = false

            val (doneList, doneLimited) = fetchAllByStatus(
                uid = cleanUid,
                status = DoubanInterestStatus.DONE,
                phase = DoubanWatchSyncPhase.DONE,
                baseFetched = totalFetched,
                onProgress = onProgress,
            )
            totalFetched += doneList.size
            if (doneLimited) reachedPageLimit = true

            val (doingList, doingLimited) = fetchAllByStatus(
                uid = cleanUid,
                status = DoubanInterestStatus.DOING,
                phase = DoubanWatchSyncPhase.DOING,
                baseFetched = totalFetched,
                onProgress = onProgress,
            )
            totalFetched += doingList.size
            if (doingLimited) reachedPageLimit = true

            val existing = watchRecordDao.getAll()
            val nowMs = System.currentTimeMillis()
            val timezoneId = TimeZone.getDefault().id
            val plan = DoubanWatchSyncRules.planSync(
                existingRecords = existing,
                doneInterests = doneList,
                doingInterests = doingList,
                nowMs = nowMs,
                timezoneId = timezoneId,
            )

            if (plan.toUpsert.isNotEmpty()) {
                database.withTransaction {
                    watchRecordDao.upsertAll(plan.toUpsert)
                    for (record in plan.toUpsert) {
                        syncTombstoneDao.delete(SyncTombstoneEntity.TYPE_WATCH, record.id)
                    }
                }
                webDavConfigRepository.markArchiveDirty()
                syncCoordinator.scheduleDebouncedSync(includeBackup = false)
            }

            Timber.i(
                "豆瓣观影同步完成: done=%d doing=%d added=%d updated=%d skipped=%d limited=%s",
                doneList.size, doingList.size, plan.addedCount, plan.updatedCount, plan.skippedCount, reachedPageLimit,
            )
            DoubanWatchSyncResult(
                fetchedDone = doneList.size,
                fetchedDoing = doingList.size,
                addedCount = plan.addedCount,
                updatedCount = plan.updatedCount,
                skippedCount = plan.skippedCount,
                reachedPageLimit = reachedPageLimit,
            )
        }
    }

    private suspend fun fetchAllByStatus(
        uid: String,
        status: DoubanInterestStatus,
        phase: DoubanWatchSyncPhase,
        baseFetched: Int,
        onProgress: (DoubanWatchSyncProgress) -> Unit,
    ): Pair<List<DoubanInterest>, Boolean> {
        val collected = ArrayList<DoubanInterest>()
        val seenIds = HashSet<Long>()
        var nextStart = 0
        var total = 0
        var pages = 0

        while (pages < MAX_PAGES_PER_STATUS) {
            currentCoroutineContext().ensureActive()
            throttle()
            val response = fetchWithBackoff(uid, nextStart, status)
            pages++
            total = response.total
            val batch = response.interests
            var addedThisPage = 0
            for (interest in batch) {
                if (interest.id == 0L || seenIds.add(interest.id)) {
                    collected.add(interest)
                    addedThisPage++
                }
            }
            nextStart = response.start + batch.size

            onProgress(
                DoubanWatchSyncProgress(
                    phase = phase,
                    fetchedInPhase = collected.size,
                    totalInPhase = total,
                    totalFetched = baseFetched + collected.size,
                ),
            )

            val hasMore = batch.isNotEmpty() && addedThisPage > 0 && nextStart < total
            if (!hasMore) break
        }

        val limited = pages >= MAX_PAGES_PER_STATUS && collected.size < total
        return collected to limited
    }

    private suspend fun fetchWithBackoff(
        uid: String,
        start: Int,
        status: DoubanInterestStatus,
    ): DoubanInterestsResponse {
        var attempt = 0
        while (true) {
            try {
                return doubanApi.interests(uid = uid, start = start, status = status)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DoubanApiException) {
                if (e.kind != Kind.RATE_LIMITED || attempt >= MAX_AUTO_RETRY) throw e
                val backoff = MIN_BACKOFF_MS shl attempt
                Timber.w(e, "豆瓣观影同步限流，%dms 后重试（第 %d 次）", backoff, attempt + 1)
                delay(backoff)
                attempt++
            }
        }
    }

    private suspend fun throttle() {
        val wait = lastRequestAt + MIN_REQUEST_INTERVAL_MS - System.currentTimeMillis()
        if (wait > 0L) delay(wait)
        lastRequestAt = System.currentTimeMillis()
    }

    companion object {
        private const val MIN_REQUEST_INTERVAL_MS = 800L
        private const val MAX_AUTO_RETRY = 2
        private const val MIN_BACKOFF_MS = 1000L
        private const val MAX_PAGES_PER_STATUS = 60
    }
}
