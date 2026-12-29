package com.mewbox.tv.api.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class AiPurifyCacheTest {

    private fun tempCacheFile(): File =
        File.createTempFile("ai_purify_cache_test_", ".json").apply {
            delete()
            deleteOnExit()
        }

    @Test
    fun `cache separates by keepSize and modelFingerprint and persists across reloads`() {
        val file = tempCacheFile()
        val cache = AiPurifyCache(file)
        val raw = listOf("剧名.S01E01.4.2GB.mp4", "剧名.S01E02.3.8GB.mp4")

        cache.putEpisodeBatch("fp1", keepSize = false, rawNames = raw, purified = listOf("01", "02"))
        cache.putEpisodeBatch("fp1", keepSize = true, rawNames = raw, purified = listOf("01 [4.2GB]", "02 [3.8GB]"))
        cache.putSearchTitle("fp1", "【夸克】庆余年 4K", "庆余年")

        val reloaded = AiPurifyCache(file)
        assertEquals(listOf("01", "02"), reloaded.getEpisodeBatch("fp1", keepSize = false, rawNames = raw))
        assertEquals(listOf("01 [4.2GB]", "02 [3.8GB]"), reloaded.getEpisodeBatch("fp1", keepSize = true, rawNames = raw))
        assertNull(reloaded.getEpisodeBatch("fp2", keepSize = false, rawNames = raw))
        assertEquals("庆余年", reloaded.getSearchTitle("fp1", "【夸克】庆余年 4K"))
        assertNull(reloaded.getSearchTitle("fp2", "【夸克】庆余年 4K"))
        assertEquals(3, reloaded.entryCount())

        val cleared = reloaded.clear()
        assertEquals(3, cleared)
        assertEquals(0, reloaded.entryCount())
        assertNull(reloaded.getSearchTitle("fp1", "【夸克】庆余年 4K"))
        file.delete()
    }
}
