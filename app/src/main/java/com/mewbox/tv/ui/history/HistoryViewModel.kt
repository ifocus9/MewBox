package com.mewbox.tv.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.tmdb.TmdbCache
import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.api.tmdb.TmdbRepository
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.api.tmdb.bean.TmdbMedia
import com.mewbox.tv.bean.History
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.player.Players
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import javax.inject.Inject

data class HistoryUiState(
    val items: List<History> = emptyList(),
    val isLoading: Boolean = true,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: SiteRepository,
    private val settingsRepository: SettingsRepository,
    private val tmdbClient: TmdbClient,
    private val tmdbCache: TmdbCache,
    private val tmdbRepository: TmdbRepository,
) : ViewModel() {

    private val attemptedCoverKeys = mutableSetOf<String>()
    private val coverBackfillChannel = Channel<History>(capacity = Channel.UNLIMITED)

    val uiState: StateFlow<HistoryUiState> = combine(
        settingsRepository.configUrlFlow,
        settingsRepository.configIdFlow,
    ) { configUrl, configId -> configUrl to configId }
        .flatMapLatest { (configUrl, configId) ->
            repository.observeHistories(configId = configId, configUrl = configUrl)
                .onEach { list ->
                    list.forEach { history ->
                        if (history.vodPic.isBlank()) {
                            requestCoverBackfill(history)
                        }
                    }
                }
                .map { list ->
                    HistoryUiState(items = list, isLoading = false)
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUiState())

    init {
        viewModelScope.launch {
            for (history in coverBackfillChannel) {
                backfillCoverFromTmdb(history)
            }
        }
    }

    /**
     * 请求为缺失或加载失败的播放记录自动适配 TMDB 封面（会话内按记录 key 去重，串行限流）
     */
    fun requestCoverBackfill(history: History) {
        if (history.vodName.isBlank()) return
        if (!attemptedCoverKeys.add(history.key)) return
        coverBackfillChannel.trySend(history)
    }

    private suspend fun backfillCoverFromTmdb(history: History) {
        try {
            val cleaned = TmdbClient.cleanTitle(history.vodName)
            if (cleaned.isBlank()) return

            val config = tmdbRepository.getTmdbConfig()
            val imageBase = config.imageBase.trimEnd('/').ifEmpty { TmdbClient.DEFAULT_IMAGE_BASE }

            // 1. 优先命中本地 TMDB 缓存（零网络开销）
            val cachedMatch = tmdbCache.getMatchByTitle(cleaned)
            val resolvedPoster = if (cachedMatch != null) {
                pickPosterFromDetail(cachedMatch.detail, imageBase, cachedMatch.overrideSeason)
            } else {
                // 2. 缓存未命中时，仅在 TMDB 已启用且配置 Key 且未命中负缓存时在线搜索
                if (!config.enable || config.apiKey.isBlank() || tmdbCache.isNegative(cleaned)) {
                    return
                }
                val searchRes = runCatching {
                    withTimeout(COVER_SEARCH_TIMEOUT_MS) { tmdbClient.searchMulti(cleaned) }
                }.getOrElse { e ->
                    when (e) {
                        is TimeoutCancellationException -> {
                            Timber.w("历史记录补封面 TMDB 搜索超时: $cleaned")
                            return
                        }
                        is CancellationException -> throw e
                        else -> {
                            Timber.w(e, "历史记录补封面 TMDB 搜索失败: $cleaned")
                            return
                        }
                    }
                }.getOrNull() ?: return

                var best = TmdbClient.pickBestMatch(cleaned, searchRes)
                if (best == null) {
                    val candidates = searchRes.results.filter { it.mediaType != "person" }
                    if (candidates.isEmpty()) {
                        tmdbCache.markNegative(cleaned)
                        return
                    }
                    best = TmdbClient.pickFallbackMatch(cleaned, searchRes) ?: return
                }
                pickPosterFromMedia(best, imageBase)
            }

            if (resolvedPoster.isNullOrBlank() || resolvedPoster == history.vodPic) return

            // 保存前复查记录是否仍存在，避免把请求期间刚删除的记录写回数据库；同时保留原 updatedAt 不打乱排序
            val existing = repository.getHistory(history.siteKey, history.vodId, history.configId) ?: return
            if (existing.vodPic == resolvedPoster) return
            repository.saveHistory(existing.copy(vodPic = resolvedPoster))
            Timber.i("已自动补全播放记录封面: ${history.vodName} -> $resolvedPoster")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "自动补全播放记录封面异常: ${history.vodName}")
        }
    }

    fun deleteHistory(key: String) {
        viewModelScope.launch {
            repository.deleteHistory(key)
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            val activeId = repository.getActiveConfigId()
            if (activeId.isNotBlank()) {
                repository.clearHistories(activeId)
            }
        }
    }

    companion object {
        private const val COVER_SEARCH_TIMEOUT_MS = 10_000L

        internal fun pickPosterFromDetail(
            detail: TmdbDetail,
            imageBase: String,
            overrideSeason: Int? = null,
        ): String? {
            val base = imageBase.trimEnd('/').ifEmpty { TmdbClient.DEFAULT_IMAGE_BASE }
            val primaryPoster = TmdbClient.imageUrl(base, detail.effectivePosterPath(overrideSeason), "w780")
            if (primaryPoster.isNotEmpty()) return primaryPoster

            val imagePoster = detail.images?.posters.orEmpty()
                .filter { !it.filePath.isNullOrBlank() }
                .sortedByDescending { it.voteAverage }
                .firstOrNull()
                ?.filePath
                ?.let { TmdbClient.imageUrl(base, it, "w780") }
            if (!imagePoster.isNullOrEmpty()) return imagePoster

            val primaryBackdrop = TmdbClient.imageUrl(base, detail.backdropPath, "w1280")
            if (primaryBackdrop.isNotEmpty()) return primaryBackdrop

            return detail.images?.backdrops.orEmpty()
                .filter { !it.filePath.isNullOrBlank() }
                .sortedByDescending { it.voteAverage }
                .firstOrNull()
                ?.filePath
                ?.let { TmdbClient.imageUrl(base, it, "w1280") }
                ?.takeIf { it.isNotEmpty() }
        }

        internal fun pickPosterFromMedia(media: TmdbMedia, imageBase: String): String? {
            val base = imageBase.trimEnd('/').ifEmpty { TmdbClient.DEFAULT_IMAGE_BASE }
            val poster = TmdbClient.imageUrl(base, media.posterPath, "w780")
            if (poster.isNotEmpty()) return poster
            return TmdbClient.imageUrl(base, media.backdropPath, "w1280").takeIf { it.isNotEmpty() }
        }

        fun formatProgress(position: Long, duration: Long): String {
            if (position <= 0L) return "刚刚观看"
            val posStr = Players.formatDuration(position)
            return if (duration > 0L) {
                val percent = ((position.toFloat() / duration) * 100).toInt().coerceIn(1, 100)
                val durStr = Players.formatDuration(duration)
                "已看 $percent% ($posStr / $durStr)"
            } else {
                "已看至 $posStr"
            }
        }
    }
}
