package com.mewbox.tv.reader.tts

import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.OpenAiTtsConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeTtsProtocolTest {

    @Test
    fun `generates v2 Sec-MS-GEC token matching reference format`() {
        val token = EdgeTtsEngine.generateSecMsGecV2(1_700_000_000_000L)
        val parts = token.split('-')
        assertEquals(2, parts.size)
        assertEquals(16, parts[0].length)
        assertEquals(64, parts[1].length)
        assertTrue(parts[0].all { it in '0'..'9' || it in 'A'..'F' })
        assertTrue(parts[1].all { it in '0'..'9' || it in 'A'..'F' })

        // 同一 5 分钟窗口内结果一致
        val token2 = EdgeTtsEngine.generateSecMsGecV2(1_700_000_010_000L)
        assertEquals(token, token2)
    }

    @Test
    fun `formats rate percent and escapes xml safely`() {
        assertEquals("+0%", EdgeTtsEngine.rateToPercentString(1.0f))
        assertEquals("+50%", EdgeTtsEngine.rateToPercentString(1.5f))
        assertEquals("-20%", EdgeTtsEngine.rateToPercentString(0.8f))
        assertEquals("A &amp; B &lt;tag&gt;", EdgeTtsEngine.escapeXml("A & B <tag>"))
    }

    @Test
    fun `resolves openai compatible speech endpoint`() {
        assertEquals(
            "https://api.example.com/v1/audio/speech",
            OpenAiTtsEngine.resolveEndpoint(OpenAiTtsConfig(baseUrl = "https://api.example.com/")),
        )
        assertEquals(
            "https://api.example.com/v1/audio/speech",
            OpenAiTtsEngine.resolveEndpoint(OpenAiTtsConfig(baseUrl = "https://api.example.com/v1")),
        )
        assertEquals(
            "https://api.example.com/custom/audio/speech",
            OpenAiTtsEngine.resolveEndpoint(OpenAiTtsConfig(baseUrl = "https://api.example.com/custom/audio/speech")),
        )
    }

    @Test
    fun `parses app mode from storage cleanly`() {
        assertEquals(AppMode.Reader, AppMode.fromStorage("reader"))
        assertEquals(AppMode.Video, AppMode.fromStorage("video"))
        assertEquals(AppMode.Video, AppMode.fromStorage(null))
        assertEquals(AppMode.Video, AppMode.fromStorage("unknown"))
    }
}
