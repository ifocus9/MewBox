package com.mewbox.tv

import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.api.tmdb.bean.TmdbImageItem
import com.mewbox.tv.api.tmdb.bean.TmdbImages
import com.mewbox.tv.api.tmdb.bean.TmdbMedia
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.History
import com.mewbox.tv.player.Players
import com.mewbox.tv.ui.history.HistoryViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {

    @Test
    fun history_key_isConsistent() {
        val key = History.key("t4_site", "vod_123")
        assertEquals("t4_site_vod_123", key)
    }

    @Test
    fun history_key_withConfigId_isScoped() {
        val key = History.key("t4_site", "vod_123", "cfg_abc123")
        assertEquals("cfg_abc123_t4_site_vod_123", key)
    }

    @Test
    fun config_newId_isUniqueAndNonBlank() {
        val id1 = Config.newId()
        val id2 = Config.newId()
        assertTrue(id1.isNotBlank())
        assertTrue(id2.isNotBlank())
        assertNotEquals(id1, id2)
    }

    @Test
    fun history_formatProgress_withDuration() {
        val str = HistoryViewModel.formatProgress(position = 60_000L, duration = 120_000L)
        assertEquals("已看 50% (01:00 / 02:00)", str)
    }

    @Test
    fun history_formatProgress_withoutDuration() {
        val str = HistoryViewModel.formatProgress(position = 75_000L, duration = 0L)
        assertEquals("已看至 01:15", str)
    }

    @Test
    fun history_formatProgress_zeroPosition() {
        val str = HistoryViewModel.formatProgress(position = 0L, duration = 120_000L)
        assertEquals("刚刚观看", str)
    }

    @Test
    fun players_formatDuration_hours() {
        val str = Players.formatDuration(3665_000L) // 1小时1分5秒
        assertEquals("01:01:05", str)
    }

    @Test
    fun players_formatDuration_minutes() {
        val str = Players.formatDuration(125_000L) // 2分5秒
        assertEquals("02:05", str)
    }

    @Test
    fun history_pickPosterFromMedia_prefersPosterThenBackdrop() {
        val withPoster = TmdbMedia(id = 1, posterPath = "/poster.jpg", backdropPath = "/backdrop.jpg")
        assertEquals(
            "https://img.example/t/p/w780/poster.jpg",
            HistoryViewModel.pickPosterFromMedia(withPoster, "https://img.example/t/p/"),
        )

        val backdropOnly = TmdbMedia(id = 2, posterPath = null, backdropPath = "/backdrop.jpg")
        assertEquals(
            "https://img.example/t/p/w1280/backdrop.jpg",
            HistoryViewModel.pickPosterFromMedia(backdropOnly, "https://img.example/t/p"),
        )

        val empty = TmdbMedia(id = 3)
        assertNull(HistoryViewModel.pickPosterFromMedia(empty, "https://img.example/t/p"))
    }

    @Test
    fun history_pickPosterFromDetail_fallsBackToHighestVotedImage() {
        val detail = TmdbDetail(
            id = 10,
            posterPath = null,
            backdropPath = null,
            images = TmdbImages(
                posters = listOf(
                    TmdbImageItem(filePath = "/low.jpg", voteAverage = 2.0),
                    TmdbImageItem(filePath = "/high.jpg", voteAverage = 9.0),
                ),
            ),
        )
        assertEquals(
            "https://img.example/t/p/w780/high.jpg",
            HistoryViewModel.pickPosterFromDetail(detail, "https://img.example/t/p"),
        )
    }
}
