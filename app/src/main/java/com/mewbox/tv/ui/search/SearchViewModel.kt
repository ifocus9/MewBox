package com.mewbox.tv.ui.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiPurifyStatus
import com.mewbox.tv.bean.Site
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.catvod.SpiderRouter
import com.mewbox.tv.db.SiteDao
import com.mewbox.tv.domain.HotRankingRepository
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.ai.TitlePurificationService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SiteResultItem(
    val siteKey: String?, // null 为“全部”
    val siteName: String,
    val count: Int,
)

data class SearchUiState(
    val keyword: String = "",
    val hasSearched: Boolean = false,
    val isSearching: Boolean = false,
    val results: List<Vod> = emptyList(),
    /** 净化后的搜索结果标题映射（key = "${siteKey}_${vodId}"） */
    val purifiedTitles: Map<String, String> = emptyMap(),
    /** 当前搜索结果 AI 标题净化状态 */
    val titlePurifyStatus: AiPurifyStatus = AiPurifyStatus.Hidden,
    val history: List<String> = emptyList(),
    val selectedSiteKey: String? = null,
    val searchTargetSiteKey: String? = null,
    // 搜索结果页默认展示两列网格样式
    val isDoubleColumn: Boolean = true,
    val availableSites: List<Site> = emptyList(),
    val hotTvList: List<String> = emptyList(),
    val hotMovieList: List<String> = emptyList(),
    val hotVarietyList: List<String> = emptyList(),
)

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val repository: SiteRepository,
    private val siteDao: SiteDao,
    private val router: SpiderRouter,
    private val hotRankingRepository: HotRankingRepository,
    private val settingsRepository: SettingsRepository,
    private val titlePurificationService: TitlePurificationService,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SearchUiState(
            history = settingsRepository.searchHistory,
            hotTvList = DEFAULT_HOT_TV,
            hotMovieList = DEFAULT_HOT_MOVIE,
            hotVarietyList = DEFAULT_HOT_VARIETY,
        )
    )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _searchPaused = MutableStateFlow(false)
    private var searchJob: Job? = null
    private var purifyJob: Job? = null
    private var purifySignal: Channel<Unit>? = null
    @Volatile
    private var pendingFlushRequested: Boolean = false
    private var searchGeneration: Long = 0L
    private var latestAiConfig: AiConfig = AiConfig()
    private val pendingPurifyLock = Any()
    private val pendingPurifyItems = ArrayList<Pair<String, String>>()
    @Volatile
    private var searchFirstBatchDispatched: Boolean = false
    @Volatile
    private var searchHasCacheHit: Boolean = false
    @Volatile
    private var searchHasRemoteSuccess: Boolean = false
    @Volatile
    private var searchHasRemoteFailure: Boolean = false
    @Volatile
    private var searchLastFailureReason: String? = null

    init {
        loadAvailableSites()
        loadHotRankings()
        observeSearchHistory()
        observeAiConfig()
        val initialKeyword = savedStateHandle.get<String>("keyword")?.trim().orEmpty()
        if (initialKeyword.isNotEmpty()) {
            search(initialKeyword)
        }
    }

    private fun observeAiConfig() {
        viewModelScope.launch {
            titlePurificationService.configFlow.collect { config ->
                val prev = latestAiConfig
                latestAiConfig = config
                if (!config.searchTitlePurifyEnabled) {
                    resetPurifyQueue()
                    if (_uiState.value.purifiedTitles.isNotEmpty() || _uiState.value.titlePurifyStatus !is AiPurifyStatus.Hidden) {
                        _uiState.update {
                            it.copy(
                                purifiedTitles = emptyMap(),
                                titlePurifyStatus = AiPurifyStatus.Hidden,
                            )
                        }
                    }
                    return@collect
                }
                val configChanged = !prev.searchTitlePurifyEnabled ||
                    prev.modelFingerprint != config.modelFingerprint ||
                    prev.hasRemoteModel != config.hasRemoteModel
                val existing = _uiState.value.results
                if (configChanged && existing.isNotEmpty()) {
                    repurifyExistingResults(existing, config)
                }
            }
        }
    }

    private fun resetPurifyQueue() {
        purifyJob?.cancel()
        purifyJob = null
        purifySignal?.close()
        purifySignal = null
        pendingFlushRequested = false
        searchFirstBatchDispatched = false
        searchHasCacheHit = false
        searchHasRemoteSuccess = false
        searchHasRemoteFailure = false
        searchLastFailureReason = null
        synchronized(pendingPurifyLock) { pendingPurifyItems.clear() }
    }

    private fun repurifyExistingResults(results: List<Vod>, config: AiConfig) {
        val generation = ++searchGeneration
        resetPurifyQueue()
        val previews = LinkedHashMap<String, String>(results.size)
        val misses = mutableListOf<Pair<String, String>>()
        for (vod in results) {
            val key = "${vod.siteKey}_${vod.vodId}"
            val (preview, hit) = titlePurificationService.previewSearchTitle(vod.vodName, config)
            previews[key] = preview
            if (!hit && config.hasRemoteModel) {
                misses.add(key to vod.vodName)
            }
        }
        val initialStatus = when {
            !config.hasRemoteModel -> AiPurifyStatus.Hidden
            misses.isEmpty() -> {
                searchHasCacheHit = true
                AiPurifyStatus.Success(fromCache = true)
            }
            else -> {
                if (misses.size < results.size) {
                    searchHasCacheHit = true
                }
                AiPurifyStatus.Running
            }
        }
        _uiState.update {
            it.copy(
                purifiedTitles = previews,
                titlePurifyStatus = initialStatus,
            )
        }
        if (misses.isNotEmpty()) {
            synchronized(pendingPurifyLock) { pendingPurifyItems.addAll(misses) }
            schedulePendingPurify(generation, config, flushNow = true)
        }
    }

    /**
     * 单消费者顺序排空待净化队列：流式新结果到达或搜索结束时只发唤醒信号，
     * 绝不 cancel 正在等待模型响应的批次；使用独立 flush 标志避免被 CONFLATED 通道覆盖。
     */
    private fun schedulePendingPurify(generation: Long, config: AiConfig, flushNow: Boolean) {
        if (!config.searchTitlePurifyEnabled || !config.hasRemoteModel) return
        if (flushNow) {
            pendingFlushRequested = true
        }
        val existingSignal = purifySignal
        if (purifyJob?.isActive == true && existingSignal != null) {
            existingSignal.trySend(Unit)
            return
        }

        val signal = Channel<Unit>(Channel.CONFLATED)
        purifySignal = signal
        signal.trySend(Unit)
        purifyJob = viewModelScope.launch {
            for (ignored in signal) {
                while (true) {
                    val queueSize = synchronized(pendingPurifyLock) { pendingPurifyItems.size }
                    if (queueSize == 0) {
                        pendingFlushRequested = false
                        emitAggregatedPurifyStatus(generation)
                        break
                    }
                    val currentBatchSize = if (!searchFirstBatchDispatched) {
                        TitlePurificationService.SEARCH_FIRST_BATCH_SIZE
                    } else {
                        TitlePurificationService.SEARCH_BATCH_SIZE
                    }
                    if (!pendingFlushRequested && queueSize < currentBatchSize) {
                        delay(350L)
                        val afterDelaySize = synchronized(pendingPurifyLock) { pendingPurifyItems.size }
                        if (afterDelaySize == 0) {
                            pendingFlushRequested = false
                            emitAggregatedPurifyStatus(generation)
                            break
                        }
                    }
                    val batch = synchronized(pendingPurifyLock) {
                        if (pendingPurifyItems.isEmpty()) return@synchronized emptyList()
                        val batchSize = if (!searchFirstBatchDispatched) {
                            TitlePurificationService.SEARCH_FIRST_BATCH_SIZE
                        } else {
                            TitlePurificationService.SEARCH_BATCH_SIZE
                        }
                        val take = minOf(batchSize, pendingPurifyItems.size)
                        searchFirstBatchDispatched = true
                        ArrayList(pendingPurifyItems.subList(0, take)).also {
                            pendingPurifyItems.subList(0, take).clear()
                        }
                    }
                    if (batch.isEmpty()) break
                    if (generation == searchGeneration && latestAiConfig.searchTitlePurifyEnabled && latestAiConfig.hasRemoteModel) {
                        _uiState.update { state ->
                            if (state.titlePurifyStatus is AiPurifyStatus.Running) state else state.copy(titlePurifyStatus = AiPurifyStatus.Running)
                        }
                    }
                    val purifiedByRaw = titlePurificationService.purifySearchTitlesRemote(
                        rawTitles = batch.map { it.second },
                        config = config,
                        onStatusChange = { status ->
                            if (generation != searchGeneration) return@purifySearchTitlesRemote
                            when (status) {
                                is AiPurifyStatus.Success -> {
                                    if (status.fromCache) {
                                        searchHasCacheHit = true
                                    } else {
                                        searchHasRemoteSuccess = true
                                    }
                                    if (status.partial) {
                                        searchHasRemoteFailure = true
                                        if (!status.failureReason.isNullOrBlank()) {
                                            searchLastFailureReason = status.failureReason
                                        }
                                    }
                                }
                                is AiPurifyStatus.Fallback -> {
                                    searchHasRemoteFailure = true
                                    if (!status.reason.isNullOrBlank()) {
                                        searchLastFailureReason = status.reason
                                    }
                                }
                                AiPurifyStatus.Hidden,
                                AiPurifyStatus.Running,
                                -> Unit
                            }
                        },
                    )
                    applyPurifiedBatch(generation, batch, purifiedByRaw)
                }
            }
        }
    }

    private fun emitAggregatedPurifyStatus(generation: Long) {
        if (generation != searchGeneration || !latestAiConfig.searchTitlePurifyEnabled || !latestAiConfig.hasRemoteModel) {
            return
        }
        val anyAiResolved = searchHasCacheHit || searchHasRemoteSuccess
        val status = when {
            anyAiResolved && !searchHasRemoteFailure -> AiPurifyStatus.Success(
                fromCache = !searchHasRemoteSuccess,
                partial = false,
            )
            anyAiResolved -> AiPurifyStatus.Success(
                fromCache = !searchHasRemoteSuccess,
                partial = true,
                failureReason = searchLastFailureReason,
            )
            searchHasRemoteFailure -> AiPurifyStatus.Fallback(reason = searchLastFailureReason)
            else -> AiPurifyStatus.Hidden
        }
        _uiState.update { state ->
            if (state.titlePurifyStatus == status) state else state.copy(titlePurifyStatus = status)
        }
    }

    private fun applyPurifiedBatch(
        generation: Long,
        batch: List<Pair<String, String>>,
        purifiedByRaw: Map<String, String>,
    ) {
        if (generation != searchGeneration || !latestAiConfig.searchTitlePurifyEnabled || purifiedByRaw.isEmpty()) {
            return
        }
        _uiState.update { state ->
            val updated = state.purifiedTitles.toMutableMap()
            var changed = false
            for ((key, rawTitle) in batch) {
                val cleaned = purifiedByRaw[rawTitle] ?: continue
                if (updated[key] != cleaned) {
                    updated[key] = cleaned
                    changed = true
                }
            }
            if (changed) state.copy(purifiedTitles = updated) else state
        }
    }

    private fun observeSearchHistory() {
        viewModelScope.launch {
            settingsRepository.searchHistoryFlow.collect { historyList ->
                _uiState.update { it.copy(history = historyList) }
            }
        }
    }

    private fun loadAvailableSites() {
        viewModelScope.launch(Dispatchers.IO) {
            siteDao.observeAll().collect { all ->
                val available = all.filter { it.enabled && !it.hide && router.isSupported(it) }
                _uiState.update { it.copy(availableSites = available) }
            }
        }
    }

    private fun loadHotRankings() {
        viewModelScope.launch {
            val rankings = hotRankingRepository.getHotRankings()
            _uiState.update {
                it.copy(
                    hotTvList = if (rankings.tvList.isNotEmpty()) rankings.tvList else DEFAULT_HOT_TV,
                    hotMovieList = if (rankings.movieList.isNotEmpty()) rankings.movieList else DEFAULT_HOT_MOVIE,
                    hotVarietyList = if (rankings.varietyList.isNotEmpty()) rankings.varietyList else DEFAULT_HOT_VARIETY,
                )
            }
        }
    }

    fun onKeywordChange(newKeyword: String) {
        _uiState.update { it.copy(keyword = newKeyword) }
    }

    fun pauseSearch() {
        _searchPaused.value = true
    }

    fun resumeSearch() {
        _searchPaused.value = false
    }

    fun exitSearchResult() {
        _searchPaused.value = false
        searchJob?.cancel()
        resetPurifyQueue()
        _uiState.update {
            it.copy(
                hasSearched = false,
                isSearching = false,
                titlePurifyStatus = AiPurifyStatus.Hidden,
            )
        }
    }

    fun toggleColumn() {
        _uiState.update { it.copy(isDoubleColumn = !it.isDoubleColumn) }
    }

    fun selectSite(siteKey: String?) {
        _uiState.update { it.copy(selectedSiteKey = siteKey) }
    }

    fun setSearchTargetSite(siteKey: String?) {
        _uiState.update { it.copy(searchTargetSiteKey = siteKey) }
    }

    /** 处理配置/网页动作类条目（跳过海报详情页直接执行） */
    fun handleAction(vod: Vod) {
        val siteKey = vod.siteKey
        val action = vod.effectiveAction
        viewModelScope.launch {
            val site = repository.getSite(siteKey)
            if (site != null) {
                repository.action(site, action)
            }
        }
    }

    /** 手动切换单个站点的可搜索状态（对齐 MewPlayer onSearchClick：可搜索源在 1 和 2 之间切换，searchable=0 则不切换） */
    fun toggleSiteSearchable(site: Site) {
        if (!site.isSearchSupport) return
        viewModelScope.launch(Dispatchers.IO) {
            val next = if (site.searchable == 1) 2 else 1
            val updated = site.copy(searchable = next)
            siteDao.update(updated)
        }
    }

    fun search(keywordToSearch: String = _uiState.value.keyword, siteKey: String? = _uiState.value.searchTargetSiteKey) {
        val kw = keywordToSearch.trim()
        if (kw.isEmpty()) return

        // 加入搜索历史并持久化至 DataStore（对齐 FongMi Setting.putKeyword）
        viewModelScope.launch {
            settingsRepository.addSearchHistory(kw)
        }

        // 立即同步更新内存 UI 状态（去重前置，保留最多 20 条）
        val generation = ++searchGeneration
        resetPurifyQueue()

        _uiState.update { state ->
            val newHistory = (listOf(kw) + state.history.filter { it != kw }).take(20)
            state.copy(
                keyword = kw,
                hasSearched = true,
                isSearching = true,
                results = emptyList(),
                purifiedTitles = emptyMap(),
                titlePurifyStatus = AiPurifyStatus.Hidden,
                selectedSiteKey = null,
                searchTargetSiteKey = siteKey,
                history = newHistory,
            )
        }

        _searchPaused.value = false
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val seenKeys = HashSet<String>()
            repository.searchAll(kw, siteKey, _searchPaused.asStateFlow()).collect { newVods ->
                val uniqueVods = ArrayList<Vod>(newVods.size)
                for (vod in newVods) {
                    val key = "${vod.siteKey}_${vod.vodId}"
                    if (seenKeys.add(key)) {
                        uniqueVods.add(vod)
                    }
                }
                if (uniqueVods.isNotEmpty()) {
                    val aiConfig = latestAiConfig
                    if (aiConfig.searchTitlePurifyEnabled) {
                        val previewBatch = LinkedHashMap<String, String>(uniqueVods.size)
                        val remoteMisses = mutableListOf<Pair<String, String>>()
                        for (vod in uniqueVods) {
                            val key = "${vod.siteKey}_${vod.vodId}"
                            val (preview, hit) = titlePurificationService.previewSearchTitle(vod.vodName, aiConfig)
                            previewBatch[key] = preview
                            if (!hit && aiConfig.hasRemoteModel) {
                                remoteMisses.add(key to vod.vodName)
                            }
                        }
                        if (aiConfig.hasRemoteModel && remoteMisses.size < uniqueVods.size) {
                            searchHasCacheHit = true
                        }
                        val statusUpdate = when {
                            !aiConfig.hasRemoteModel -> AiPurifyStatus.Hidden
                            remoteMisses.isNotEmpty() -> AiPurifyStatus.Running
                            purifyJob?.isActive != true &&
                                synchronized(pendingPurifyLock) { pendingPurifyItems.isEmpty() } &&
                                searchHasCacheHit &&
                                !searchHasRemoteSuccess &&
                                !searchHasRemoteFailure -> AiPurifyStatus.Success(fromCache = true)
                            else -> null
                        }
                        _uiState.update { state ->
                            state.copy(
                                results = state.results + uniqueVods,
                                purifiedTitles = state.purifiedTitles + previewBatch,
                                titlePurifyStatus = statusUpdate ?: state.titlePurifyStatus,
                            )
                        }
                        if (remoteMisses.isNotEmpty()) {
                            val shouldFlushNow = synchronized(pendingPurifyLock) {
                                pendingPurifyItems.addAll(remoteMisses)
                                val flushThreshold = if (!searchFirstBatchDispatched) {
                                    TitlePurificationService.SEARCH_FIRST_BATCH_SIZE
                                } else {
                                    TitlePurificationService.SEARCH_BATCH_SIZE
                                }
                                pendingPurifyItems.size >= flushThreshold
                            }
                            schedulePendingPurify(generation, aiConfig, flushNow = shouldFlushNow)
                        }
                    } else {
                        _uiState.update { state ->
                            state.copy(results = state.results + uniqueVods)
                        }
                    }
                }
            }
            _uiState.update { it.copy(isSearching = false) }
            val aiConfig = latestAiConfig
            val hasPending = synchronized(pendingPurifyLock) { pendingPurifyItems.isNotEmpty() }
            if (hasPending && aiConfig.searchTitlePurifyEnabled && aiConfig.hasRemoteModel) {
                schedulePendingPurify(generation, aiConfig, flushNow = true)
            }
        }
    }

    fun clearHistory() {
        _uiState.update { it.copy(history = emptyList()) }
        viewModelScope.launch {
            settingsRepository.clearSearchHistory()
        }
    }

    fun deleteHistoryItem(item: String) {
        _uiState.update { state -> state.copy(history = state.history.filter { it != item }) }
        viewModelScope.launch {
            settingsRepository.deleteSearchHistory(item)
        }
    }

    companion object {
        val DEFAULT_HOT_TV = listOf("繁花", "庆余年第二季", "玫瑰的故事", "狂飙", "漫长的季节", "追风者", "三体", "莲花楼", "与凤行", "边水往事")
        val DEFAULT_HOT_MOVIE = listOf("抓娃娃", "热辣滚烫", "飞驰人生2", "周处除三害", "第二十条", "默杀", "异形：夺命舰", "封神第一部", "流浪地球2", "孤注一掷")
        val DEFAULT_HOT_VARIETY = listOf("歌手2024", "脱口秀和Ta的朋友们", "喜剧之王单口季", "披荆斩棘第四季", "乘风2024", "奔跑吧", "极限挑战", "密室大逃脱", "种地吧", "大侦探")
    }
}
