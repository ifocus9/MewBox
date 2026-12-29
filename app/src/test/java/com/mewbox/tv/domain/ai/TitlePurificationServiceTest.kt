package com.mewbox.tv.domain.ai

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mewbox.tv.api.ai.AiClient
import com.mewbox.tv.api.ai.AiConfigRepository
import com.mewbox.tv.api.ai.AiPurifyCache
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class TitlePurificationServiceTest {

    private class FakeCipher : SecretCipher {
        override fun encrypt(plainText: String): String = plainText
        override fun decrypt(cipherText: String): String = cipherText
    }

    @Test
    fun `uses local rules without calling remote when api key is blank`() = runBlocking {
        val calls = AtomicInteger(0)
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            error("不应发起远程请求")
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storeFile = File.createTempFile("ai_settings_test_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_cache_", ".json").apply { delete(); deleteOnExit() }
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
            val repo = AiConfigRepository(store, FakeCipher())
            val service = TitlePurificationService(repo, AiClient(okHttp), AiPurifyCache(cacheFile))

            val config = AiConfig(
                apiKey = "",
                episodePurifyEnabled = true,
                keepResourceSize = true,
                searchTitlePurifyEnabled = true,
            )
            val epRaw = listOf(
                "庆余年.S02E01.2160P.4.2GB.mp4",
                "庆余年.S02E02.2160P.3.8GB.mp4",
            )
            val (preview, done) = service.previewEpisodes(epRaw, config)
            assertTrue(done)
            assertTrue(preview[0].contains("[4.2GB]"))

            val titleResult = service.purifySearchTitlesRemote(listOf("【夸克】庆余年 第二季 4K HDR"), config)
            assertEquals("庆余年 第二季", titleResult["【夸克】庆余年 第二季 4K HDR"])
            assertEquals(0, calls.get())
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `caches remote results and falls back to local rules on failure`() = runBlocking {
        val calls = AtomicInteger(0)
        var shouldFail = false
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            if (shouldFail) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("Internal Server Error")
                    .body("""{"error":{"message":"server down"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"content":"[\"庆余年 第二季 更至12集\"]"}}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storeFile = File.createTempFile("ai_settings_test2_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_cache2_", ".json").apply { delete(); deleteOnExit() }
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
            val repo = AiConfigRepository(store, FakeCipher())
            val service = TitlePurificationService(repo, AiClient(okHttp), AiPurifyCache(cacheFile))

            val config = AiConfig(
                protocol = AiProtocol.OPENAI_CHAT,
                baseUrl = "https://api.example.com/v1",
                modelId = "gpt-4o-mini",
                apiKey = "sk-demo",
                searchTitlePurifyEnabled = true,
            )

            val raw = "【夸克】庆余年 第二季 更新至12集 4K"
            val (_, hitBefore) = service.previewSearchTitle(raw, config)
            assertFalse(hitBefore)

            val first = service.purifySearchTitlesRemote(listOf(raw), config)
            assertEquals("庆余年 第二季 更至12集", first[raw])
            assertEquals(1, calls.get())

            // 第二次命中缓存，不再请求远程
            val second = service.purifySearchTitlesRemote(listOf(raw), config)
            assertEquals("庆余年 第二季 更至12集", second[raw])
            assertEquals(1, calls.get())

            // 新标题远程失败时自动回退本地规则
            shouldFail = true
            val rawFail = "【阿里云盘】繁花 2160P HDR 全30集"
            val fallback = service.purifySearchTitlesRemote(listOf(rawFail), config)
            assertTrue(fallback[rawFail].orEmpty().contains("繁花"))
            assertTrue(fallback[rawFail].orEmpty().contains("全30集"))
            assertEquals(2, calls.get())
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `caps remote episode batches and preserves local fallback for remaining items`() = runBlocking {
        val calls = AtomicInteger(0)
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val batchIndex = calls.incrementAndGet()
            val items = JsonArray(
                (1..TitlePurificationService.EPISODE_BATCH_SIZE).map { JsonPrimitive("AI-B$batchIndex-$it") },
            ).toString()
            val body = buildJsonObject {
                putJsonArray("choices") {
                    add(buildJsonObject {
                        put("message", buildJsonObject { put("content", items) })
                    })
                }
            }.toString()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storeFile = File.createTempFile("ai_settings_cap_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_cap_", ".json").apply { delete(); deleteOnExit() }
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
            val repo = AiConfigRepository(store, FakeCipher())
            val service = TitlePurificationService(
                configRepository = repo,
                aiClient = AiClient(okHttp),
                cache = AiPurifyCache(cacheFile),
                minRequestIntervalMs = 0L,
                nowMs = { 0L },
                sleepMs = {},
            )

            val config = AiConfig(
                protocol = AiProtocol.OPENAI_CHAT,
                baseUrl = "https://api.example.com/v1",
                modelId = "deepseek-chat",
                apiKey = "sk-demo",
                episodePurifyEnabled = true,
            )
            // 200 集共 5 批，默认上限 3 批（120 集）
            val rawEpisodes = (1..200).map { "剧名.S01E${it.toString().padStart(3, '0')}.2160P.mp4" }
            val result = service.purifyEpisodesRemote("剧名", "夸克", rawEpisodes, config)

            assertEquals(TitlePurificationService.MAX_REMOTE_EPISODE_BATCHES, calls.get())
            assertEquals("AI-B1-1", result[0])
            assertEquals("AI-B3-40", result[119])
            assertFalse("超出上限的分片应保留本地规则而非 AI 输出", result[120].startsWith("AI-"))
            assertNullCacheMissForFullList(cacheFile, config.modelFingerprint, rawEpisodes)
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `throttles remote calls and aborts remaining chunks on http 429`() = runBlocking {
        val calls = AtomicInteger(0)
        val sleeps = mutableListOf<Long>()
        var fakeTime = 1_000L
        var return429OnSecondCall = false

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val count = calls.incrementAndGet()
            if (return429OnSecondCall && count == 2) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body("""{"error":{"message":"rate limit exceeded"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                val items = JsonArray(
                    (1..TitlePurificationService.EPISODE_BATCH_SIZE).map { JsonPrimitive("AI-$count-$it") },
                ).toString()
                val body = buildJsonObject {
                    putJsonArray("choices") {
                        add(buildJsonObject {
                            put("message", buildJsonObject { put("content", items) })
                        })
                    }
                }.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storeFile = File.createTempFile("ai_settings_rl_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_rl_", ".json").apply { delete(); deleteOnExit() }
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
            val repo = AiConfigRepository(store, FakeCipher())
            val service = TitlePurificationService(
                configRepository = repo,
                aiClient = AiClient(okHttp),
                cache = AiPurifyCache(cacheFile),
                minRequestIntervalMs = 2_000L,
                nowMs = { fakeTime },
                sleepMs = { ms ->
                    sleeps.add(ms)
                    fakeTime += ms
                },
            )
            val config = AiConfig(
                protocol = AiProtocol.OPENAI_CHAT,
                baseUrl = "https://api.example.com/v1",
                modelId = "qwen-turbo",
                apiKey = "sk-demo",
                episodePurifyEnabled = true,
            )

            return429OnSecondCall = true
            val rawEpisodes = (1..120).map { "剧名.S01E${it.toString().padStart(3, '0')}.mp4" }
            val result = service.purifyEpisodesRemote("剧名", "线路1", rawEpisodes, config)

            // 第 1 批成功，第 2 批触发 429，第 3 批不再请求
            assertEquals(2, calls.get())
            assertEquals(listOf(2_000L), sleeps)
            assertEquals("AI-1-1", result[0])
            assertFalse(result[40].startsWith("AI-"))
            assertFalse(result[80].startsWith("AI-"))
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    private fun assertNullCacheMissForFullList(
        cacheFile: File,
        fingerprint: String,
        rawEpisodes: List<String>,
    ) {
        val reloaded = AiPurifyCache(cacheFile)
        assertEquals(null, reloaded.getEpisodeBatch(fingerprint, keepSize = false, rawNames = rawEpisodes))
    }
}
