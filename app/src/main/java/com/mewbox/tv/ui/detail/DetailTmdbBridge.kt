package com.mewbox.tv.ui.detail

import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.api.tmdb.bean.TmdbMedia
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.util.TmdbEpisodeMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 详情页 TMDB 匹配、季剧集卡片刷新与手动重新匹配弹窗编排桥。
 */
internal class DetailTmdbBridge(
    private val scope: CoroutineScope,
    private val tmdbCoordinator: DetailTmdbCoordinator,
    private val archiveRepository: ArchiveRepository,
    private val playbackTracker: DetailPlaybackTracker,
    private val uiState: MutableStateFlow<DetailUiState>,
    private val onPosterUpdated: () -> Unit,
) {
    private var tmdbJob: Job? = null
    private var tmdbSeasonJob: Job? = null
    private var tmdbSeasonDetailId: Int? = null
    private var inFlightSeasons: Set<Int> = emptySet()
    private var tmdbRunningName: String? = null

    fun hasStartedOrLoaded(): Boolean = tmdbJob != null || uiState.value.tmdbDetail != null

    fun resetSeasonState() {
        tmdbSeasonJob?.cancel()
        tmdbSeasonJob = null
        tmdbSeasonDetailId = null
        inFlightSeasons = emptySet()
    }

    fun cancelAll() {
        tmdbJob?.cancel()
        tmdbJob = null
        tmdbRunningName = null
        resetSeasonState()
    }

    fun startTmdbLoad(name: String) {
        val cleaned = TmdbClient.cleanTitle(name)
        Timber.d("startTmdbLoad: name=$name, cleaned=$cleaned")
        if (cleaned.isBlank()) return
        // 同一片名已在跑时不要重复取消重启，否则每次重起都会把 searchMulti 的超时预算清零
        if (tmdbJob?.isActive == true && tmdbRunningName.equals(cleaned, ignoreCase = true)) {
            Timber.d("startTmdbLoad: 同名任务仍在运行，跳过重复启动: $cleaned")
            return
        }
        tmdbJob?.cancel()
        resetSeasonState()
        tmdbRunningName = cleaned
        uiState.update { it.copy(tmdbEpisodesBySeason = emptyMap()) }
        tmdbJob = tmdbCoordinator.loadTmdbInfo(
            scope = scope,
            vodName = name,
            onQuick = { poster, backdrop ->
                uiState.update { it.copy(quickPoster = poster, quickBackdrop = backdrop) }
                onPosterUpdated()
            },
            onLoaded = { detail, imageBase ->
                uiState.update {
                    it.copy(
                        tmdbDetail = detail,
                        tmdbImageBase = imageBase,
                        quickPoster = TmdbClient.imageUrl(imageBase, detail.posterPath, "w780").ifEmpty { null },
                        quickBackdrop = TmdbClient.imageUrl(imageBase, detail.backdropPath, "w1280").ifEmpty { null },
                    )
                }
                onPosterUpdated()
                refreshTmdbSeasonEpisodesIfNeeded()
                playbackTracker.updateTmdbInfo(detail, imageBase)
                val vodName = uiState.value.vod?.vodName.orEmpty()
                if (vodName.isNotBlank()) {
                    scope.launch {
                        archiveRepository.upgradeTitleToTmdbIfExists(vodName, detail, imageBase)
                    }
                }
            },
        )
    }

    fun refreshTmdbSeasonEpisodesIfNeeded() {
        val state = uiState.value
        if (!state.isTmdbEpisodeCardEnabled) return
        val detail = state.tmdbDetail ?: return
        if (detail.mediaType != "tv" || detail.id <= 0) return
        val flag = state.selectedFlag ?: return
        if (flag.episodes.isEmpty()) return

        if (tmdbSeasonDetailId != detail.id) {
            tmdbSeasonJob?.cancel()
            inFlightSeasons = emptySet()
            tmdbSeasonDetailId = detail.id
            uiState.update { it.copy(tmdbEpisodesBySeason = emptyMap()) }
        }

        val vodName = state.vod?.vodName.orEmpty()
        val requiredSeasons = TmdbEpisodeMatcher.resolveRequiredSeasons(
            tmdbDetail = detail,
            vodName = vodName,
            flagName = flag.flag,
            episodes = flag.episodes,
        )
        val loadedSeasons = uiState.value.tmdbEpisodesBySeason.keys
        val missingSeasons = requiredSeasons.filter { it !in loadedSeasons }
        if (missingSeasons.isEmpty()) return

        // 若所需季已在拉取中，直接复用进行中请求，避免切线路/配置变更时重复取消重启
        if (tmdbSeasonJob?.isActive == true && missingSeasons.all { it in inFlightSeasons }) {
            return
        }

        val targetSeasons = (inFlightSeasons + missingSeasons)
            .filter { it !in loadedSeasons }
            .distinct()
            .sorted()
        if (targetSeasons.isEmpty()) return

        tmdbSeasonJob?.cancel()
        inFlightSeasons = targetSeasons.toSet()
        val targetDetailId = detail.id
        var launchedJob: Job? = null
        launchedJob = tmdbCoordinator.loadSeasonEpisodes(
            scope = scope,
            tmdbDetail = detail,
            seasonNumbers = targetSeasons,
            onLoaded = { newlyLoaded ->
                uiState.update { current ->
                    if (current.tmdbDetail?.id != targetDetailId) {
                        current
                    } else {
                        current.copy(tmdbEpisodesBySeason = current.tmdbEpisodesBySeason + newlyLoaded)
                    }
                }
            },
        )
        launchedJob.invokeOnCompletion {
            if (tmdbSeasonJob === launchedJob) {
                inFlightSeasons = emptySet()
            }
        }
        tmdbSeasonJob = launchedJob
    }

    fun openTmdbMatchDialog() {
        val vodName = uiState.value.vod?.vodName.orEmpty()
        val currentTitle = uiState.value.tmdbDetail?.displayTitle
        tmdbCoordinator.openTmdbMatchDialog(
            scope = scope,
            vodName = vodName,
            currentDisplayTitle = currentTitle,
            onReady = { initialKeyword, isConfigured, imageBase ->
                uiState.update {
                    it.copy(
                        showTmdbMatchDialog = true,
                        tmdbSearchKeyword = initialKeyword,
                        tmdbSearchResults = emptyList(),
                        tmdbSearchError = null,
                        isTmdbConfigured = isConfigured,
                        tmdbImageBase = imageBase,
                    )
                }
            },
            onAutoSearch = { keyword ->
                searchTmdb(keyword)
            },
        )
    }

    fun closeTmdbMatchDialog() {
        uiState.update {
            it.copy(
                showTmdbMatchDialog = false,
                isSearchingTmdb = false,
            )
        }
    }

    fun searchTmdb(query: String) {
        tmdbCoordinator.searchTmdb(
            scope = scope,
            query = query,
            onStart = { trimmed ->
                uiState.update {
                    it.copy(
                        isSearchingTmdb = true,
                        tmdbSearchKeyword = trimmed,
                        tmdbSearchError = null,
                        isTmdbConfigured = true,
                    )
                }
            },
            onSuccess = { results, errorMsg ->
                uiState.update {
                    it.copy(
                        isSearchingTmdb = false,
                        tmdbSearchResults = results,
                        tmdbSearchError = errorMsg,
                    )
                }
            },
            onError = { errorMsg, isNotConfigured ->
                uiState.update {
                    it.copy(
                        isSearchingTmdb = false,
                        isTmdbConfigured = !isNotConfigured,
                        tmdbSearchError = errorMsg,
                    )
                }
            },
        )
    }

    fun applyTmdbMatch(media: TmdbMedia) {
        val vodName = uiState.value.vod?.vodName.orEmpty()
        tmdbCoordinator.applyTmdbMatch(
            scope = scope,
            media = media,
            vodName = vodName,
            onStart = {
                uiState.update { it.copy(isSearchingTmdb = true) }
            },
            onSuccess = { detail, imageBase ->
                resetSeasonState()
                uiState.update {
                    it.copy(
                        tmdbDetail = detail,
                        tmdbImageBase = imageBase,
                        tmdbEpisodesBySeason = emptyMap(),
                        quickPoster = TmdbClient.imageUrl(imageBase, detail.posterPath, "w780").ifEmpty { null },
                        quickBackdrop = TmdbClient.imageUrl(imageBase, detail.backdropPath, "w1280").ifEmpty { null },
                        showTmdbMatchDialog = false,
                        isSearchingTmdb = false,
                        toastMessage = "已修正匹配为《${detail.displayTitle}》",
                    )
                }
                onPosterUpdated()
                refreshTmdbSeasonEpisodesIfNeeded()
                playbackTracker.updateTmdbInfo(detail, imageBase)
                if (vodName.isNotBlank()) {
                    scope.launch {
                        archiveRepository.upgradeTitleToTmdbIfExists(vodName, detail, imageBase)
                    }
                }
            },
            onError = { errorMsg ->
                uiState.update {
                    it.copy(
                        isSearchingTmdb = false,
                        toastMessage = errorMsg,
                    )
                }
            },
        )
    }
}
