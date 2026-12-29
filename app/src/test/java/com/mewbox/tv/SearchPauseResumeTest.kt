package com.mewbox.tv

import android.content.Context
import android.content.ContextWrapper
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.api.net.HostMapping
import com.mewbox.tv.api.net.LocalMessageBridge
import com.mewbox.tv.api.net.T4Service
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.History
import com.mewbox.tv.bean.Result
import com.mewbox.tv.bean.Site
import com.mewbox.tv.bean.TrackPreference
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.catvod.Spider
import com.mewbox.tv.catvod.SpiderLoader
import com.mewbox.tv.catvod.SpiderRouter
import com.mewbox.tv.db.ConfigDao
import com.mewbox.tv.db.HistoryDao
import com.mewbox.tv.db.SiteDao
import com.mewbox.tv.db.TrackDao
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.WebHomeInlineStore
import com.mewbox.tv.engine.nodejs.NodeRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class SearchPauseResumeTest {

    @Test
    fun searchAll_respectsPausedFlowAndResumesRemainingSites() = runBlocking {
        val sites = listOf(
            Site(key = "s1", name = "站点1", type = 4, api = "http://127.0.0.1/1", searchable = 1),
            Site(key = "s2", name = "站点2", type = 4, api = "http://127.0.0.1/2", searchable = 1),
        )
        val searchCalls = AtomicInteger(0)
        val router = SpiderRouter(
            setOf(
                object : SpiderLoader {
                    override fun supports(site: Site): Boolean = true
                    override fun getSpider(site: Site): Spider = object : Spider {
                        override suspend fun homeContent(filter: Boolean): Result = Result()
                        override suspend fun categoryContent(
                            tid: String,
                            pg: String,
                            filter: Boolean,
                            extend: Map<String, String>,
                        ): Result = Result()
                        override suspend fun detailContent(ids: List<String>): Result = Result()
                        override suspend fun playerContent(
                            flag: String,
                            id: String,
                            vipFlags: List<String>,
                        ): Result = Result()
                        override suspend fun searchContent(keyword: String, quick: Boolean, pg: String): Result {
                            searchCalls.incrementAndGet()
                            return Result(list = listOf(Vod(siteKey = site.key, vodId = "${site.key}_1", vodName = keyword)))
                        }
                    }
                }
            )
        )

        val siteDao = FakeSiteDao(sites)
        val configDao = FakeConfigDao()
        val settings = SettingsRepository(sharedTempContext, HostMapping())
        val nodeRuntime = NodeRuntime(sharedTempContext, LocalMessageBridge(sharedTempContext), settings)
        val vodConfig = VodConfig(
            context = sharedTempContext,
            service = T4Service(OkHttpClient()),
            siteDao = siteDao,
            configDao = configDao,
            settings = settings,
            router = router,
            nodeRuntime = nodeRuntime,
        )
        val repo = SiteRepository(
            siteDao = siteDao,
            configDao = configDao,
            historyDao = FakeHistoryDao(),
            trackDao = FakeTrackDao(),
            settingsRepository = settings,
            vodConfig = vodConfig,
            router = router,
            webHomeInlineStore = WebHomeInlineStore(),
            context = sharedTempContext,
        )

        val paused = MutableStateFlow(true)
        val collected = mutableListOf<Vod>()
        val collectJob = launch {
            repo.searchAll("测试", pausedFlow = paused).collect { batch ->
                collected.addAll(batch)
            }
        }

        delay(120)
        assertEquals("暂停期间不应发起搜索请求", 0, searchCalls.get())
        assertTrue(collected.isEmpty())

        paused.value = false
        withTimeout(5_000) {
            collectJob.join()
        }

        assertEquals(2, searchCalls.get())
        assertEquals(setOf("s1_1", "s2_1"), collected.map { it.vodId }.toSet())
    }

    private class FakeSiteDao(initial: List<Site>) : SiteDao {
        private val state = MutableStateFlow(initial)
        override fun observeAll(): Flow<List<Site>> = state
        override suspend fun getAll(): List<Site> = state.value
        override suspend fun getHome(): Site? = state.value.firstOrNull { it.isHome }
        override suspend fun upsert(sites: List<Site>) {}
        override suspend fun update(site: Site) {}
        override suspend fun deleteNotIn(keys: List<String>) {}
        override suspend fun clear() {}
        override suspend fun setHome(key: String) {}
        override suspend fun replaceAll(sites: List<Site>) {
            state.value = sites
        }
    }

    private class FakeConfigDao : ConfigDao {
        private val state = MutableStateFlow<List<Config>>(emptyList())
        override suspend fun insert(config: Config) {}
        override suspend fun find(url: String): Config? = null
        override fun observeByUrl(url: String): Flow<Config?> = state.map { null }
        override suspend fun findById(id: String): Config? = null
        override suspend fun updateName(url: String, name: String) {}
        override suspend fun updateHome(url: String, home: String) {}
        override fun observeAll(): Flow<List<Config>> = state
        override suspend fun getAll(): List<Config> = emptyList()
        override suspend fun latest(): Config? = null
        override suspend fun delete(url: String) {}
    }

    private class FakeHistoryDao : HistoryDao {
        private val state = MutableStateFlow<List<History>>(emptyList())
        override fun observeAll(): Flow<List<History>> = state
        override suspend fun getAll(): List<History> = emptyList()
        override fun observeCount(): Flow<Int> = MutableStateFlow(0)
        override fun observeByConfig(configId: String): Flow<List<History>> = state
        override suspend fun getByConfig(configId: String): List<History> = emptyList()
        override suspend fun get(key: String): History? = null
        override suspend fun find(configId: String, siteKey: String, vodId: String): History? = null
        override suspend fun upsert(history: History) {}
        override suspend fun upsertAll(histories: List<History>) {}
        override suspend fun delete(key: String) {}
        override suspend fun deleteByKeys(keys: List<String>) {}
        override suspend fun clearByConfig(configId: String) {}
        override suspend fun clearTrackPreferencesByConfig(configId: String) {}
        override suspend fun clear() {}
    }

    private class FakeTrackDao : TrackDao {
        override suspend fun getAll(): List<TrackPreference> = emptyList()
        override suspend fun findByKey(key: String): List<TrackPreference> = emptyList()
        override suspend fun find(key: String, type: Int): TrackPreference? = null
        override suspend fun upsert(preference: TrackPreference) {}
        override suspend fun upsertAll(preferences: List<TrackPreference>) {}
        override suspend fun delete(key: String, type: Int) {}
        override suspend fun deleteByKey(key: String) {}
        override suspend fun deleteByKeys(keys: List<String>) {}
        override suspend fun clear() {}
    }

    companion object {
        private val sharedTempDir: File by lazy {
            Files.createTempDirectory("mewbox-search-pause-test").toFile().apply { deleteOnExit() }
        }

        private val sharedTempContext: Context by lazy {
            object : ContextWrapper(null) {
                override fun getFilesDir(): File = sharedTempDir
                override fun getCacheDir(): File = File(sharedTempDir, "cache").apply { mkdirs() }
                override fun getApplicationContext(): Context = this
            }
        }
    }
}
