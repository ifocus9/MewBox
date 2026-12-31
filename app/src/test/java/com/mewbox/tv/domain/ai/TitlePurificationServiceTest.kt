package com.mewbox.tv.domain.ai

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mewbox.tv.api.ai.AiClient
import com.mewbox.tv.api.ai.AiConfigRepository
import com.mewbox.tv.api.ai.AiPurifyCache
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import com.mewbox.tv.bean.AiPurifyStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okio.Buffer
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
        val batchSizes = mutableListOf<Int>()
        val statuses = mutableListOf<AiPurifyStatus>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val batchIndex = calls.incrementAndGet()
            val expectedSize = if (batchIndex == 1) {
                TitlePurificationService.EPISODE_FIRST_BATCH_SIZE
            } else {
                TitlePurificationService.EPISODE_BATCH_SIZE
            }
            val actualSize = extractInputArraySize(chain.request().body)
            batchSizes.add(actualSize)
            val items = JsonArray(
                (1..expectedSize).map { JsonPrimitive("AI-B$batchIndex-$it") },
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
            // 200 集：首批 12 + 第 2 批 40 + 第 3 批 40 = 92 集，其余保留本地规则
            val rawEpisodes = (1..200).map { "剧名.S01E${it.toString().padStart(3, '0')}.2160P.mp4" }
            val result = service.purifyEpisodesRemote(
                vodName = "剧名",
                flagName = "夸克",
                rawNames = rawEpisodes,
                config = config,
                onStatusChange = { statuses.add(it) },
            )

            assertEquals(TitlePurificationService.MAX_REMOTE_EPISODE_BATCHES, calls.get())
            assertEquals(listOf(12, 40, 40), batchSizes)
            assertEquals("AI-B1-1", result[0])
            assertEquals("AI-B1-12", result[11])
            assertEquals("AI-B3-40", result[91])
            assertFalse("超出上限的分片应保留本地规则而非 AI 输出", result[92].startsWith("AI-"))
            assertEquals(AiPurifyStatus.Success(fromCache = false, partial = true), statuses.last())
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
        val statuses = mutableListOf<AiPurifyStatus>()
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
                val expectedSize = if (count == 1) {
                    TitlePurificationService.EPISODE_FIRST_BATCH_SIZE
                } else {
                    TitlePurificationService.EPISODE_BATCH_SIZE
                }
                val items = JsonArray(
                    (1..expectedSize).map { JsonPrimitive("AI-$count-$it") },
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
            val result = service.purifyEpisodesRemote(
                vodName = "剧名",
                flagName = "线路1",
                rawNames = rawEpisodes,
                config = config,
                onStatusChange = { statuses.add(it) },
            )

            // 第 1 批（12集）成功，第 2 批触发 429，第 3 批不再请求
            assertEquals(2, calls.get())
            assertEquals(listOf(2_000L), sleeps)
            assertEquals("AI-1-1", result[0])
            assertEquals("AI-1-12", result[11])
            assertFalse(result[12].startsWith("AI-"))
            val finalStatus = statuses.last() as AiPurifyStatus.Success
            assertTrue(finalStatus.partial)
            assertFalse(finalStatus.fromCache)
            assertTrue(finalStatus.failureReason.orEmpty().contains("429"))
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `splits 50 episodes into 12 and 38 then hits full-list cache`() = runBlocking {
        val calls = AtomicInteger(0)
        val batchSizes = mutableListOf<Int>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val batchIndex = calls.incrementAndGet()
            val actualSize = extractInputArraySize(chain.request().body)
            batchSizes.add(actualSize)
            val items = JsonArray(
                (1..actualSize).map { JsonPrimitive("AI-EP$batchIndex-$it") },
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
        val storeFile = File.createTempFile("ai_settings_50_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_50_", ".json").apply { delete(); deleteOnExit() }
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
            val rawEpisodes = (1..50).map { "剧名.S01E${it.toString().padStart(2, '0')}.2160P.mp4" }

            val firstStatuses = mutableListOf<AiPurifyStatus>()
            val first = service.purifyEpisodesRemote(
                vodName = "剧名",
                flagName = "夸克",
                rawNames = rawEpisodes,
                config = config,
                onStatusChange = { firstStatuses.add(it) },
            )
            assertEquals(listOf(12, 38), batchSizes)
            assertEquals("AI-EP1-1", first[0])
            assertEquals("AI-EP2-38", first[49])
            assertEquals(AiPurifyStatus.Running, firstStatuses.first())
            assertEquals(AiPurifyStatus.Success(fromCache = false, partial = false), firstStatuses.last())

            val secondStatuses = mutableListOf<AiPurifyStatus>()
            val second = service.purifyEpisodesRemote(
                vodName = "剧名",
                flagName = "夸克",
                rawNames = rawEpisodes,
                config = config,
                onStatusChange = { secondStatuses.add(it) },
            )
            assertEquals(2, calls.get())
            assertEquals(first, second)
            assertEquals(listOf<AiPurifyStatus>(AiPurifyStatus.Success(fromCache = true, partial = false)), secondStatuses)
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `splits 15 search titles into 8 and 7 and emits success status`() = runBlocking {
        val batchSizes = mutableListOf<Int>()
        val statuses = mutableListOf<AiPurifyStatus>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val actualSize = extractInputArraySize(chain.request().body)
            batchSizes.add(actualSize)
            val items = JsonArray(
                (1..actualSize).map { JsonPrimitive("纯净片名-${batchSizes.size}-$it") },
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
        val storeFile = File.createTempFile("ai_settings_s15_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_s15_", ".json").apply { delete(); deleteOnExit() }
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
                modelId = "qwen-turbo",
                apiKey = "sk-demo",
                searchTitlePurifyEnabled = true,
            )
            val rawTitles = (1..15).map { "【夸克】影片$it 4K HDR" }
            val result = service.purifySearchTitlesRemote(
                rawTitles = rawTitles,
                config = config,
                onStatusChange = { statuses.add(it) },
            )
            assertEquals(listOf(8, 7), batchSizes)
            assertEquals(15, result.size)
            assertEquals("纯净片名-1-1", result[rawTitles[0]])
            assertEquals("纯净片名-2-7", result[rawTitles[14]])
            assertEquals(AiPurifyStatus.Running, statuses.first())
            assertEquals(AiPurifyStatus.Success(fromCache = false, partial = false), statuses.last())
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    @Test
    fun `emits fallback status with reason when all remote calls return http 500`() = runBlocking {
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(500)
                .message("Internal Server Error")
                .body("""{"error":{"message":"server down"}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storeFile = File.createTempFile("ai_settings_fb_", ".preferences_pb").apply { delete(); deleteOnExit() }
        val cacheFile = File.createTempFile("ai_service_fb_", ".json").apply { delete(); deleteOnExit() }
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
                modelId = "gpt-4o-mini",
                apiKey = "sk-demo",
                episodePurifyEnabled = true,
                searchTitlePurifyEnabled = true,
            )

            val epStatuses = mutableListOf<AiPurifyStatus>()
            service.purifyEpisodesRemote(
                vodName = "繁花",
                flagName = "夸克",
                rawNames = listOf("繁花.S01E01.2160P.mp4", "繁花.S01E02.2160P.mp4"),
                config = config,
                onStatusChange = { epStatuses.add(it) },
            )
            val epFinal = epStatuses.last() as AiPurifyStatus.Fallback
            assertFalse(epFinal.reason.isNullOrBlank())

            val searchStatuses = mutableListOf<AiPurifyStatus>()
            service.purifySearchTitlesRemote(
                rawTitles = listOf("【阿里云盘】繁花 2160P HDR 全30集"),
                config = config,
                onStatusChange = { searchStatuses.add(it) },
            )
            val searchFinal = searchStatuses.last() as AiPurifyStatus.Fallback
            assertFalse(searchFinal.reason.isNullOrBlank())
        } finally {
            scope.cancel()
            storeFile.delete()
            cacheFile.delete()
        }
    }

    private fun extractInputArraySize(body: okhttp3.RequestBody?): Int {
        requireNotNull(body) { "request body must not be null" }
        val buffer = Buffer()
        body.writeTo(buffer)
        val root = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        val userContent = root["messages"]?.jsonArray
            ?.lastOrNull()?.jsonObject
            ?.get("content")?.jsonPrimitive?.contentOrNull
            .orEmpty()
        val arrayStart = userContent.indexOf('[')
        val arrayEnd = userContent.lastIndexOf(']')
        require(arrayStart in 0 until arrayEnd) { "JSON array not found in prompt: $userContent" }
        return Json.parseToJsonElement(userContent.substring(arrayStart, arrayEnd + 1)).jsonArray.size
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
