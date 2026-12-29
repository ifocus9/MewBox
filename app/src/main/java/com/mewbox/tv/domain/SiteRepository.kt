package com.mewbox.tv.domain

import android.content.Context
import com.mewbox.tv.api.cache.HomeSnapshot
import com.mewbox.tv.api.cache.HomeSnapshotStore
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.api.net.InternalWebNavigator
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.History
import com.mewbox.tv.bean.HistoryRebinder
import com.mewbox.tv.bean.Result
import com.mewbox.tv.bean.Site
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.TrackPreference
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.catvod.SpiderRouter
import com.mewbox.tv.db.ConfigDao
import com.mewbox.tv.db.HistoryDao
import com.mewbox.tv.db.SiteDao
import com.mewbox.tv.db.SyncTombstoneDao
import com.mewbox.tv.db.TrackDao
import com.mewbox.tv.domain.sync.SyncCoordinator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SiteRepository @Inject constructor(
    private val siteDao: SiteDao,
    private val configDao: ConfigDao,
    private val historyDao: HistoryDao,
    private val trackDao: TrackDao,
    private val settingsRepository: SettingsRepository,
    private val vodConfig: VodConfig,
    private val router: SpiderRouter,
    private val webHomeInlineStore: WebHomeInlineStore,
    @ApplicationContext private val context: Context,
    private val syncTombstoneDao: SyncTombstoneDao?,
    private val webDavConfigRepository: WebDavConfigRepository?,
    private val syncCoordinator: SyncCoordinator?,
    private val webNavigator: InternalWebNavigator = InternalWebNavigator.NoOp,
    private val resultCache: SpiderResultCache = SpiderResultCache(),
    private val homeSnapshotStore: HomeSnapshotStore? = null,
) {
    constructor(
        siteDao: SiteDao,
        configDao: ConfigDao,
        historyDao: HistoryDao,
        trackDao: TrackDao,
        settingsRepository: SettingsRepository,
        vodConfig: VodConfig,
        router: SpiderRouter,
        webHomeInlineStore: WebHomeInlineStore,
        context: Context,
    ) : this(
        siteDao = siteDao,
        configDao = configDao,
        historyDao = historyDao,
        trackDao = trackDao,
        settingsRepository = settingsRepository,
        vodConfig = vodConfig,
        router = router,
        webHomeInlineStore = webHomeInlineStore,
        context = context,
        syncTombstoneDao = null,
        webDavConfigRepository = null,
        syncCoordinator = null,
        webNavigator = InternalWebNavigator.NoOp,
        resultCache = SpiderResultCache(),
        homeSnapshotStore = null,
    )
    companion object {
        const val PUSH_KEY = VodConfig.PUSH_KEY
        internal const val DETAIL_EMPTY_RETRY_MAX_ELAPSED_MS = 3_000L
        internal const val DETAIL_ERROR_RETRY_MAX_ELAPSED_MS = 10_000L

        private val FALLBACK_PUSH_SITE = Site(
            key = PUSH_KEY,
            name = "推送",
            type = 3,
            api = "node:/spider/push_agent/3",
            searchable = 0,
            quickSearch = false,
            changeable = false,
        )

        /**
         * 判断详情结果是否包含可播放剧集或可执行动作：
         * 部分 Node 爬虫在登录态/网络瞬态异常时会返回占位空对象（如 `vod_play_from="无", vod_play_url=""`），
         * 虽然 `list` 非空但无任何有效剧集，短耗时返回时应纳入重试。
         */
        internal fun hasPlayableDetail(result: Result): Boolean {
            return result.list.any { it.playFlags.isNotEmpty() || it.action.isNotEmpty() }
        }

        /**
         * 仅在 Node/T4 源“短耗时瞬时返回空”时重试（例如后台切换唤醒间隙）；
         * 若单次详情请求已耗时较久仍为空，说明远端站点已超时或无数据，避免重复阻塞数十秒。
         */
        internal fun shouldRetryEmptyDetail(
            site: Site,
            elapsedMs: Long,
            attempt: Int,
            maxAttempts: Int,
        ): Boolean {
            if (attempt >= maxAttempts) return false
            val isRuntimeSite = site.type == 3 || site.api.startsWith("node:") || site.type == 4
            return isRuntimeSite && elapsedMs < DETAIL_EMPTY_RETRY_MAX_ELAPSED_MS
        }

        internal fun shouldRetryDetailError(
            elapsedMs: Long,
            attempt: Int,
            maxAttempts: Int,
        ): Boolean {
            return attempt < maxAttempts && elapsedMs < DETAIL_ERROR_RETRY_MAX_ELAPSED_MS
        }

        internal fun formatDetailError(error: Exception): String {
            var current: Throwable? = error
            while (current != null) {
                if (current is SocketTimeoutException) {
                    return "获取影片详情超时，请稍后重试"
                }
                current = current.cause
            }
            return "网络异常，获取影片详情失败"
        }
    }

    /** 监听当前默认首页站点 */
    fun observeHomeSite(): Flow<Site?> =
        vodConfig.observeSites().map { sites ->
            sites.firstOrNull { it.isHome && it.enabled && !it.hide && router.isSupported(it) }
                ?: sites.firstOrNull { it.enabled && !it.hide && router.isSupported(it) }
        }.distinctUntilChanged()

    suspend fun getSite(key: String): Site? = withContext(Dispatchers.IO) {
        if (key == WebHomeInlineStore.KEY) {
            return@withContext webHomeInlineStore.getSite()
        }
        val sites = siteDao.getAll()
        sites.firstOrNull { it.key == key }?.let { return@withContext it }
        if (key == PUSH_KEY) {
            sites.firstOrNull { VodConfig.isPushSite(it) }?.let { return@withContext it }
        }

        // 若当前处于 HTML 网页源且本地站点表尚未拉取或缺少 push_agent，尝试静默恢复底层 Node.js/点播站点
        vodConfig.ensurePushBackendReady()
        val refreshed = siteDao.getAll()
        refreshed.firstOrNull { it.key == key }?.let { return@withContext it }
        if (key == PUSH_KEY) {
            refreshed.firstOrNull { VodConfig.isPushSite(it) }?.let { return@withContext it }
            if (vodConfig.hasPushRuntimeAvailable() && router.isSupported(FALLBACK_PUSH_SITE)) {
                return@withContext FALLBACK_PUSH_SITE
            }
        }
        null
    }

    suspend fun action(site: Site, action: String): Result = withContext(Dispatchers.IO) {
        try {
            val result = router.spider(site).action(action)
            result.web?.let { webOptions ->
                if (webOptions.isValid()) {
                    webNavigator.open(webOptions)
                }
            }
            result
        } catch (e: Exception) {
            Timber.e(e, "执行站点 Action 失败: ${site.name}, action=$action")
            Result()
        }
    }

    fun clearResultCache() = resultCache.invalidateAll()

    fun invalidateSiteCache(siteKey: String) = resultCache.invalidateSite(siteKey)

    suspend fun loadHomeSnapshot(configUrl: String, siteKey: String): HomeSnapshot? =
        withContext(Dispatchers.IO) { homeSnapshotStore?.load(configUrl, siteKey) }

    suspend fun saveHomeSnapshot(snapshot: HomeSnapshot) =
        withContext(Dispatchers.IO) { homeSnapshotStore?.save(snapshot) }

    suspend fun clearHomeSnapshots() =
        withContext(Dispatchers.IO) { homeSnapshotStore?.clear() }

    /** 预热共享运行时站点的 /init 初始化，避免首屏请求时再串行等待首次初始化 */
    suspend fun warmupSite(site: Site) = withContext(Dispatchers.IO) {
        if (!router.isRuntimeShared(site)) return@withContext
        runCatching {
            router.spider(site).init(site.ext)
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Timber.d(e, "站点预热失败(忽略): %s", site.name)
        }
    }

    suspend fun getHomeContent(site: Site, forceRefresh: Boolean = false): Result = withContext(Dispatchers.IO) {
        try {
            resultCache.getOrFetch(
                key = SpiderResultCache.homeKey(site.key),
                ttlMs = SpiderResultCache.HOME_TTL_MS,
                forceRefresh = forceRefresh,
                shouldCache = { it.classes.isNotEmpty() || it.list.isNotEmpty() },
            ) {
                router.spider(site).homeContent()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "获取首页失败: ${site.name}")
            Result()
        }
    }

    suspend fun getCategoryContent(
        site: Site,
        tid: String,
        pg: Int,
        extend: Map<String, String> = emptyMap(),
        forceRefresh: Boolean = false,
    ): Result = withContext(Dispatchers.IO) {
        try {
            if (pg == 1) {
                resultCache.getOrFetch(
                    key = SpiderResultCache.categoryKey(site.key, tid, extend),
                    ttlMs = SpiderResultCache.CATEGORY_TTL_MS,
                    forceRefresh = forceRefresh,
                    shouldCache = { it.list.isNotEmpty() },
                ) {
                    router.spider(site).categoryContent(
                        tid = tid,
                        pg = pg.toString(),
                        filter = true,
                        extend = extend,
                    )
                }
            } else {
                router.spider(site).categoryContent(
                    tid = tid,
                    pg = pg.toString(),
                    filter = true,
                    extend = extend,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "获取分类失败: ${site.name}, tid=$tid, pg=$pg")
            Result()
        }
    }

    suspend fun getDetailContent(
        site: Site,
        vodId: String,
        forceRefresh: Boolean = false,
    ): Result = withContext(Dispatchers.IO) {
        if (site.key == WebHomeInlineStore.KEY) {
            return@withContext webHomeInlineStore.getDetailContent(vodId)
        }
        resultCache.getOrFetch(
            key = SpiderResultCache.detailKey(site.key, vodId),
            ttlMs = SpiderResultCache.DETAIL_TTL_MS,
            forceRefresh = forceRefresh,
            shouldCache = { hasPlayableDetail(it) },
        ) {
            fetchDetailWithRetry(site, vodId)
        }
    }

    private suspend fun fetchDetailWithRetry(site: Site, vodId: String): Result {
        var lastError: Exception? = null
        val maxAttempts = 3
        for (attempt in 1..maxAttempts) {
            val startedAtMs = System.currentTimeMillis()
            try {
                val result = router.spider(site).detailContent(listOf(vodId))
                val elapsedMs = System.currentTimeMillis() - startedAtMs
                if (hasPlayableDetail(result) || !shouldRetryEmptyDetail(site, elapsedMs, attempt, maxAttempts)) {
                    return result
                }
                delay(500L * attempt)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val elapsedMs = System.currentTimeMillis() - startedAtMs
                lastError = e
                Timber.w(e, "获取详情异常 (尝试 $attempt/$maxAttempts): ${site.name}, vodId=$vodId")
                if (!shouldRetryDetailError(elapsedMs, attempt, maxAttempts)) {
                    break
                }
                delay(500L * attempt)
            }
        }
        if (lastError != null) {
            Timber.e(lastError, "获取详情最终失败: ${site.name}, vodId=$vodId")
            return Result(msg = formatDetailError(lastError))
        }
        return Result()
    }

    /**
     * 解析播放直链
     */
    suspend fun resolvePlay(site: Site, flag: String, playUrl: String): Result = withContext(Dispatchers.IO) {
        if (site.key == WebHomeInlineStore.KEY) {
            return@withContext webHomeInlineStore.resolvePlay(flag, playUrl)
        }
        var lastError: Exception? = null
        val maxAttempts = 2
        for (attempt in 1..maxAttempts) {
            try {
                return@withContext router.spider(site).playerContent(flag = flag, id = playUrl)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                lastError = e
                Timber.w(e, "解析播放地址异常 (尝试 $attempt/$maxAttempts): site=${site.name}, flag=$flag, url=$playUrl")
                if (attempt < maxAttempts) {
                    delay(600L)
                }
            }
        }
        if (lastError != null) {
            Timber.e(lastError, "解析播放地址最终失败: site=${site.name}, flag=$flag, url=$playUrl")
        }
        Result()
    }

    /**
     * 多源并发流式搜索：
     * 1. 筛选出所有 enabled && searchable 且 router.isSupported 的站点
     * 2. 优先调度支持快搜与网盘站点（如 [盘] 标记），确保首屏结果毫秒级呈现（秒出结果）
     * 3. 提升并发许可（HTTP 24 / 共享运行时 16），避免多源排队
     * 4. 单源超时对齐 FongMi 30 秒（TIMEOUT_SEARCH = 30_000L），确保网盘与耗时源完整搜出，不丢结果
     */
    fun searchAll(
        keyword: String,
        targetSiteKey: String? = null,
        pausedFlow: StateFlow<Boolean>? = null,
    ): Flow<List<Vod>> = channelFlow {
        if (keyword.isBlank()) return@channelFlow
        val sites = siteDao.getAll().filter {
            it.enabled && !it.hide && router.isSupported(it) &&
                if (targetSiteKey.isNullOrEmpty()) it.isSearchable else it.key == targetSiteKey
        }
        if (sites.isEmpty()) return@channelFlow

        // 优先调度支持快搜或标记为秒播的站点，确保首屏结果毫秒级呈现
        val sortedSites = sites.sortedWith(
             compareByDescending<Site> { it.name.contains("盘") } // 盘源（带 [盘]、网盘）拥有绝对第一优先级
                .thenByDescending { it.quickSearch }
                .thenBy { it.priority }
        )

        val httpPermit = Semaphore(24)
        val sharedPermit = Semaphore(8)
        withContext(Dispatchers.IO) {
            sortedSites.map { site ->
                async {
                    pausedFlow?.first { !it }
                    val permit = if (router.isRuntimeShared(site)) sharedPermit else httpPermit
                    permit.withPermit {
                        pausedFlow?.first { !it }
                        try {
                            val result = withTimeoutOrNull(30_000L) {
                                router.spider(site).searchContent(keyword = keyword, quick = false, pg = "1")
                            }
                            if (result != null && result.list.isNotEmpty()) {
                                send(result.list)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w(e, "站点搜索失败: ${site.name}")
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * 针对指定片名的快速检索（换源 / 豆瓣跨源推荐播放）：
     * 1. 筛选 enabled && changeable && router.isSupported 的源
     * 2. quick = true 进行轻量快搜，按引擎类型分组限流（HTTP 16 / 共享运行时 8）
     * 3. 单源超时提升至 15 秒，流式 emit 检索结果
     */
    fun quickSearch(vodName: String): Flow<Vod> = channelFlow {
        val cleanTarget = vodName.trim()
        if (cleanTarget.isBlank()) return@channelFlow
        val sites = siteDao.getAll().filter { it.enabled && it.changeable && !it.hide && router.isSupported(it) && it.quickSearch && it.isSearchable }
        if (sites.isEmpty()) return@channelFlow

        val httpPermit = Semaphore(16)
        val sharedPermit = Semaphore(8)
        withContext(Dispatchers.IO) {
            sites.map { site ->
                async {
                    val permit = if (router.isRuntimeShared(site)) sharedPermit else httpPermit
                    permit.withPermit {
                        try {
                            val result = withTimeoutOrNull(15_000L) {
                                router.spider(site).searchContent(keyword = cleanTarget, quick = true, pg = "1")
                            }
                            result?.list?.forEach { vod ->
                                send(vod)
                            }
                        } catch (e: Exception) {
                            Timber.w(e, "快搜换源失败: ${site.name}")
                        }
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun getActiveConfigId(): String = withContext(Dispatchers.IO) {
        val cached = settingsRepository.currentConfigId
        if (cached.isNotBlank()) return@withContext cached
        val activeUrl = settingsRepository.currentConfigUrl.ifBlank {
            settingsRepository.configUrlFlow.first()
        }
        val config = if (activeUrl.isNotBlank()) configDao.find(activeUrl) else configDao.latest()
        val id = config?.id.orEmpty()
        if (id.isNotBlank()) {
            settingsRepository.setConfigId(id)
        }
        id
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeHistories(configId: String? = null, configUrl: String? = null): Flow<List<History>> =
        when {
            !configId.isNullOrBlank() -> historyDao.observeByConfig(configId)
            !configUrl.isNullOrBlank() -> configDao.observeByUrl(configUrl).flatMapLatest { config ->
                val id = config?.id.orEmpty()
                if (id.isNotBlank()) historyDao.observeByConfig(id) else flowOf(emptyList())
            }
            else -> historyDao.observeAll()
        }

    suspend fun getHistory(siteKey: String, vodId: String, configId: String = ""): History? = withContext(Dispatchers.IO) {
        if (siteKey == WebHomeInlineStore.KEY) {
            webHomeInlineStore.consumeInitialHistory(vodId)?.let { return@withContext it }
        }
        val targetConfigId = configId.ifBlank { getActiveConfigId() }
        if (targetConfigId.isNotBlank()) {
            historyDao.get(History.key(siteKey, vodId, targetConfigId))
                ?: historyDao.find(targetConfigId, siteKey, vodId)
                ?: historyDao.get(History.key(siteKey, vodId))
        } else {
            historyDao.get(History.key(siteKey, vodId))
        }
    }

    suspend fun saveHistory(history: History) = withContext(Dispatchers.IO) {
        val finalConfigId = history.configId.ifBlank { getActiveConfigId() }
        val finalConfigUrl = history.configUrl.ifBlank {
            settingsRepository.currentConfigUrl.ifBlank {
                settingsRepository.configUrlFlow.first()
            }
        }
        val finalConfigName = when {
            history.configName.isNotBlank() -> history.configName
            finalConfigId.isNotBlank() -> configDao.findById(finalConfigId)?.desc.orEmpty()
            finalConfigUrl.isNotBlank() -> configDao.find(finalConfigUrl)?.desc.orEmpty()
            else -> ""
        }
        val finalKey = if (history.key.isBlank() || history.key == History.key(history.siteKey, history.vodId)) {
            History.key(history.siteKey, history.vodId, finalConfigId)
        } else {
            history.key
        }
        val toSave = history.copy(
            key = finalKey,
            configId = finalConfigId,
            configUrl = finalConfigUrl,
            configName = finalConfigName,
        )
        historyDao.upsert(toSave)
        webDavConfigRepository?.markBackupDirty()
    }

    suspend fun deleteHistory(key: String) = withContext(Dispatchers.IO) {
        val existing = historyDao.get(key)
        historyDao.delete(key)
        trackDao.deleteByKey(key)
        if (existing != null) {
            syncTombstoneDao?.upsert(
                SyncTombstoneEntity(
                    entityType = SyncTombstoneEntity.TYPE_HISTORY,
                    syncKey = SyncKeys.historySyncKey(existing.configUrl, existing.siteKey, existing.vodId),
                    deletedAt = System.currentTimeMillis(),
                ),
            )
            webDavConfigRepository?.markBackupDirty()
            syncCoordinator?.scheduleDebouncedSync(includeBackup = true)
        }
    }

    suspend fun clearHistories(configId: String? = null) = withContext(Dispatchers.IO) {
        val targets = if (configId.isNullOrBlank()) {
            historyDao.getAll()
        } else {
            historyDao.getByConfig(configId)
        }
        if (configId.isNullOrBlank()) {
            historyDao.clear()
            trackDao.clear()
        } else {
            historyDao.clearWithTracksByConfig(configId)
        }
        if (targets.isNotEmpty()) {
            val nowMs = System.currentTimeMillis()
            val tombstones = targets.map { h ->
                SyncTombstoneEntity(
                    entityType = SyncTombstoneEntity.TYPE_HISTORY,
                    syncKey = SyncKeys.historySyncKey(h.configUrl, h.siteKey, h.vodId),
                    deletedAt = nowMs,
                )
            }
            syncTombstoneDao?.upsertAll(tombstones)
            webDavConfigRepository?.markBackupDirty()
            syncCoordinator?.scheduleDebouncedSync(includeBackup = true)
        }
    }

    suspend fun getTrackPreferences(historyKey: String): List<TrackPreference> = withContext(Dispatchers.IO) {
        if (historyKey.isBlank()) emptyList() else trackDao.findByKey(historyKey)
    }

    suspend fun saveTrackPreference(preference: TrackPreference) = withContext(Dispatchers.IO) {
        if (preference.key.isNotBlank()) {
            trackDao.upsert(preference)
            webDavConfigRepository?.markBackupDirty()
            syncCoordinator?.scheduleDebouncedSync(includeBackup = true)
        }
    }

    suspend fun removeTrackPreference(historyKey: String, type: Int) = withContext(Dispatchers.IO) {
        if (historyKey.isNotBlank()) {
            trackDao.delete(historyKey, type)
            webDavConfigRepository?.markBackupDirty()
            syncCoordinator?.scheduleDebouncedSync(includeBackup = true)
        }
    }

    suspend fun rebindHistoriesForConfig(config: Config) = withContext(Dispatchers.IO) {
        val plan = HistoryRebinder.planForConfig(
            config = config,
            allHistories = historyDao.getAll(),
            allTracks = trackDao.getAll(),
        )
        if (plan.isEmpty) return@withContext
        if (plan.deleteTrackKeys.isNotEmpty()) trackDao.deleteByKeys(plan.deleteTrackKeys)
        if (plan.deleteHistoryKeys.isNotEmpty()) historyDao.deleteByKeys(plan.deleteHistoryKeys)
        if (plan.upsertHistories.isNotEmpty()) historyDao.upsertAll(plan.upsertHistories)
        if (plan.upsertTracks.isNotEmpty()) trackDao.upsertAll(plan.upsertTracks)
    }

    suspend fun copyHistoryAndPreferences(
        fromKey: String,
        toKey: String,
        newSite: Site,
        newVod: Vod,
    ) = withContext(Dispatchers.IO) {
        if (fromKey.isBlank() || toKey.isBlank() || fromKey == toKey) return@withContext
        val existing = historyDao.get(fromKey)
        if (existing != null) {
            val targetExisting = historyDao.get(toKey)
            if (targetExisting == null) {
                val copiedHistory = existing.copy(
                    key = toKey,
                    siteKey = newSite.key,
                    siteName = newSite.name,
                    vodId = newVod.vodId,
                    vodName = newVod.vodName,
                    vodPic = newVod.vodPic.ifBlank { existing.vodPic },
                    updatedAt = System.currentTimeMillis(),
                )
                historyDao.upsert(copiedHistory)
            }
        }
        val existingPrefs = trackDao.findByKey(fromKey)
        for (pref in existingPrefs) {
            trackDao.upsert(pref.copy(key = toKey, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun getConfigDesc(url: String): String = withContext(Dispatchers.IO) {
        if (url.isBlank()) "" else (configDao.find(url)?.desc ?: url)
    }
}
