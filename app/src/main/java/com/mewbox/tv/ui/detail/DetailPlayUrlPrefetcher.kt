package com.mewbox.tv.ui.detail

import com.mewbox.tv.bean.Episode
import com.mewbox.tv.bean.Flag
import com.mewbox.tv.bean.PlayUrl
import com.mewbox.tv.bean.Result
import com.mewbox.tv.bean.Site
import com.mewbox.tv.domain.SiteRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 详情页直链解析去重与后台清晰度预解析协作者。
 */
internal class DetailPlayUrlPrefetcher(
    private val scope: CoroutineScope,
    private val repository: SiteRepository,
    private val uiState: MutableStateFlow<DetailUiState>,
) {
    data class InFlightResolve(
        val siteKey: String,
        val flag: String,
        val episodeUrl: String,
        val deferred: Deferred<Result>,
    )

    private var prefetchJob: Job? = null
    private var inFlightResolve: InFlightResolve? = null

    var lastHeaders: Map<String, String> = emptyMap()
        private set
    var lastFormat: String = ""
        private set

    fun resetMetadata() {
        lastHeaders = emptyMap()
        lastFormat = ""
    }

    fun updateMetadata(headers: Map<String, String>, format: String) {
        lastHeaders = headers
        lastFormat = format
    }

    fun cancelPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        inFlightResolve?.deferred?.cancel()
        inFlightResolve = null
    }

    fun cancelPrefetchJobOnly() {
        prefetchJob?.cancel()
        prefetchJob = null
    }

    fun getOrStartResolve(
        site: Site,
        flag: Flag,
        episode: Episode,
        forceRefresh: Boolean = false,
    ): InFlightResolve {
        val existing = inFlightResolve?.takeIf {
            !forceRefresh &&
                it.siteKey == site.key &&
                it.flag == flag.flag &&
                it.episodeUrl == episode.url &&
                !it.deferred.isCancelled
        }
        if (existing != null) {
            Timber.i("复用进行中的预解析请求: site=${site.name}, flag=${flag.flag}, ep=${episode.name}")
            return existing
        }
        inFlightResolve?.deferred?.cancel()
        Timber.i("发起直链解析请求: site=${site.name}, flag=${flag.flag}, ep=${episode.name}, forceRefresh=$forceRefresh")
        val deferred = scope.async {
            repository.resolvePlay(site, flag.flag, episode.url)
        }
        return InFlightResolve(
            siteKey = site.key,
            flag = flag.flag,
            episodeUrl = episode.url,
            deferred = deferred,
        ).also {
            inFlightResolve = it
        }
    }

    suspend fun awaitResolve(request: InFlightResolve): Result {
        return try {
            request.deferred.await()
        } finally {
            if (inFlightResolve === request && request.deferred.isCompleted) {
                inFlightResolve = null
            }
        }
    }

    fun prefetchPlayUrls(site: Site, flag: Flag, episode: Episode) {
        prefetchJob?.cancel()
        val request = getOrStartResolve(site, flag, episode)
        prefetchJob = scope.launch {
            uiState.update { it.copy(isResolvingPlay = true) }
            try {
                Timber.d("预解析清晰度: site=${site.name}, flag=${flag.flag}, ep=${episode.name}")
                val result = request.deferred.await()
                if (result.needSniff) {
                    uiState.update {
                        it.copy(
                            isResolvingPlay = false,
                            playUrls = emptyList(),
                            selectedPlayUrl = null,
                        )
                    }
                    return@launch
                }
                val primaryPlayUrl = result.playUrls.firstOrNull { it.url == result.url }
                    ?: result.playUrls.firstOrNull()
                    ?: result.url.takeIf { it.isNotBlank() }?.let { PlayUrl("默认", it) }

                lastHeaders = result.header
                lastFormat = result.format

                uiState.update {
                    it.copy(
                        isResolvingPlay = false,
                        playUrls = result.playUrls,
                        selectedPlayUrl = primaryPlayUrl,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "预解析清晰度失败: site=${site.name}, flag=${flag.flag}, ep=${episode.name}")
                uiState.update { it.copy(isResolvingPlay = false) }
            } finally {
                if (inFlightResolve === request && request.deferred.isCompleted) {
                    inFlightResolve = null
                }
            }
        }
    }
}
