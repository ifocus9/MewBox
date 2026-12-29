package com.mewbox.tv.ui.detail

import com.mewbox.tv.api.tmdb.TmdbClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber

/**
 * 详情页 TMDB 海报回填协作者：
 * 只要匹配到 TMDB 数据，统一用 TMDB 封面覆盖 `vod.vodPic` 并同步回填播放记录；
 * 未匹配到 TMDB 时保留站源默认封面。
 */
internal class DetailPosterFallbackHelper internal constructor(
    private val uiState: MutableStateFlow<DetailUiState>,
    private val getFallbackSiteKey: () -> String,
    private val onUpdateVodPic: (siteKey: String, vodId: String, vodPic: String) -> Unit,
) {
    constructor(
        uiState: MutableStateFlow<DetailUiState>,
        getFallbackSiteKey: () -> String,
        playbackTracker: DetailPlaybackTracker,
    ) : this(
        uiState = uiState,
        getFallbackSiteKey = getFallbackSiteKey,
        onUpdateVodPic = playbackTracker::updateVodPic,
    )

    fun applyTmdbPosterIfMatched() {
        val state = uiState.value
        val vod = state.vod ?: return
        val tmdbPoster = pickTmdbPoster(state) ?: return
        if (vod.vodPic == tmdbPoster) return

        uiState.update { current ->
            val currentVod = current.vod
            if (currentVod != null && currentVod.vodId == vod.vodId) {
                current.copy(vod = currentVod.copy(vodPic = tmdbPoster))
            } else {
                current
            }
        }
        val siteKey = state.currentSite?.key?.takeIf { it.isNotBlank() } ?: getFallbackSiteKey()
        if (siteKey.isNotBlank() && vod.vodId.isNotBlank()) {
            onUpdateVodPic(siteKey, vod.vodId, tmdbPoster)
        }
        Timber.i("已从 TMDB 更新影片海报地址: ${vod.vodName} -> $tmdbPoster")
    }

    private fun pickTmdbPoster(state: DetailUiState): String? {
        val detail = state.tmdbDetail
        val base = state.tmdbImageBase.trimEnd('/').ifEmpty { TmdbClient.DEFAULT_IMAGE_BASE }
        if (detail != null) {
            val primaryPoster = TmdbClient.imageUrl(base, detail.effectivePosterPath(state.tmdbSeasonOverride), "w780")
            if (primaryPoster.isNotEmpty()) return primaryPoster

            val imagePoster = detail.images?.posters.orEmpty()
                .filter { !it.filePath.isNullOrBlank() }
                .sortedByDescending { it.voteAverage }
                .firstOrNull()
                ?.filePath
                ?.let { TmdbClient.imageUrl(base, it, "w780") }
            if (!imagePoster.isNullOrEmpty()) return imagePoster
        }
        state.quickPoster?.takeIf { it.isNotBlank() }?.let { return it }
        if (detail != null) {
            val primaryBackdrop = TmdbClient.imageUrl(base, detail.backdropPath, "w1280")
            if (primaryBackdrop.isNotEmpty()) return primaryBackdrop

            val imageBackdrop = detail.images?.backdrops.orEmpty()
                .filter { !it.filePath.isNullOrBlank() }
                .sortedByDescending { it.voteAverage }
                .firstOrNull()
                ?.filePath
                ?.let { TmdbClient.imageUrl(base, it, "w1280") }
            if (!imageBackdrop.isNullOrEmpty()) return imageBackdrop
        }
        return state.quickBackdrop?.takeIf { it.isNotBlank() }
    }
}
