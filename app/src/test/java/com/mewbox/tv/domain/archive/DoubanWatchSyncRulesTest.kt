package com.mewbox.tv.domain.archive

import com.mewbox.tv.api.douban.DoubanInterest
import com.mewbox.tv.api.douban.DoubanPic
import com.mewbox.tv.api.douban.DoubanSubject
import com.mewbox.tv.bean.WatchRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class DoubanWatchSyncRulesTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val nowMs = 1_767_500_000_000L

    private fun interest(
        id: Long,
        title: String,
        year: String = "2020",
        type: String = "movie",
        createTime: String = "2024-06-15 20:30:00",
        largePic: String = "https://img2.doubanio.com/l.webp",
        normalPic: String = "",
    ): DoubanInterest = DoubanInterest(
        id = id,
        createTime = createTime,
        subject = DoubanSubject(
            title = title,
            year = year,
            type = type,
            pic = DoubanPic(large = largePic, normal = normalPic),
        ),
    )

    @Test
    fun `parseDoubanCreateTimeMs parses full datetime and date-only safely`() {
        val fullMs = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-06-15 20:30:00", shanghai)
        val dateOnlyMs = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-06-15", shanghai)
        assertTrue(fullMs > dateOnlyMs)
        assertEquals(0L, DoubanWatchSyncRules.parseDoubanCreateTimeMs("", shanghai))
        assertEquals(0L, DoubanWatchSyncRules.parseDoubanCreateTimeMs("invalid", shanghai))
    }

    @Test
    fun `imports done and doing interests with accurate status mediaType and timestamps`() {
        val doneTime = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-05-01 21:00:00", shanghai)
        val doingTime = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-06-02 18:00:00", shanghai)

        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = emptyList(),
            doneInterests = listOf(
                interest(1L, "肖申克的救赎", year = "1994", type = "movie", createTime = "2024-05-01 21:00:00"),
            ),
            doingInterests = listOf(
                interest(2L, "漫长的季节", year = "2023", type = "tv", createTime = "2024-06-02 18:00:00"),
            ),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(2, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertEquals(0, plan.skippedCount)

        val movie = plan.toUpsert.first { it.title == "肖申克的救赎" }
        assertEquals("title:肖申克的救赎", movie.id)
        assertEquals(WatchRecordEntity.STATUS_WATCHED, movie.status)
        assertEquals(WatchRecordEntity.MEDIA_TYPE_MOVIE, movie.mediaType)
        assertEquals(1, movie.totalEpisodes)
        assertEquals(1f, movie.progress, 0.001f)
        assertEquals(doneTime, movie.firstWatchedAt)
        assertEquals(doneTime, movie.lastWatchedAt)
        assertEquals(doneTime, movie.finishedAt)
        assertEquals(nowMs, movie.updatedAt)

        val tv = plan.toUpsert.first { it.title == "漫长的季节" }
        assertEquals("title:漫长的季节", tv.id)
        assertEquals(WatchRecordEntity.STATUS_WATCHING, tv.status)
        assertEquals(WatchRecordEntity.MEDIA_TYPE_TV, tv.mediaType)
        assertEquals(0, tv.totalEpisodes)
        assertEquals(0f, tv.progress, 0.001f)
        assertEquals(doingTime, tv.firstWatchedAt)
        assertEquals(doingTime, tv.lastWatchedAt)
        assertEquals(0L, tv.finishedAt)
    }

    @Test
    fun `done takes precedence over doing for duplicate titles in same sync`() {
        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = emptyList(),
            doneInterests = listOf(interest(1L, "沙丘2", year = "2024")),
            doingInterests = listOf(interest(2L, "沙丘2", year = "2024")),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(1, plan.addedCount)
        assertEquals(1, plan.skippedCount)
        assertEquals(1, plan.toUpsert.size)
        assertEquals(WatchRecordEntity.STATUS_WATCHED, plan.toUpsert.single().status)
    }

    @Test
    fun `upgrades existing watching tmdb record while preserving local stats`() {
        val localLastAt = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-03-01 10:00:00", shanghai)
        val doubanDoneAt = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-04-01 22:00:00", shanghai)
        val existing = WatchRecordEntity(
            id = "tmdb:tv:9527",
            title = "三体",
            year = "",
            mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
            posterUrl = "",
            tmdbId = 9527,
            status = WatchRecordEntity.STATUS_WATCHING,
            lastEpisodeName = "第12集",
            lastEpisodeIndex = 11,
            totalEpisodes = 30,
            progress = 0.4f,
            watchCount = 2,
            totalWatchedSeconds = 18_000L,
            firstWatchedAt = localLastAt,
            lastWatchedAt = localLastAt,
            finishedAt = 0L,
            updatedAt = localLastAt,
        )

        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = listOf(existing),
            doneInterests = listOf(
                interest(10L, "三体", year = "2023", type = "tv", createTime = "2024-04-01 22:00:00"),
            ),
            doingInterests = emptyList(),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(0, plan.addedCount)
        assertEquals(1, plan.updatedCount)
        val merged = plan.toUpsert.single()
        assertEquals("tmdb:tv:9527", merged.id)
        assertEquals(9527, merged.tmdbId)
        assertEquals(WatchRecordEntity.STATUS_WATCHED, merged.status)
        assertEquals("2023", merged.year)
        assertEquals("https://img2.doubanio.com/l.webp", merged.posterUrl)
        assertEquals("第12集", merged.lastEpisodeName)
        assertEquals(18_000L, merged.totalWatchedSeconds)
        assertEquals(2, merged.watchCount)
        assertEquals(0.4f, merged.progress, 0.001f)
        assertEquals(localLastAt, merged.firstWatchedAt)
        assertEquals(doubanDoneAt, merged.lastWatchedAt)
        assertEquals(doubanDoneAt, merged.finishedAt)
        assertEquals(nowMs, merged.updatedAt)
    }

    @Test
    fun `doing never downgrades existing watched record and skips unchanged records`() {
        val watchedAt = DoubanWatchSyncRules.parseDoubanCreateTimeMs("2024-01-10 20:00:00", shanghai)
        val existing = WatchRecordEntity(
            id = "tmdb:movie:100",
            title = "盗梦空间",
            year = "2010",
            mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
            posterUrl = "https://image.tmdb.org/t/p/w780/existing.jpg",
            tmdbId = 100,
            status = WatchRecordEntity.STATUS_WATCHED,
            totalEpisodes = 1,
            progress = 1f,
            watchCount = 1,
            firstWatchedAt = watchedAt,
            lastWatchedAt = watchedAt,
            finishedAt = watchedAt,
            updatedAt = watchedAt,
        )

        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = listOf(existing),
            doneInterests = emptyList(),
            doingInterests = listOf(
                interest(20L, "盗梦空间", year = "2010", type = "movie", createTime = "2024-02-01 12:00:00"),
            ),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(0, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertEquals(1, plan.skippedCount)
        assertTrue(plan.toUpsert.isEmpty())
    }

    @Test
    fun `different year tmdb movie is not merged with same-title remake`() {
        val existing = WatchRecordEntity(
            id = "tmdb:movie:1984",
            title = "沙丘",
            year = "1984",
            mediaType = WatchRecordEntity.MEDIA_TYPE_MOVIE,
            posterUrl = "https://image.tmdb.org/1984.jpg",
            tmdbId = 1984,
            status = WatchRecordEntity.STATUS_WATCHING,
            firstWatchedAt = 1000L,
            lastWatchedAt = 1000L,
        )

        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = listOf(existing),
            doneInterests = listOf(interest(30L, "沙丘", year = "2021", type = "movie")),
            doingInterests = emptyList(),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(1, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertEquals("title:沙丘", plan.toUpsert.single().id)
        assertEquals("2021", plan.toUpsert.single().year)
    }

    @Test
    fun `ignores blank titles safely`() {
        val plan = DoubanWatchSyncRules.planSync(
            existingRecords = emptyList(),
            doneInterests = listOf(interest(99L, "   ")),
            doingInterests = emptyList(),
            nowMs = nowMs,
            timezoneId = "Asia/Shanghai",
            zoneId = shanghai,
        )

        assertEquals(0, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertEquals(0, plan.skippedCount)
        assertTrue(plan.toUpsert.isEmpty())
    }
}
