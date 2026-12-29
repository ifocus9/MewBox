package com.mewbox.tv

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.config.VodConfig
import com.mewbox.tv.api.net.HostMapping
import com.mewbox.tv.api.net.LocalMessageBridge
import com.mewbox.tv.api.net.T4Service
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.Site
import com.mewbox.tv.catvod.Spider
import com.mewbox.tv.catvod.SpiderLoader
import com.mewbox.tv.catvod.SpiderRouter
import com.mewbox.tv.db.ConfigDao
import com.mewbox.tv.db.SiteDao
import com.mewbox.tv.engine.nodejs.NodeRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NodeRuntimeLoadingStateTest {

    @Test
    fun ensureStarted_whenAlreadyRunning_clearsInitialBootPlaceholderLoading() = runBlocking {
        val ctx = newIsolatedContext("already-running")
        val settings = newSettings().apply {
            setAppMode(AppMode.Video)
            setActiveConfig("local://node/test", "id-1")
        }
        val nodeRuntime = NodeRuntime(
            context = ctx,
            messageBridge = LocalMessageBridge(ctx),
            settings = settings,
            isClientRunningOverride = { true },
        )

        assertNotNull("构造时应预置冷启动 loading 占位态", nodeRuntime.loading.value)

        val started = nodeRuntime.ensureStarted(
            source = "local://node/test",
            notify = false,
            showLoading = true,
        )

        assertTrue(started)
        assertNull("ensureStarted 因 isRunning 早退时也必须清掉冷启动占位 loading", nodeRuntime.loading.value)
    }

    @Test
    fun warmUpIfNecessary_clearsInitialBootPlaceholderLoading_evenWithoutHomeViewModel() = runBlocking {
        // Case A: 服务端已在运行（例如 T4 前台共享或并发已拉起）
        val ctxRunning = newIsolatedContext("warmup-running")
        val settingsRunning = newSettings().apply {
            setAppMode(AppMode.Video)
            setActiveConfig("local://node/test", "id-a")
        }
        val runtimeRunning = NodeRuntime(
            context = ctxRunning,
            messageBridge = LocalMessageBridge(ctxRunning),
            settings = settingsRunning,
            isClientRunningOverride = { true },
        )
        assertNotNull(runtimeRunning.loading.value)
        assertTrue(runtimeRunning.warmUpIfNecessary())
        assertNull("不经 HomeViewModel 直接预热且已运行时应清掉初始 loading", runtimeRunning.loading.value)

        // Case B: 未运行且本地包缺失导致启动失败时，也必须释放冷启动占位 loading
        val ctxFailed = newIsolatedContext("warmup-failed")
        val settingsFailed = newSettings().apply {
            setAppMode(AppMode.Video)
            setActiveConfig("local://node/missing", "id-b")
        }
        val runtimeFailed = NodeRuntime(
            context = ctxFailed,
            messageBridge = LocalMessageBridge(ctxFailed),
            settings = settingsFailed,
            isClientRunningOverride = { false },
        )
        assertNotNull(runtimeFailed.loading.value)
        assertFalse(runtimeFailed.warmUpIfNecessary())
        assertNull("静默预热失败后绝不能残留冷启动占位 loading", runtimeFailed.loading.value)
    }

    @Test
    fun ensureStarted_alreadyRunning_doesNotClobberActiveExplicitLoading() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            val fgStarted = CountDownLatch(1)
            val allowFgFinish = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/fg/index.js.md5") {
                        fgStarted.countDown()
                        allowFgFinish.await(5, TimeUnit.SECONDS)
                    }
                    return MockResponse().setResponseCode(404)
                }
            }

            val ctx = newIsolatedContext("no-clobber")
            val settings = newSettings()
            var running = false
            val nodeRuntime = NodeRuntime(
                context = ctx,
                messageBridge = LocalMessageBridge(ctx),
                settings = settings,
                isClientRunningOverride = { running },
            )
            val fgUrl = server.url("/fg/index.js.md5").toString()

            val fgJob = async(Dispatchers.IO) {
                runCatching {
                    nodeRuntime.ensureStarted(source = fgUrl, notify = false, showLoading = true)
                }
            }
            assertTrue(fgStarted.await(5, TimeUnit.SECONDS))
            assertEquals("Node.js 下载中…", nodeRuntime.loading.value)

            // 显式前台任务接管后（sequence > 0），即便另一并发路径看到 isRunning == true，也不能误清前台 loading
            running = true
            assertTrue(nodeRuntime.ensureStarted(source = fgUrl, notify = false, showLoading = false))
            assertEquals("Node.js 下载中…", nodeRuntime.loading.value)

            running = false
            allowFgFinish.countDown()
            fgJob.await()
            assertNull(nodeRuntime.loading.value)
        } finally {
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun vodConfig_launchBootConfigIfNeeded_runsOnceAndClearsBootPlaceholderOnNonNodeCache() = runBlocking {
        val nonNodeUrl = "http://127.0.0.1:1/vod.json"
        val siteDao = InMemorySiteDao(
            listOf(Site(key = "douban", name = "豆瓣", type = 4, api = "http://127.0.0.1/douban", isHome = true)),
        )
        val configDao = InMemoryConfigDao(
            listOf(Config(url = nonNodeUrl, name = "普通JSON源", home = "douban", id = "cfg-1")),
        )
        val router = SpiderRouter(
            setOf(
                object : SpiderLoader {
                    override fun supports(site: Site): Boolean = true
                    override fun getSpider(site: Site): Spider = throw UnsupportedOperationException()
                },
            ),
        )

        val nodeBootCtx = newIsolatedContext("vod-boot-clear")
        val nodeSettings = newSettings().apply {
            setAppMode(AppMode.Video)
            setActiveConfig("local://node/stale", "cfg-node")
        }
        val nodeBootRuntime = NodeRuntime(
            context = nodeBootCtx,
            messageBridge = LocalMessageBridge(nodeBootCtx),
            settings = nodeSettings,
            isClientRunningOverride = { false },
        )
        assertNotNull(nodeBootRuntime.loading.value)
        // 在构建 VodConfig 后将配置改为已有缓存的非 Node 源（例如配置迁移/降级），验证 ensureActiveConfig 早退也清 loading
        nodeSettings.setActiveConfig(nonNodeUrl, "cfg-1")

        val vodConfig = VodConfig(
            context = nodeBootCtx,
            service = T4Service(OkHttpClient()),
            siteDao = siteDao,
            configDao = configDao,
            settings = nodeSettings,
            router = router,
            nodeRuntime = nodeBootRuntime,
        )

        assertTrue("首次调用 launchBootConfigIfNeeded 应触发冷启动协调", vodConfig.launchBootConfigIfNeeded())
        withTimeout(5_000) {
            while (nodeBootRuntime.loading.value != null || vodConfig.launchBootConfigIfNeeded()) {
                delay(20)
            }
        }
        assertFalse("冷启动完成后再次调用 launchBootConfigIfNeeded 应返回 false", vodConfig.launchBootConfigIfNeeded())
        assertNull("非 Node 缓存源冷启动早退后 loading 必须为 null", nodeBootRuntime.loading.value)
    }

    private fun newSettings(): SettingsRepository =
        SettingsRepository(InMemoryPreferencesDataStore(), HostMapping())

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }

    private fun newIsolatedContext(prefix: String): Context {
        val dir = Files.createTempDirectory("mewbox-node-loading-$prefix").toFile().apply { deleteOnExit() }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
    }

    private class InMemorySiteDao(initial: List<Site>) : SiteDao {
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

    private class InMemoryConfigDao(initial: List<Config>) : ConfigDao {
        private val state = MutableStateFlow(initial)
        override suspend fun insert(config: Config) {}
        override suspend fun find(url: String): Config? = state.value.firstOrNull { it.url == url }
        override fun observeByUrl(url: String): Flow<Config?> = state.map { it.firstOrNull { c -> c.url == url } }
        override suspend fun findById(id: String): Config? = state.value.firstOrNull { it.id == id }
        override suspend fun updateName(url: String, name: String) {}
        override suspend fun updateHome(url: String, home: String) {}
        override fun observeAll(): Flow<List<Config>> = state
        override suspend fun getAll(): List<Config> = state.value
        override suspend fun latest(): Config? = state.value.maxByOrNull { it.updatedAt }
        override suspend fun delete(url: String) {}
    }
}
