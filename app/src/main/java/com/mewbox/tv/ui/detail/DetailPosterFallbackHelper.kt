package com.mewbox.tv.ui.detail

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.mewbox.tv.api.tmdb.TmdbClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 详情页海报探测与 TMDB 海报兜底回填协作者。
 */
internal class DetailPosterFallbackHelper(
    private val scope: CoroutineScope,
    private val appContext: Context,
    private val uiState: MutableStateFlow<DetailUiState>,
    private val getFallbackSiteKey: () -> String,
    private val playbackTracker: DetailPlaybackTracker,
) {
    private var posterProbeJob: Job? = null
    private var originalVodPic: String = ""
    private var originalPosterLoadFailed: Boolean = false
    private var hasAppliedTmdbPosterFallback: Boolean = false

    fun reset() {
        posterProbeJob?.cancel()
        posterProbeJob = null
        originalVodPic = ""
        originalPosterLoadFailed = false
        hasAppliedTmdbPosterFallback = false
    }

    fun onVodPosterReady(vodPic: String) {
        if (vodPic == originalVodPic && (posterProbeJob?.isActive == true || originalPosterLoadFailed || hasAppliedTmdbPosterFallback)) {
            return
        }
        originalVodPic = vodPic
        originalPosterLoadFailed = false
        hasAppliedTmdbPosterFallback = false
        posterProbeJob?.cancel()
        if (vodPic.isBlank()) {
            applyTmdbPosterFallbackIfNeeded()
        } else {
            probeOriginalPoster(vodPic)
        }
    }

    fun applyTmdbPosterFallbackIfNeeded() {
        val state = uiState.value
        val vod = state.vod ?: return
        val needsFallback = originalVodPic.isBlank() || originalPosterLoadFailed || hasAppliedTmdbPosterFallback
        if (!needsFallback) return

        val fallbackPoster = pickTmdbPosterFallback(state) ?: return
        if (vod.vodPic == fallbackPoster) return

        hasAppliedTmdbPosterFallback = true
        uiState.update { current ->
            val currentVod = current.vod
            if (currentVod != null && currentVod.vodId == vod.vodId) {
                current.copy(vod = currentVod.copy(vodPic = fallbackPoster))
            } else {
                current
            }
        }
        val siteKey = state.currentSite?.key?.takeIf { it.isNotBlank() } ?: getFallbackSiteKey()
        if (siteKey.isNotBlank() && vod.vodId.isNotBlank()) {
            playbackTracker.updateVodPic(siteKey, vod.vodId, fallbackPoster)
        }
        Timber.i("已从 TMDB 补充影片海报地址: ${vod.vodName} -> $fallbackPoster")
    }

    private fun probeOriginalPoster(url: String) {
        posterProbeJob?.cancel()
        if (url.isBlank()) return
        posterProbeJob = scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val loader = SingletonImageLoader.get(appContext)
                val request = ImageRequest.Builder(appContext)
                    .data(url)
                    .build()
                loader.execute(request)
            }.getOrNull()
            if (result !is SuccessResult) {
                Timber.w("原始影片海报加载失败，准备使用 TMDB 海报补充: $url")
                onOriginalPosterLoadFailed(url)
            }
        }
    }

    private fun onOriginalPosterLoadFailed(failedUrl: String) {
        if (failedUrl.isBlank() || failedUrl != originalVodPic) return
        if (originalPosterLoadFailed) return
        originalPosterLoadFailed = true
        applyTmdbPosterFallbackIfNeeded()
    }

    private fun pickTmdbPosterFallback(state: DetailUiState): String? {
        val detail = state.tmdbDetail
        val base = state.tmdbImageBase.trimEnd('/').ifEmpty { "https://image.tmdb.org/t/p" }
        if (detail != null) {
            val primaryPoster = TmdbClient.imageUrl(base, detail.posterPath, "w780")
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
