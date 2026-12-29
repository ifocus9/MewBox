package com.mewbox.tv

import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.api.tmdb.bean.TmdbImageItem
import com.mewbox.tv.api.tmdb.bean.TmdbImages
import com.mewbox.tv.api.tmdb.bean.TmdbSeasonSummary
import com.mewbox.tv.bean.Site
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.ui.detail.DetailPosterFallbackHelper
import com.mewbox.tv.ui.detail.DetailUiState
import com.mewbox.tv.ui.detail.detailPosterUrls
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailPosterPolicyTest {

    @Test
    fun `when tmdb images matched, carousel excludes original vodPic`() {
        val vod = Vod(
            vodId = "1",
            vodName = "测试影片",
            vodPic = "https://site.example.com/original-poster.jpg",
        )
        val tmdbDetail = TmdbDetail(
            id = 100,
            backdropPath = "/backdrop.jpg",
            posterPath = "/poster.jpg",
            images = TmdbImages(
                backdrops = listOf(TmdbImageItem(filePath = "/bd1.jpg", voteAverage = 8.0)),
                posters = listOf(TmdbImageItem(filePath = "/p1.jpg", voteAverage = 7.5)),
            ),
        )

        val urls = detailPosterUrls(
            vod = vod,
            tmdbDetail = tmdbDetail,
            tmdbImageBase = "https://image.tmdb.org/t/p",
        )

        assertFalse(urls.contains(vod.vodPic))
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/w1280/bd1.jpg",
                "https://image.tmdb.org/t/p/w780/p1.jpg",
            ),
            urls,
        )
    }

    @Test
    fun `when only quick tmdb poster matched, carousel excludes original vodPic`() {
        val vod = Vod(
            vodId = "1",
            vodName = "测试影片",
            vodPic = "https://site.example.com/original-poster.jpg",
        )

        val urls = detailPosterUrls(
            vod = vod,
            tmdbDetail = null,
            tmdbImageBase = "https://image.tmdb.org/t/p",
            quickBackdrop = null,
            quickPoster = "https://image.tmdb.org/t/p/w780/quick-poster.jpg",
        )

        assertEquals(listOf("https://image.tmdb.org/t/p/w780/quick-poster.jpg"), urls)
    }

    @Test
    fun `when no tmdb images matched, carousel falls back to original vodPic`() {
        val vod = Vod(
            vodId = "1",
            vodName = "测试影片",
            vodPic = "https://site.example.com/original-poster.jpg",
        )

        val urls = detailPosterUrls(
            vod = vod,
            tmdbDetail = null,
            tmdbImageBase = "https://image.tmdb.org/t/p",
        )

        assertEquals(listOf("https://site.example.com/original-poster.jpg"), urls)
    }

    @Test
    fun `when overrideSeason has dedicated poster, carousel places it first`() {
        val vod = Vod(
            vodId = "1",
            vodName = "喜人奇妙夜",
            vodPic = "https://site.example.com/original-poster.jpg",
        )
        val tmdbDetail = TmdbDetail(
            id = 9001,
            rawMediaType = "tv",
            backdropPath = "/backdrop.jpg",
            posterPath = "/poster.jpg",
            seasons = listOf(
                TmdbSeasonSummary(id = 1, seasonNumber = 1, episodeCount = 23, posterPath = "/s1.jpg"),
                TmdbSeasonSummary(id = 3, seasonNumber = 3, episodeCount = 10, posterPath = "/s3.jpg"),
            ),
            images = TmdbImages(
                backdrops = listOf(TmdbImageItem(filePath = "/bd1.jpg", voteAverage = 8.0)),
                posters = listOf(TmdbImageItem(filePath = "/p1.jpg", voteAverage = 7.5)),
            ),
        )

        val defaultUrls = detailPosterUrls(
            vod = vod,
            tmdbDetail = tmdbDetail,
            tmdbImageBase = "https://image.tmdb.org/t/p",
        )
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/w1280/bd1.jpg",
                "https://image.tmdb.org/t/p/w780/p1.jpg",
            ),
            defaultUrls,
        )

        val season3Urls = detailPosterUrls(
            vod = vod,
            tmdbDetail = tmdbDetail,
            tmdbImageBase = "https://image.tmdb.org/t/p",
            overrideSeason = 3,
        )
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/w780/s3.jpg",
                "https://image.tmdb.org/t/p/w1280/bd1.jpg",
                "https://image.tmdb.org/t/p/w780/p1.jpg",
            ),
            season3Urls,
        )
    }

    @Test
    fun `when tmdb detail matched, overwrites source vodPic and notifies history update`() {
        val originalPic = "https://any-source.example.com/custom-cover.jpg"
        val tmdbPoster = "https://image.tmdb.org/t/p/w780/tmdb.jpg"
        val site = Site(key = "any", name = "任意源", type = 3, api = "node:/spider/any/3")
        val uiState = MutableStateFlow(
            DetailUiState(
                currentSite = site,
                vod = Vod(vodId = "v1", vodName = "喜人奇妙夜", vodPic = originalPic),
                tmdbDetail = TmdbDetail(id = 1, rawMediaType = "tv", posterPath = "/tmdb.jpg"),
                tmdbImageBase = "https://image.tmdb.org/t/p",
            ),
        )
        val updates = mutableListOf<Triple<String, String, String>>()
        val helper = DetailPosterFallbackHelper(
            uiState = uiState,
            getFallbackSiteKey = { "any" },
            onUpdateVodPic = { siteKey, vodId, vodPic -> updates.add(Triple(siteKey, vodId, vodPic)) },
        )

        helper.applyTmdbPosterIfMatched()

        assertEquals(tmdbPoster, uiState.value.vod?.vodPic)
        assertEquals(listOf(Triple("any", "v1", tmdbPoster)), updates)
    }

    @Test
    fun `when only quick tmdb poster matched, overwrites source vodPic and notifies history update`() {
        val originalPic = "https://cnb.cool/shenpvip/static/-/git/raw/master/search.png"
        val quickPoster = "https://image.tmdb.org/t/p/w780/quick.jpg"
        val site = Site(key = "mipan", name = "觅盘[搜]", type = 3, api = "node:/spider/mipan/3")
        val uiState = MutableStateFlow(
            DetailUiState(
                currentSite = site,
                vod = Vod(vodId = "v2", vodName = "测试剧", vodPic = originalPic),
                quickPoster = quickPoster,
            ),
        )
        val updates = mutableListOf<Triple<String, String, String>>()
        val helper = DetailPosterFallbackHelper(
            uiState = uiState,
            getFallbackSiteKey = { "mipan" },
            onUpdateVodPic = { siteKey, vodId, vodPic -> updates.add(Triple(siteKey, vodId, vodPic)) },
        )

        helper.applyTmdbPosterIfMatched()

        assertEquals(quickPoster, uiState.value.vod?.vodPic)
        assertEquals(listOf(Triple("mipan", "v2", quickPoster)), updates)
    }

    @Test
    fun `when tmdb not matched, keeps original vodPic without updating history`() {
        val originalPic = "https://any-source.example.com/default-icon.png"
        val site = Site(key = "any", name = "任意源", type = 3, api = "node:/spider/any/3")
        val uiState = MutableStateFlow(
            DetailUiState(
                currentSite = site,
                vod = Vod(vodId = "v3", vodName = "未知影片", vodPic = originalPic),
            ),
        )
        val updates = mutableListOf<Triple<String, String, String>>()
        val helper = DetailPosterFallbackHelper(
            uiState = uiState,
            getFallbackSiteKey = { "any" },
            onUpdateVodPic = { siteKey, vodId, vodPic -> updates.add(Triple(siteKey, vodId, vodPic)) },
        )

        helper.applyTmdbPosterIfMatched()

        assertEquals(originalPic, uiState.value.vod?.vodPic)
        assertTrue(updates.isEmpty())
    }

    @Test
    fun `when season override changes, updates vodPic to season poster`() {
        val oldPoster = "https://image.tmdb.org/t/p/w780/s1.jpg"
        val season3Poster = "https://image.tmdb.org/t/p/w780/s3.jpg"
        val site = Site(key = "mipan", name = "觅盘[搜]", type = 3, api = "node:/spider/mipan/3")
        val detail = TmdbDetail(
            id = 9001,
            rawMediaType = "tv",
            posterPath = "/main.jpg",
            seasons = listOf(
                TmdbSeasonSummary(id = 1, seasonNumber = 1, episodeCount = 23, posterPath = "/s1.jpg"),
                TmdbSeasonSummary(id = 3, seasonNumber = 3, episodeCount = 10, posterPath = "/s3.jpg"),
            ),
        )
        val uiState = MutableStateFlow(
            DetailUiState(
                currentSite = site,
                vod = Vod(vodId = "v4", vodName = "喜人奇妙夜", vodPic = oldPoster),
                tmdbDetail = detail,
                tmdbImageBase = "https://image.tmdb.org/t/p",
                tmdbSeasonOverride = 3,
            ),
        )
        val updates = mutableListOf<Triple<String, String, String>>()
        val helper = DetailPosterFallbackHelper(
            uiState = uiState,
            getFallbackSiteKey = { "mipan" },
            onUpdateVodPic = { siteKey, vodId, vodPic -> updates.add(Triple(siteKey, vodId, vodPic)) },
        )

        helper.applyTmdbPosterIfMatched()

        assertEquals(season3Poster, uiState.value.vod?.vodPic)
        assertEquals(listOf(Triple("mipan", "v4", season3Poster)), updates)
    }

    @Test
    fun `when vodPic already matches tmdb poster, skips redundant history update`() {
        val tmdbPoster = "https://image.tmdb.org/t/p/w780/tmdb.jpg"
        val site = Site(key = "any", name = "任意源", type = 3, api = "node:/spider/any/3")
        val uiState = MutableStateFlow(
            DetailUiState(
                currentSite = site,
                vod = Vod(vodId = "v5", vodName = "测试剧", vodPic = tmdbPoster),
                tmdbDetail = TmdbDetail(id = 5, rawMediaType = "tv", posterPath = "/tmdb.jpg"),
                tmdbImageBase = "https://image.tmdb.org/t/p",
            ),
        )
        val updates = mutableListOf<Triple<String, String, String>>()
        val helper = DetailPosterFallbackHelper(
            uiState = uiState,
            getFallbackSiteKey = { "any" },
            onUpdateVodPic = { siteKey, vodId, vodPic -> updates.add(Triple(siteKey, vodId, vodPic)) },
        )

        helper.applyTmdbPosterIfMatched()

        assertEquals(tmdbPoster, uiState.value.vod?.vodPic)
        assertTrue(updates.isEmpty())
    }
}
