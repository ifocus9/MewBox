package com.mewbox.tv.domain

import com.mewbox.tv.bean.Result
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 共享层爬虫结果缓存（内存 LRU + 短 TTL）与在途请求去重（In-Flight Coalescing）。
 * 统一服务于首页、分类、详情等入口，避免反复切换时重复穿透 Node IPC 与远端站点。
 */
@Singleton
class SpiderResultCache internal constructor(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    companion object {
        const val HOME_TTL_MS = 10 * 60_000L
        const val CATEGORY_TTL_MS = 5 * 60_000L
        const val DETAIL_TTL_MS = 3 * 60_000L
        const val MAX_ENTRIES = 64

        fun homeKey(siteKey: String): String = "$siteKey|home"

        fun categoryKey(siteKey: String, tid: String, extend: Map<String, String>): String {
            if (extend.isEmpty()) return "$siteKey|cat|$tid"
            val filterPart = extend.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${it.value}" }
            return "$siteKey|cat|$tid|$filterPart"
        }

        fun detailKey(siteKey: String, vodId: String): String = "$siteKey|detail|$vodId"
    }

    private data class CacheEntry(
        val result: Result,
        val savedAtMs: Long,
    )

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_ENTRIES
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Result>>()

    suspend fun getOrFetch(
        key: String,
        ttlMs: Long,
        forceRefresh: Boolean = false,
        shouldCache: (Result) -> Boolean,
        fetcher: suspend () -> Result,
    ): Result {
        if (!forceRefresh) {
            getFresh(key, ttlMs)?.let { return it }

            inFlight[key]?.let { existing ->
                return existing.await()
            }

            val created = CompletableDeferred<Result>()
            val racer = inFlight.putIfAbsent(key, created)
            if (racer != null) {
                return racer.await()
            }

            try {
                // 再次检查缓存，防止放入 inFlight 前瞬间已有其他请求写完
                getFresh(key, ttlMs)?.let { cached ->
                    created.complete(cached)
                    return cached
                }

                val result = fetcher()
                if (shouldCache(result)) {
                    putEntry(key, result)
                }
                created.complete(result)
                return result
            } catch (e: CancellationException) {
                created.completeExceptionally(e)
                throw e
            } catch (t: Throwable) {
                created.completeExceptionally(t)
                throw t
            } finally {
                inFlight.remove(key, created)
            }
        }

        val result = fetcher()
        if (shouldCache(result)) {
            putEntry(key, result)
        }
        return result
    }

    fun invalidateSite(siteKey: String) {
        if (siteKey.isEmpty()) return
        val prefix = "$siteKey|"
        synchronized(cacheLock) {
            val iterator = cache.keys.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().startsWith(prefix)) {
                    iterator.remove()
                }
            }
        }
    }

    fun invalidateAll() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    private fun getFresh(key: String, ttlMs: Long): Result? {
        synchronized(cacheLock) {
            val entry = cache[key] ?: return null
            val age = clockMs() - entry.savedAtMs
            if (age < 0L || age > ttlMs) {
                cache.remove(key)
                return null
            }
            return entry.result
        }
    }

    private fun putEntry(key: String, result: Result) {
        synchronized(cacheLock) {
            cache[key] = CacheEntry(result = result, savedAtMs = clockMs())
        }
    }
}
