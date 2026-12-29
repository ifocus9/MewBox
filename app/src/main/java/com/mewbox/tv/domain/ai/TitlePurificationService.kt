package com.mewbox.tv.domain.ai

import com.mewbox.tv.api.ai.AiClient
import com.mewbox.tv.api.ai.AiConfigRepository
import com.mewbox.tv.api.ai.AiPurifyCache
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.util.EpisodeTitleCompact
import com.mewbox.tv.util.SearchTitlePurifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 标题与分集名净化领域编排服务。
 *
 * 统一调度「缓存命中 → 本地规则即时展示 → 全局串行节流调用大模型 → 写缓存与失败降级」。
 */
@Singleton
class TitlePurificationService internal constructor(
    private val configRepository: AiConfigRepository,
    private val aiClient: AiClient,
    private val cache: AiPurifyCache,
    private val minRequestIntervalMs: Long,
    private val nowMs: () -> Long,
    private val sleepMs: suspend (Long) -> Unit,
) {
    @Inject
    constructor(
        configRepository: AiConfigRepository,
        aiClient: AiClient,
        cache: AiPurifyCache,
    ) : this(
        configRepository = configRepository,
        aiClient = aiClient,
        cache = cache,
        minRequestIntervalMs = MIN_REQUEST_INTERVAL_MS,
        nowMs = System::currentTimeMillis,
        sleepMs = { delay(it) },
    )

    /** 全局串行锁：跨详情页与搜索页严格维持并发 = 1，防止突发请求撞限流 */
    private val requestMutex = Mutex()
    private var lastRequestStartMs: Long = 0L

    val configFlow: Flow<AiConfig>
        get() = configRepository.configFlow

    suspend fun getConfig(): AiConfig = configRepository.getConfig()

    suspend fun setEpisodePurifyEnabled(enabled: Boolean) {
        configRepository.setEpisodePurifyEnabled(enabled)
    }

    suspend fun getCacheCount(): Int = withContext(Dispatchers.IO) {
        cache.entryCount()
    }

    suspend fun clearCache(): Int = withContext(Dispatchers.IO) {
        cache.clear()
    }

    /**
     * 同步生成详情页分集预览名称。
     * @return Pair(展示名称列表, 是否完全命中远程模型缓存或无需远程请求)
     */
    fun previewEpisodes(
        rawNames: List<String>,
        config: AiConfig,
    ): Pair<List<String>, Boolean> {
        if (rawNames.isEmpty() || !config.episodePurifyEnabled) {
            return rawNames to true
        }
        if (config.hasRemoteModel) {
            cache.getEpisodeBatch(config.modelFingerprint, config.keepResourceSize, rawNames)
                ?.let { return it to true }
        }
        val local = EpisodeTitleCompact.compactForDisplay(rawNames, keepSize = config.keepResourceSize)
        return local to !config.hasRemoteModel
    }

    /**
     * 后台批量调用大模型净化详情页分集名，分片完成后通过 [onPartialUpdate] 增量回填。
     * 超过 [maxRemoteBatches] 的未缓存分片保留本地规则结果；遇 HTTP 429 立即中止本轮后续分片。
     */
    suspend fun purifyEpisodesRemote(
        vodName: String,
        flagName: String,
        rawNames: List<String>,
        config: AiConfig,
        maxRemoteBatches: Int = MAX_REMOTE_EPISODE_BATCHES,
        onPartialUpdate: (List<String>) -> Unit = {},
    ): List<String> = withContext(Dispatchers.IO) {
        if (rawNames.isEmpty() || !config.episodePurifyEnabled) return@withContext rawNames
        val localFallback = EpisodeTitleCompact.compactForDisplay(rawNames, keepSize = config.keepResourceSize)
        if (!config.hasRemoteModel) return@withContext localFallback

        val fingerprint = config.modelFingerprint
        val keepSize = config.keepResourceSize
        cache.getEpisodeBatch(fingerprint, keepSize, rawNames)?.let { cached ->
            onPartialUpdate(cached)
            return@withContext cached
        }

        val merged = localFallback.toMutableList()
        var allChunksResolved = true
        var remoteCalls = 0
        var rateLimited = false
        var start = 0
        while (start < rawNames.size) {
            val end = minOf(start + EPISODE_BATCH_SIZE, rawNames.size)
            val chunk = rawNames.subList(start, end)
            val chunkCached = cache.getEpisodeBatch(fingerprint, keepSize, chunk)
            if (chunkCached != null) {
                for (i in chunkCached.indices) {
                    merged[start + i] = chunkCached[i].ifBlank { localFallback[start + i] }
                }
                onPartialUpdate(merged.toList())
                start = end
                continue
            }

            if (rateLimited || remoteCalls >= maxRemoteBatches) {
                allChunksResolved = false
                start = end
                continue
            }

            remoteCalls++
            try {
                val result = runThrottled {
                    aiClient.purifyEpisodes(
                        config = config,
                        vodName = vodName,
                        flagName = flagName,
                        rawNames = chunk,
                        keepSize = keepSize,
                    )
                }
                result.fold(
                    onSuccess = { purifiedChunk ->
                        val sanitized = purifiedChunk.mapIndexed { idx, value ->
                            value.ifBlank { localFallback[start + idx] }
                        }
                        for (i in sanitized.indices) {
                            merged[start + i] = sanitized[i]
                        }
                        cache.putEpisodeBatch(fingerprint, keepSize, chunk, sanitized)
                        onPartialUpdate(merged.toList())
                    },
                    onFailure = { err ->
                        allChunksResolved = false
                        if (isRateLimitError(err)) {
                            rateLimited = true
                            Timber.w(err, "AI 集名净化触发限流(429)，中止本轮后续分片: range=%d..%d", start, end)
                        } else {
                            Timber.w(err, "AI 集名净化失败，回退本地规则: range=%d..%d", start, end)
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
            start = end
        }

        val finalList = merged.toList()
        if (allChunksResolved && rawNames.size > EPISODE_BATCH_SIZE) {
            cache.putEpisodeBatch(fingerprint, keepSize, rawNames, finalList)
        }
        finalList
    }

    /**
     * 同步生成单条搜索结果标题预览。
     * @return Pair(展示标题, 是否已命中远程缓存或无需远程请求)
     */
    fun previewSearchTitle(
        rawTitle: String,
        config: AiConfig,
    ): Pair<String, Boolean> {
        if (rawTitle.isBlank() || !config.searchTitlePurifyEnabled) {
            return rawTitle to true
        }
        if (config.hasRemoteModel) {
            cache.getSearchTitle(config.modelFingerprint, rawTitle)
                ?.let { return it to true }
        }
        return SearchTitlePurifier.purifyLocal(rawTitle) to !config.hasRemoteModel
    }

    /**
     * 批量调用大模型净化搜索结果标题（自动去重、复用缓存、分片调用并写回缓存）。
     */
    suspend fun purifySearchTitlesRemote(
        rawTitles: List<String>,
        config: AiConfig,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (rawTitles.isEmpty() || !config.searchTitlePurifyEnabled) return@withContext emptyMap()
        val uniqueTitles = rawTitles.filter { it.isNotBlank() }.distinct()
        if (uniqueTitles.isEmpty()) return@withContext emptyMap()

        if (!config.hasRemoteModel) {
            return@withContext uniqueTitles.associateWith { SearchTitlePurifier.purifyLocal(it) }
        }

        val fingerprint = config.modelFingerprint
        val resultMap = LinkedHashMap<String, String>(uniqueTitles.size)
        val misses = mutableListOf<String>()

        for (title in uniqueTitles) {
            val cached = cache.getSearchTitle(fingerprint, title)
            if (cached != null) {
                resultMap[title] = cached
            } else {
                misses.add(title)
            }
        }

        if (misses.isEmpty()) return@withContext resultMap

        var rateLimited = false
        var start = 0
        while (start < misses.size) {
            val end = minOf(start + SEARCH_BATCH_SIZE, misses.size)
            val chunk = misses.subList(start, end)
            if (rateLimited) {
                for (raw in chunk) {
                    resultMap[raw] = SearchTitlePurifier.purifyLocal(raw)
                }
                start = end
                continue
            }
            try {
                val result = runThrottled {
                    aiClient.purifySearchTitles(config, chunk)
                }
                result.fold(
                    onSuccess = { purifiedList ->
                        val cacheEntries = LinkedHashMap<String, String>(chunk.size)
                        for (i in chunk.indices) {
                            val raw = chunk[i]
                            val cleaned = purifiedList[i].ifBlank { SearchTitlePurifier.purifyLocal(raw) }
                            resultMap[raw] = cleaned
                            cacheEntries[raw] = cleaned
                        }
                        cache.putSearchTitles(fingerprint, cacheEntries)
                    },
                    onFailure = { err ->
                        if (isRateLimitError(err)) {
                            rateLimited = true
                            Timber.w(err, "AI 搜索标题净化触发限流(429)，中止本轮后续分片: count=%d", chunk.size)
                        } else {
                            Timber.w(err, "AI 搜索标题净化失败，回退本地规则: count=%d", chunk.size)
                        }
                        for (raw in chunk) {
                            resultMap[raw] = SearchTitlePurifier.purifyLocal(raw)
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
            start = end
        }
        resultMap
    }

    /** 全局串行节流：保证两次远程调用开始时间间隔不小于 [minRequestIntervalMs] */
    private suspend fun <T> runThrottled(block: suspend () -> T): T = requestMutex.withLock {
        val elapsed = nowMs() - lastRequestStartMs
        val waitMs = if (lastRequestStartMs > 0L) minRequestIntervalMs - elapsed else 0L
        if (waitMs > 0L) {
            sleepMs(waitMs)
        }
        lastRequestStartMs = nowMs()
        block()
    }

    private fun isRateLimitError(err: Throwable): Boolean =
        err.message?.contains("HTTP 429", ignoreCase = true) == true

    companion object {
        const val EPISODE_BATCH_SIZE = 40
        const val SEARCH_BATCH_SIZE = 20

        /** 按国内主流大模型（硅基流动/智谱/通义/DeepSeek）常规可用速率设定：全局并发 1，约 30 RPM */
        const val MIN_REQUEST_INTERVAL_MS = 2_000L

        /** 超长剧集默认最多远程净化 3 批（120 集），其余集数保留本地规则结果 */
        const val MAX_REMOTE_EPISODE_BATCHES = 3
    }
}
