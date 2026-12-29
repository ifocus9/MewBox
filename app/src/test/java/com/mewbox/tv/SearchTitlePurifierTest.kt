package com.mewbox.tv

import com.mewbox.tv.util.SearchTitlePurifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTitlePurifierTest {

    @Test
    fun `strips technical and drive noise while preserving title and season`() {
        val raw = "【夸克网盘】庆余年 第二季 4K HDR10+ 60fps 杜比视界 国语中字 12.5GB"
        val cleaned = SearchTitlePurifier.purifyLocal(raw)
        assertTrue("应保留片名: $cleaned", cleaned.contains("庆余年"))
        assertTrue("应保留季度: $cleaned", cleaned.contains("第二季"))
        assertFalse("应移除网盘标记: $cleaned", cleaned.contains("夸克"))
        assertFalse("应移除画质: $cleaned", cleaned.contains("4K"))
        assertFalse("应移除 HDR: $cleaned", cleaned.contains("HDR"))
        assertFalse("应移除大小: $cleaned", cleaned.contains("12.5GB"))
    }

    @Test
    fun `preserves explicit update status from brackets or inline text`() {
        val raw1 = "[阿里云盘] 凡人修仙传 (更新至120集) [1080P 中字]"
        val cleaned1 = SearchTitlePurifier.purifyLocal(raw1)
        assertTrue("应保留片名: $cleaned1", cleaned1.contains("凡人修仙传"))
        assertTrue("应保留更新状态: $cleaned1", cleaned1.contains("更新至120集"))
        assertFalse("应移除网盘标记: $cleaned1", cleaned1.contains("阿里"))

        val raw2 = "繁花.2023.S01.2160P.WEB-DL.H265.AAC-WiKi 全30集"
        val cleaned2 = SearchTitlePurifier.purifyLocal(raw2)
        assertTrue("应保留片名: $cleaned2", cleaned2.contains("繁花"))
        assertTrue("应保留季号: $cleaned2", cleaned2.contains("S01"))
        assertTrue("应保留全集状态: $cleaned2", cleaned2.contains("全30集"))
        assertFalse("应移除编码: $cleaned2", cleaned2.contains("H265"))
    }

    @Test
    fun `falls back to original text when title is clean or only noise`() {
        assertEquals("流浪地球2", SearchTitlePurifier.purifyLocal("流浪地球2"))
        assertEquals("【4K】", SearchTitlePurifier.purifyLocal("【4K】"))
    }
}
