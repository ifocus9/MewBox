package com.mewbox.tv.domain.sync

import com.mewbox.tv.bean.ArchiveSnapshot
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.History
import com.mewbox.tv.bean.HistoryRebinder
import com.mewbox.tv.bean.HistorySyncItem
import com.mewbox.tv.bean.PlaybackBackupSnapshot
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.TrackPreference
import com.mewbox.tv.bean.TrackPreferenceSyncItem
import com.mewbox.tv.bean.WatchRecordEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergerTest {

    @Test
    fun mergeArchive_lwwAndCumulativeStats() {
        val now = 1_000_000_000_000L
        val local = WatchRecordEntity(
            id = "tmdb:tv:100",
            title = "三体",
            mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
            posterUrl = "",
            tmdbId = 100,
            status = WatchRecordEntity.STATUS_WATCHING,
            lastEpisodeName = "第5集",
            lastEpisodeIndex = 4,
            totalEpisodes = 30,
            progress = 0.5f,
            watchCount = 1,
            totalWatchedSeconds = 3_600L,
            firstWatchedAt = 500_000L,
            lastWatchedAt = 900_000L,
            updatedAt = 900_000L,
        )
        val remote = WatchRecordEntity(
            id = "tmdb:tv:100",
            title = "三体",
            year = "2023",
            mediaType = WatchRecordEntity.MEDIA_TYPE_TV,
            posterUrl = "https://img.example/santi.jpg",
            tmdbId = 100,
            status = WatchRecordEntity.STATUS_WATCHED,
            lastEpisodeName = "第30集",
            lastEpisodeIndex = 29,
            totalEpisodes = 30,
            progress = 0.95f,
            watchCount = 2,
            totalWatchedSeconds = 2_400L,
            firstWatchedAt = 700_000L,
            lastWatchedAt = 950_000L,
            finishedAt = 950_000L,
            updatedAt = 950_000L,
        )

        val merged = SyncMerger.mergeArchive(
            localWatch = listOf(local),
            localReading = emptyList(),
            localTombstones = emptyList(),
            remoteSnapshot = ArchiveSnapshot(watchRecords = listOf(remote)),
            nowMs = now,
        )

        assertEquals(1, merged.watchRecords.size)
        val item = merged.watchRecords.single()
        assertEquals(WatchRecordEntity.STATUS_WATCHED, item.status)
        assertEquals("第30集", item.lastEpisodeName)
        assertEquals("2023", item.year)
        assertEquals("https://img.example/santi.jpg", item.posterUrl)
        // 保留最早的非零首次观看时间，以及更大的观看次数与累计时长
        assertEquals(500_000L, item.firstWatchedAt)
        assertEquals(2, item.watchCount)
        assertEquals(3_600L, item.totalWatchedSeconds)
        assertTrue(merged.localChanged)
        assertTrue(merged.needUpload)
    }

    @Test
    fun mergeArchive_tombstonePreventsResurrectionAndSuppressesUpgradedTitleKey() {
        val now = 2_000_000_000_000L
        val tmdbWatch = WatchRecordEntity(
            id = "tmdb:tv:42",
            title = "繁花",
            tmdbId = 42,
            updatedAt = now - 1_000L,
            lastWatchedAt = now - 1_000L,
        )
        val staleTitleWatch = WatchRecordEntity(
            id = "title:繁花",
            title = "繁花",
            updatedAt = now - 10_000L,
            lastWatchedAt = now - 10_000L,
        )
        val titleUpgradeTombstone = SyncTombstoneEntity(
            entityType = SyncTombstoneEntity.TYPE_WATCH,
            syncKey = "title:繁花",
            deletedAt = now - 2_000L,
        )

        val deletedReading = ReadingRecordEntity(
            id = "hash_abc",
            title = "旧书",
            updatedAt = now - 5_000L,
            lastReadAt = now - 5_000L,
        )
        val readingTombstone = SyncTombstoneEntity(
            entityType = SyncTombstoneEntity.TYPE_READING,
            syncKey = "hash_abc",
            deletedAt = now - 1_000L,
        )

        val result = SyncMerger.mergeArchive(
            localWatch = listOf(tmdbWatch),
            localReading = listOf(deletedReading),
            localTombstones = listOf(titleUpgradeTombstone),
            remoteSnapshot = ArchiveSnapshot(
                watchRecords = listOf(staleTitleWatch),
                archiveTombstones = listOf(readingTombstone),
            ),
            nowMs = now,
        )

        assertEquals(listOf("tmdb:tv:42"), result.watchRecords.map { it.id })
        assertTrue(result.readingRecords.isEmpty())
        assertEquals(listOf("hash_abc"), result.deletedReadingIds)
        assertEquals(2, result.tombstones.size)
    }

    @Test
    fun mergeArchive_revivesItemIfUpdatedStrictlyAfterTombstoneAndCleans90DayExpiredTombstones() {
        val now = 3_000_000_000_000L
        val oldTomb = SyncTombstoneEntity(
            entityType = SyncTombstoneEntity.TYPE_WATCH,
            syncKey = "title:expired",
            deletedAt = now - SyncMerger.TOMBSTONE_TTL_MS - 1_000L,
        )
        val staleTombForRevived = SyncTombstoneEntity(
            entityType = SyncTombstoneEntity.TYPE_READING,
            syncKey = "hash_revive",
            deletedAt = now - 10_000L,
        )
        val revivedBook = ReadingRecordEntity(
            id = "hash_revive",
            title = "重读之书",
            firstReadAt = now - 50_000L,
            lastReadAt = now - 1_000L,
            updatedAt = now - 1_000L,
        )

        val result = SyncMerger.mergeArchive(
            localWatch = emptyList(),
            localReading = listOf(revivedBook),
            localTombstones = listOf(oldTomb),
            remoteSnapshot = ArchiveSnapshot(
                archiveTombstones = listOf(staleTombForRevived),
            ),
            nowMs = now,
        )

        assertEquals(1, result.readingRecords.size)
        assertTrue("超过90天墓碑和被更新记录撤销的墓碑均应清理", result.tombstones.isEmpty())
    }

    @Test
    fun mergePlaybackBackup_bindsMatchedConfigUrlAndPreservesUnmatched() {
        val now = 4_000_000_000_000L
        val localConfig = Config(
            url = "https://sub.example.com/tv.json",
            name = "主力订阅",
            id = "local_cfg_uuid_999",
        )
        val remoteMatchedItem = HistorySyncItem(
            syncKey = SyncKeys.historySyncKey("HTTPS://SUB.EXAMPLE.COM/tv.json/", "site_a", "vod_1"),
            configId = "old_device_cfg_uuid_111",
            configUrl = "HTTPS://SUB.EXAMPLE.COM/tv.json/",
            configName = "旧设备名称",
            siteKey = "site_a",
            siteName = "站点A",
            vodId = "vod_1",
            vodName = "流浪地球",
            episodeName = "正片",
            episodeIndex = 0,
            position = 120_000L,
            duration = 3_600_000L,
            updatedAt = now - 1_000L,
        )
        val remoteUnmatchedItem = HistorySyncItem(
            syncKey = SyncKeys.historySyncKey("https://other.example.com/sub.json", "site_b", "vod_2"),
            configId = "other_device_uuid_222",
            configUrl = "https://other.example.com/sub.json",
            configName = "暂未添加的订阅",
            siteKey = "site_b",
            siteName = "站点B",
            vodId = "vod_2",
            vodName = "未订阅剧集",
            updatedAt = now - 2_000L,
        )
        val remoteTrack = TrackPreferenceSyncItem(
            historySyncKey = remoteMatchedItem.syncKey,
            type = 3,
            name = "中文字幕",
            language = "zh",
            updatedAt = now - 1_000L,
        )

        val result = SyncMerger.mergePlaybackBackup(
            localHistories = emptyList(),
            localTracks = emptyList(),
            localConfigs = listOf(localConfig),
            localTombstones = emptyList(),
            remoteSnapshot = PlaybackBackupSnapshot(
                histories = listOf(remoteMatchedItem, remoteUnmatchedItem),
                trackPreferences = listOf(remoteTrack),
            ),
            nowMs = now,
        )

        assertEquals(2, result.histories.size)
        val bound = result.histories.first { it.vodId == "vod_1" }
        assertEquals("local_cfg_uuid_999", bound.configId)
        assertEquals("主力订阅", bound.configName)
        assertEquals(History.key("site_a", "vod_1", "local_cfg_uuid_999"), bound.key)

        val track = result.trackPreferences.single()
        assertEquals(bound.key, track.key)
        assertEquals("中文字幕", track.name)

        // 本机暂未添加的订阅历史完整保留不丢数据
        val unmatched = result.histories.first { it.vodId == "vod_2" }
        assertEquals("other_device_uuid_222", unmatched.configId)
        assertFalse(result.needUpload)
    }

    @Test
    fun historyRebinder_caseB_rebindsSyncedHistoriesWhenSubscriptionAddedLater() {
        val syncedHistory = History(
            key = History.key("site_a", "vod_77", "remote_device_cfg"),
            configId = "remote_device_cfg",
            configUrl = "https://sub.example.com/box.json/",
            configName = "远端名字",
            siteKey = "site_a",
            siteName = "站点A",
            vodId = "vod_77",
            vodName = "漫长的季节",
            vodPic = "",
            vodFlag = "线路1",
            episodeName = "第3集",
            episodeUrl = "play_3",
            episodeIndex = 2,
            position = 45_000L,
            duration = 2_400_000L,
            updatedAt = 5_000L,
        )
        val syncedTrack = TrackPreference(
            key = syncedHistory.key,
            type = 1,
            name = "国语音轨",
            updatedAt = 5_000L,
        )
        val newlyAddedConfig = Config(
            url = "https://sub.example.com/box.json",
            name = "我的新订阅",
            id = "new_local_cfg_id",
        )

        val plan = HistoryRebinder.planForConfig(
            config = newlyAddedConfig,
            allHistories = listOf(syncedHistory),
            allTracks = listOf(syncedTrack),
        )

        assertFalse(plan.isEmpty)
        assertEquals(listOf(syncedHistory.key), plan.deleteHistoryKeys)
        assertEquals(listOf(syncedHistory.key), plan.deleteTrackKeys)
        val expectedKey = History.key("site_a", "vod_77", "new_local_cfg_id")
        assertEquals(expectedKey, plan.upsertHistories.single().key)
        assertEquals("new_local_cfg_id", plan.upsertHistories.single().configId)
        assertEquals("我的新订阅", plan.upsertHistories.single().configName)
        assertEquals(expectedKey, plan.upsertTracks.single().key)
    }
}
