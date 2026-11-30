package com.mewbox.tv.domain.archive

import android.content.Context
import android.content.ContextWrapper
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.db.BookDao
import com.mewbox.tv.domain.book.BookRepository
import com.mewbox.tv.player.PlaybackState
import com.mewbox.tv.reader.parser.TxtBookParser
import com.mewbox.tv.ui.archive.ArchiveSortMode
import com.mewbox.tv.ui.archive.buildWatchSubtitle
import com.mewbox.tv.ui.archive.groupArchiveItems
import com.mewbox.tv.ui.detail.DetailPlaybackTracker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArchiveAutoStatusTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun monotonicWatchTimer_excludesPauseBufferingAndSeekJumps() {
        var fakeElapsedMs = 10_000L
        val timer = DetailPlaybackTracker.WatchTimeAccumulator { fakeElapsedMs }

        // 开始播放 50 秒
        timer.onPlayerState(PlaybackState.READY, isPlaying = true)
        fakeElapsedMs += 50_000L

        // 暂停 300 秒：不计入观看时长
        timer.onPlayerState(PlaybackState.READY, isPlaying = false)
        fakeElapsedMs += 300_000L

        // 缓冲 120 秒：不计入观看时长
        timer.onPlayerState(PlaybackState.BUFFERING, isPlaying = false)
        fakeElapsedMs += 120_000L

        // 拖动进度条并继续播放 75 秒（即使片内 position 跳了 40 分钟，单调时钟只计入真实播放的 75 秒）
        timer.onPlayerState(PlaybackState.READY, isPlaying = true)
        fakeElapsedMs += 75_000L
        timer.onPlayerState(PlaybackState.ENDED, isPlaying = false)

        assertEquals(125_000L, timer.accumulatedMs)
        assertTrue(
            ArchiveRules.shouldRecordWatch(
                accumulatedWatchSeconds = timer.accumulatedMs / 1000L,
                progress = 0.05f,
                reachedEndOrEndingSkip = false,
            ),
        )
    }

    @Test
    fun archiveRules_enforcesGateAndAutoWatchedThresholds() {
        // 未满 2 分钟且进度 < 15% 且未播完 -> 拦截脏数据入库
        assertFalse(ArchiveRules.shouldRecordWatch(accumulatedWatchSeconds = 90L, progress = 0.10f, reachedEndOrEndingSkip = false))
        // 进度 >= 15% 放行入库
        assertTrue(ArchiveRules.shouldRecordWatch(accumulatedWatchSeconds = 30L, progress = 0.16f, reachedEndOrEndingSkip = false))

        // 电影 >= 85% 自动标已看
        assertTrue(
            ArchiveRules.shouldMarkWatched(
                mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
                episodeIndex = 0,
                totalEpisodes = 1,
                progress = 0.86f,
                reachedEndOrEndingSkip = false,
            ),
        )

        // 剧集非最后一集 >= 85% 仍为在看；最后一集 >= 85% 或片尾跳过才标已看
        assertFalse(
            ArchiveRules.shouldMarkWatched(
                mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
                episodeIndex = 9,
                totalEpisodes = 24,
                progress = 0.95f,
                reachedEndOrEndingSkip = true,
            ),
        )
        assertTrue(
            ArchiveRules.shouldMarkWatched(
                mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
                episodeIndex = 23,
                totalEpisodes = 24,
                progress = 0.85f,
                reachedEndOrEndingSkip = false,
            ),
        )

        // 阅读最后一章且 >= 98% 自动标已读
        assertFalse(ArchiveRules.shouldMarkReadFinished(chapterIndex = 8, totalChapters = 10, progress = 0.99f))
        assertTrue(ArchiveRules.shouldMarkReadFinished(chapterIndex = 9, totalChapters = 10, progress = 0.98f))
    }

    @Test
    fun computeUpdatedWatchRecord_upgradesTitleToTmdbAndTracksRewatch() {
        val now = 10_000_000_000L
        val oldTitleRecord = WatchRecordEntity(
            id = "title:奥本海默",
            title = "奥本海默",
            mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
            status = WatchRecordEntity.STATUS_WATCHED,
            watchCount = 1,
            totalWatchedSeconds = 9_000L,
            firstWatchedAt = now - ArchiveRules.REWATCH_INTERVAL_MS - 1_000L,
            lastWatchedAt = now - ArchiveRules.REWATCH_INTERVAL_MS - 1_000L,
            finishedAt = now - ArchiveRules.REWATCH_INTERVAL_MS - 1_000L,
            updatedAt = now - ArchiveRules.REWATCH_INTERVAL_MS - 1_000L,
        )
        val tmdbDetail = TmdbDetail(
            id = 872585,
            rawMediaType = "movie",
            title = "奥本海默",
            releaseDate = "2023-07-21",
            posterPath = "/opp.jpg",
        )
        val updated = requireNotNull(
            ArchiveRules.computeUpdatedWatchRecord(
                existing = null,
                upgradedFromTitle = oldTitleRecord,
                input = WatchSessionInput(
                    rawTitle = "奥本海默 4K HDR",
                    episodeName = "正片",
                    episodeIndex = 0,
                    totalEpisodes = 1,
                    positionMs = 9_500_000L,
                    durationMs = 10_000_000L,
                    accumulatedWatchSeconds = 600L,
                    reachedEndOrEndingSkip = false,
                    tmdbDetail = tmdbDetail,
                    tmdbImageBase = "https://image.tmdb.org/t/p",
                ),
                cleanedTitle = "奥本海默",
                nowMs = now,
                timezoneId = "Asia/Shanghai",
            ),
        ) { "expected watch record" }

        assertEquals("tmdb:movie:872585", updated.id)
        assertEquals(872585, updated.tmdbId)
        assertEquals("2023", updated.year)
        assertEquals("https://image.tmdb.org/t/p/w780/opp.jpg", updated.posterUrl)
        assertEquals(oldTitleRecord.firstWatchedAt, updated.firstWatchedAt)
        assertEquals(2, updated.watchCount)
        assertEquals(9_600L, updated.totalWatchedSeconds)
    }

    @Test
    fun bookRepository_importFromStream_restoresCloudProgressBySha256() = runBlocking {
        val rootDir = tmp.newFolder("files")
        val testContext: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = rootDir
            override fun getCacheDir(): File = File(rootDir, "cache").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        val bookBytes = ("第一章 起始\n    内容一。\n" +
            "第二章 发展\n    内容二。\n" +
            "第三章 高潮\n    内容三。\n").toByteArray(Charsets.UTF_8)

        val expectedHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(bookBytes)
            .joinToString("") { "%02x".format(it) }

        val cloudReading = ReadingRecordEntity(
            id = expectedHash,
            title = "测试长篇",
            author = "云端作者",
            format = "txt",
            status = ReadingRecordEntity.STATUS_READING,
            chapterCount = 3,
            lastChapterIndex = 1,
            lastChapterTitle = "第二章 发展",
            lastCharOffset = 42,
            lastTtsSentenceIndex = 3,
            progress = 0.66f,
            lastReadAt = 9_999_999L,
            updatedAt = 9_999_999L,
        )

        val fakeBookDao = InMemoryBookDao()
        val repo = BookRepository(
            context = testContext,
            bookDao = fakeBookDao,
            parsers = setOf(TxtBookParser()),
            findReadingByHash = { hash -> if (hash == expectedHash) cloudReading else null },
            mirrorReadingProgress = { _, _, _, _, _, _, _, _ -> },
            scheduleArchiveSync = {},
        )

        val res = repo.importFromStream("测试长篇.txt") { bookBytes.inputStream() }.getOrThrow()
        assertTrue(res.restoredFromCloud)
        assertEquals(expectedHash, res.book.contentHash)
        assertEquals(1, res.book.lastChapterIndex)
        assertEquals(42, res.book.lastCharOffset)
        assertEquals(3, res.book.lastTtsSentenceIndex)
        assertEquals(0.66f, res.book.progress, 0.001f)
        assertEquals("云端作者", res.book.author)

        // 删除本地书籍不删除云端档案（由 BookDao 独立删除验证）
        repo.deleteBook(res.book.id)
        assertEquals(null, fakeBookDao.getById(res.book.id))
    }

    @Test
    fun applyManualWatchStatus_togglesStatusAndPreservesProgress() {
        val lastWatchTs = 5_000_000L
        val watching = WatchRecordEntity(
            id = "tmdb:movie:100",
            title = "测试电影",
            mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
            status = WatchRecordEntity.STATUS_WATCHING,
            progress = 0.62f,
            watchCount = 1,
            totalWatchedSeconds = 3_600L,
            firstWatchedAt = 4_000_000L,
            lastWatchedAt = lastWatchTs,
            finishedAt = 0L,
            updatedAt = lastWatchTs,
        )

        // 目标状态与当前一致时返回 null，避免无意义写入
        assertNull(ArchiveRules.applyManualWatchStatus(watching, watched = false, nowMs = 6_000_000L))

        // 在看 -> 已看：优先沿用 lastWatchedAt 作为 finishedAt，并保留原进度
        val markedWatched = requireNotNull(
            ArchiveRules.applyManualWatchStatus(watching, watched = true, nowMs = 6_000_000L),
        )
        assertEquals(WatchRecordEntity.STATUS_WATCHED, markedWatched.status)
        assertEquals(lastWatchTs, markedWatched.finishedAt)
        assertEquals(0.62f, markedWatched.progress, 0.0001f)
        assertEquals(lastWatchTs, markedWatched.lastWatchedAt)
        assertEquals(6_000_000L, markedWatched.updatedAt)

        // 无 lastWatchedAt 时回退使用 nowMs
        val noWatchTime = watching.copy(lastWatchedAt = 0L)
        val markedFallback = requireNotNull(
            ArchiveRules.applyManualWatchStatus(noWatchTime, watched = true, nowMs = 6_500_000L),
        )
        assertEquals(6_500_000L, markedFallback.finishedAt)

        // 已看 -> 在看：清空 finishedAt 并保留原进度
        assertNull(ArchiveRules.applyManualWatchStatus(markedWatched, watched = true, nowMs = 7_000_000L))
        val reverted = requireNotNull(
            ArchiveRules.applyManualWatchStatus(markedWatched, watched = false, nowMs = 7_000_000L),
        )
        assertEquals(WatchRecordEntity.STATUS_WATCHING, reverted.status)
        assertEquals(0L, reverted.finishedAt)
        assertEquals(0.62f, reverted.progress, 0.0001f)
        assertEquals(7_000_000L, reverted.updatedAt)
    }

    @Test
    fun applyManualReadingStatus_togglesStatusAndPreservesProgress() {
        val lastReadTs = 8_000_000L
        val reading = ReadingRecordEntity(
            id = "hash_abc",
            title = "测试小说",
            format = "epub",
            status = ReadingRecordEntity.STATUS_READING,
            progress = 0.91f,
            totalReadSeconds = 7_200L,
            firstReadAt = 7_000_000L,
            lastReadAt = lastReadTs,
            finishedAt = 0L,
            updatedAt = lastReadTs,
        )

        // 目标状态与当前一致时返回 null
        assertNull(ArchiveRules.applyManualReadingStatus(reading, finished = false, nowMs = 9_000_000L))

        // 在读 -> 已读：沿用 lastReadAt 并保留进度
        val markedFinished = requireNotNull(
            ArchiveRules.applyManualReadingStatus(reading, finished = true, nowMs = 9_000_000L),
        )
        assertEquals(ReadingRecordEntity.STATUS_FINISHED, markedFinished.status)
        assertEquals(lastReadTs, markedFinished.finishedAt)
        assertEquals(0.91f, markedFinished.progress, 0.0001f)
        assertEquals(lastReadTs, markedFinished.lastReadAt)
        assertEquals(9_000_000L, markedFinished.updatedAt)

        // 无 lastReadAt 时回退使用 nowMs
        val noReadTime = reading.copy(lastReadAt = 0L)
        val markedFallback = requireNotNull(
            ArchiveRules.applyManualReadingStatus(noReadTime, finished = true, nowMs = 9_500_000L),
        )
        assertEquals(9_500_000L, markedFallback.finishedAt)

        // 已读 -> 在读：清空 finishedAt 并保留进度
        assertNull(ArchiveRules.applyManualReadingStatus(markedFinished, finished = true, nowMs = 10_000_000L))
        val reverted = requireNotNull(
            ArchiveRules.applyManualReadingStatus(markedFinished, finished = false, nowMs = 10_000_000L),
        )
        assertEquals(ReadingRecordEntity.STATUS_READING, reverted.status)
        assertEquals(0L, reverted.finishedAt)
        assertEquals(0.91f, reverted.progress, 0.0001f)
        assertEquals(10_000_000L, reverted.updatedAt)
    }

    @Test
    fun groupArchiveItems_groupsByWeekDateAndProgressMode() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        // 2026-11-30 为周一
        val nowMs = java.time.ZonedDateTime.of(2026, 11, 30, 17, 0, 0, 0, zone).toInstant().toEpochMilli()
        val thisWeekTs = java.time.ZonedDateTime.of(2026, 11, 30, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val nov25Ts = java.time.ZonedDateTime.of(2026, 11, 25, 20, 0, 0, 0, zone).toInstant().toEpochMilli()
        val lastYearTs = java.time.ZonedDateTime.of(2025, 12, 31, 18, 0, 0, 0, zone).toInstant().toEpochMilli()

        val items = listOf(
            "a" to thisWeekTs,
            "b" to nov25Ts,
            "c" to nov25Ts - 60_000L,
            "d" to lastYearTs,
            "e" to 0L,
        )

        val timeGroups = groupArchiveItems(
            items = items,
            sortMode = ArchiveSortMode.Time,
            timestampOf = { it.second },
            nowEpochMs = nowMs,
            zoneId = zone,
        )
        assertEquals(listOf("本周", "11月25日", "2025年12月31日", "更早"), timeGroups.map { it.label })
        assertEquals(listOf("b", "c"), timeGroups[1].items.map { it.first })

        val progressGroups = groupArchiveItems(
            items = items,
            sortMode = ArchiveSortMode.Progress,
            timestampOf = { it.second },
            nowEpochMs = nowMs,
            zoneId = zone,
        )
        assertEquals(1, progressGroups.size)
        assertEquals("按进度从高到低", progressGroups[0].label)
        assertEquals(5, progressGroups[0].items.size)
    }

    @Test
    fun buildWatchSubtitle_omitsDuplicateTitleAndFormatsStatus() {
        val movieDuplicate = WatchRecordEntity(
            id = "tmdb:movie:1",
            title = "野兽赛跑",
            mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
            status = WatchRecordEntity.STATUS_WATCHING,
            lastEpisodeName = "野兽赛跑",
            totalWatchedSeconds = 120L,
        )
        assertEquals("电影 · 累计 2 分钟", buildWatchSubtitle(movieDuplicate))

        val tvWatching = WatchRecordEntity(
            id = "tmdb:tv:2",
            title = "霓裳尽欢",
            mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
            status = WatchRecordEntity.STATUS_WATCHING,
            lastEpisodeName = "第02集",
            totalWatchedSeconds = 360L,
        )
        assertEquals("第02集 · 累计 6 分钟", buildWatchSubtitle(tvWatching))

        val tvWatched = tvWatching.copy(
            status = WatchRecordEntity.STATUS_WATCHED,
            lastEpisodeName = "第01集",
        )
        assertEquals("第01集 · 已看完", buildWatchSubtitle(tvWatched))
    }

    private class InMemoryBookDao : BookDao {
        private val items = MutableStateFlow<List<BookEntity>>(emptyList())

        override fun observeAll(): Flow<List<BookEntity>> = items
        override suspend fun getAll(): List<BookEntity> = items.value
        override fun observeById(id: String): Flow<BookEntity?> = MutableStateFlow(items.value.firstOrNull { it.id == id })
        override suspend fun getById(id: String): BookEntity? = items.value.firstOrNull { it.id == id }
        override suspend fun findByContentHash(contentHash: String): BookEntity? =
            items.value.firstOrNull { it.contentHash == contentHash }

        override suspend fun upsert(book: BookEntity) {
            items.value = items.value.filterNot { it.id == book.id } + book
        }

        override suspend fun updateContentHash(bookId: String, contentHash: String) {
            items.value = items.value.map { if (it.id == bookId) it.copy(contentHash = contentHash) else it }
        }

        override suspend fun updateProgress(
            bookId: String,
            chapterIndex: Int,
            charOffset: Int,
            ttsSentenceIndex: Int,
            progress: Float,
            lastReadAt: Long,
        ) {
            items.value = items.value.map {
                if (it.id == bookId) {
                    it.copy(
                        lastChapterIndex = chapterIndex,
                        lastCharOffset = charOffset,
                        lastTtsSentenceIndex = ttsSentenceIndex,
                        progress = progress,
                        lastReadAt = lastReadAt,
                    )
                } else {
                    it
                }
            }
        }

        override suspend fun updateTitle(bookId: String, title: String) {
            items.value = items.value.map { if (it.id == bookId) it.copy(title = title) else it }
        }

        override suspend fun deleteById(bookId: String) {
            items.value = items.value.filterNot { it.id == bookId }
        }
    }
}
