package com.mewbox.tv

import com.mewbox.tv.bean.Result
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.domain.SpiderResultCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class SpiderResultCacheTest {

    @Test
    fun getOrFetch_hitsCacheUntilTtlExpires() = runBlocking {
        val now = AtomicLong(1_000L)
        val cache = SpiderResultCache(clockMs = { now.get() })
        val calls = AtomicInteger(0)
        val key = SpiderResultCache.homeKey("site_a")

        val first = cache.getOrFetch(
            key = key,
            ttlMs = 5_000L,
            shouldCache = { it.list.isNotEmpty() },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "1", vodName = "片1")))
        }
        val second = cache.getOrFetch(
            key = key,
            ttlMs = 5_000L,
            shouldCache = { it.list.isNotEmpty() },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "2", vodName = "片2")))
        }

        assertEquals(1, calls.get())
        assertEquals("1", first.list.first().vodId)
        assertEquals("1", second.list.first().vodId)

        now.set(7_000L)
        val third = cache.getOrFetch(
            key = key,
            ttlMs = 5_000L,
            shouldCache = { it.list.isNotEmpty() },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "3", vodName = "片3")))
        }
        assertEquals(2, calls.get())
        assertEquals("3", third.list.first().vodId)
    }

    @Test
    fun getOrFetch_evictsLeastRecentlyUsedOverMaxEntries() = runBlocking {
        val cache = SpiderResultCache(clockMs = { 1_000L })
        val calls = AtomicInteger(0)

        for (i in 0 until SpiderResultCache.MAX_ENTRIES) {
            cache.getOrFetch(
                key = SpiderResultCache.detailKey("s", "v$i"),
                ttlMs = 60_000L,
                shouldCache = { true },
            ) {
                calls.incrementAndGet()
                Result(list = listOf(Vod(vodId = "v$i")))
            }
        }
        assertEquals(SpiderResultCache.MAX_ENTRIES, calls.get())

        // 访问 v0 使其成为最近使用，从而让 v1 成为最久未使用
        cache.getOrFetch(
            key = SpiderResultCache.detailKey("s", "v0"),
            ttlMs = 60_000L,
            shouldCache = { true },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "v0")))
        }
        assertEquals(SpiderResultCache.MAX_ENTRIES, calls.get())

        // 插入第 MAX_ENTRIES + 1 项，应淘汰 v1
        cache.getOrFetch(
            key = SpiderResultCache.detailKey("s", "v_extra"),
            ttlMs = 60_000L,
            shouldCache = { true },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "v_extra")))
        }
        assertEquals(SpiderResultCache.MAX_ENTRIES + 1, calls.get())

        // v0 仍在缓存中
        cache.getOrFetch(
            key = SpiderResultCache.detailKey("s", "v0"),
            ttlMs = 60_000L,
            shouldCache = { true },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "v0")))
        }
        assertEquals(SpiderResultCache.MAX_ENTRIES + 1, calls.get())

        // v1 已被淘汰，需要重新拉取
        cache.getOrFetch(
            key = SpiderResultCache.detailKey("s", "v1"),
            ttlMs = 60_000L,
            shouldCache = { true },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "v1")))
        }
        assertEquals(SpiderResultCache.MAX_ENTRIES + 2, calls.get())
    }

    @Test
    fun getOrFetch_coalescesConcurrentInFlightRequests() = runBlocking {
        val cache = SpiderResultCache(clockMs = { 1_000L })
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val key = SpiderResultCache.categoryKey("site_a", "movie", mapOf("area" to "内地"))

        val job1 = async {
            cache.getOrFetch(key = key, ttlMs = 60_000L, shouldCache = { true }) {
                calls.incrementAndGet()
                gate.await()
                Result(list = listOf(Vod(vodId = "shared")))
            }
        }
        val job2 = async {
            delay(20)
            cache.getOrFetch(key = key, ttlMs = 60_000L, shouldCache = { true }) {
                calls.incrementAndGet()
                Result(list = listOf(Vod(vodId = "unexpected")))
            }
        }

        delay(40)
        gate.complete(Unit)
        val r1 = job1.await()
        val r2 = job2.await()

        assertEquals(1, calls.get())
        assertEquals("shared", r1.list.first().vodId)
        assertEquals("shared", r2.list.first().vodId)
    }

    @Test
    fun getOrFetch_forceRefreshShouldCacheAndInvalidate() = runBlocking {
        val cache = SpiderResultCache(clockMs = { 1_000L })
        val calls = AtomicInteger(0)
        val keyA = SpiderResultCache.homeKey("site_a")
        val keyB = SpiderResultCache.homeKey("site_b")

        // shouldCache=false 时不缓存
        cache.getOrFetch(key = keyA, ttlMs = 60_000L, shouldCache = { false }) {
            calls.incrementAndGet()
            Result()
        }
        cache.getOrFetch(key = keyA, ttlMs = 60_000L, shouldCache = { it.list.isNotEmpty() }) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "a1")))
        }
        assertEquals(2, calls.get())

        // forceRefresh=true 绕过缓存并覆盖写入
        val refreshed = cache.getOrFetch(
            key = keyA,
            ttlMs = 60_000L,
            forceRefresh = true,
            shouldCache = { it.list.isNotEmpty() },
        ) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "a2")))
        }
        assertEquals(3, calls.get())
        assertEquals("a2", refreshed.list.first().vodId)

        cache.getOrFetch(key = keyB, ttlMs = 60_000L, shouldCache = { true }) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "b1")))
        }
        assertEquals(4, calls.get())

        // 按站点失效只清除 site_a
        cache.invalidateSite("site_a")
        cache.getOrFetch(key = keyB, ttlMs = 60_000L, shouldCache = { true }) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "b2")))
        }
        assertEquals(4, calls.get())

        cache.getOrFetch(key = keyA, ttlMs = 60_000L, shouldCache = { true }) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "a3")))
        }
        assertEquals(5, calls.get())

        // 全部失效
        cache.invalidateAll()
        cache.getOrFetch(key = keyB, ttlMs = 60_000L, shouldCache = { true }) {
            calls.incrementAndGet()
            Result(list = listOf(Vod(vodId = "b3")))
        }
        assertEquals(6, calls.get())
    }
}
