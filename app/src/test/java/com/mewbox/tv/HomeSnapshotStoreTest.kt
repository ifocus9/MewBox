package com.mewbox.tv

import com.mewbox.tv.api.cache.HomeSnapshot
import com.mewbox.tv.api.cache.HomeSnapshotStore
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.bean.VodClass
import com.mewbox.tv.bean.VodFilter
import com.mewbox.tv.bean.VodFilterValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class HomeSnapshotStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveAndLoad_roundTripsClassesFiltersAndTruncatesItems() {
        val now = AtomicLong(10_000L)
        val dir = tempFolder.newFolder("snapshots")
        val store = HomeSnapshotStore(dir, clockMs = { now.get() })

        val items = (1..80).map { idx ->
            Vod(
                vodId = "vod_$idx",
                vodName = "影片 $idx",
                vodPic = "https://img.example/$idx.jpg",
                vodRemarks = "更新至$idx",
                siteKey = "site1",
                siteName = "站点1",
            )
        }
        val snapshot = HomeSnapshot(
            configUrl = "https://example.com/config.json",
            siteKey = "site1",
            classes = listOf(
                VodClass(typeId = "1", typeName = "电影"),
                VodClass(typeId = "2", typeName = "剧集"),
            ),
            filtersByClass = mapOf(
                "1" to listOf(
                    VodFilter(
                        key = "area",
                        name = "地区",
                        init = "all",
                        values = listOf(VodFilterValue("全部", "all"), VodFilterValue("内地", "cn")),
                    )
                )
            ),
            selectedClassId = "1",
            items = items,
            page = 1,
            pageCount = 5,
            savedAtMs = now.get(),
        )

        store.save(snapshot)
        val loaded = store.load("https://example.com/config.json", "site1")
        assertNotNull(loaded)
        loaded?.let {
            assertEquals("site1", it.siteKey)
            assertEquals(2, it.classes.size)
            assertEquals("电影", it.classes[0].typeName)
            assertEquals("all", it.filtersByClass["1"]?.firstOrNull()?.init)
            assertEquals(HomeSnapshotStore.MAX_SNAPSHOT_ITEMS, it.items.size)
            assertEquals("vod_1", it.items.first().vodId)
            assertEquals("vod_60", it.items.last().vodId)
            assertEquals(5, it.pageCount)
        }
    }

    @Test
    fun load_expiredSnapshotReturnsNullAndDeletesFile() {
        val now = AtomicLong(1_000L)
        val dir = tempFolder.newFolder("snapshots_ttl")
        val store = HomeSnapshotStore(dir, clockMs = { now.get() })

        store.save(
            HomeSnapshot(
                configUrl = "https://example.com/c.json",
                siteKey = "site1",
                classes = listOf(VodClass(typeId = "1", typeName = "电影")),
                filtersByClass = emptyMap(),
                selectedClassId = "1",
                items = listOf(Vod(vodId = "v1", vodName = "片1")),
                page = 1,
                pageCount = 1,
                savedAtMs = now.get(),
            )
        )
        assertEquals(1, dir.listFiles()?.count { it.name.endsWith(".json") })

        now.set(1_000L + HomeSnapshotStore.MAX_SNAPSHOT_AGE_MS + 1L)
        assertNull(store.load("https://example.com/c.json", "site1"))
        assertEquals(0, dir.listFiles()?.count { it.name.endsWith(".json") })
    }

    @Test
    fun save_trimsOldestSnapshotsBeyondLimit() {
        val now = AtomicLong(100_000L)
        val dir = tempFolder.newFolder("snapshots_trim")
        val store = HomeSnapshotStore(dir, clockMs = { now.get() })

        val total = HomeSnapshotStore.MAX_SNAPSHOT_FILES + 5
        for (i in 1..total) {
            now.set(100_000L + i * 1_000L)
            store.save(
                HomeSnapshot(
                    configUrl = "https://example.com/c.json",
                    siteKey = "site_$i",
                    classes = listOf(VodClass(typeId = "1", typeName = "电影")),
                    filtersByClass = emptyMap(),
                    selectedClassId = "1",
                    items = listOf(Vod(vodId = "v$i", vodName = "片$i")),
                    page = 1,
                    pageCount = 1,
                    savedAtMs = now.get(),
                )
            )
        }

        val files = dir.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()
        assertEquals(HomeSnapshotStore.MAX_SNAPSHOT_FILES, files.size)
        // 最旧的 5 个应被淘汰
        for (i in 1..5) {
            assertNull(store.load("https://example.com/c.json", "site_$i"))
        }
        // 最新的应保留
        assertNotNull(store.load("https://example.com/c.json", "site_$total"))
    }

    @Test
    fun load_corruptedJsonReturnsNullAndDeletesFile() {
        val dir = tempFolder.newFolder("snapshots_corrupt")
        val store = HomeSnapshotStore(dir, clockMs = { 5_000L })

        store.save(
            HomeSnapshot(
                configUrl = "https://example.com/c.json",
                siteKey = "site_bad",
                classes = listOf(VodClass(typeId = "1", typeName = "电影")),
                filtersByClass = emptyMap(),
                selectedClassId = "1",
                items = listOf(Vod(vodId = "v1", vodName = "片1")),
                page = 1,
                pageCount = 1,
                savedAtMs = 5_000L,
            )
        )
        val file = dir.listFiles()?.firstOrNull { it.name.endsWith(".json") }
        assertTrue(file is File && file.exists())
        file?.writeText("{broken-json", Charsets.UTF_8)

        assertNull(store.load("https://example.com/c.json", "site_bad"))
        assertEquals(0, dir.listFiles()?.count { it.name.endsWith(".json") })
    }
}
