package com.mewbox.tv.api.ai

import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiClientTest {

    @Test
    fun `normalizeBaseUrl allows both http and https and rejects invalid urls`() {
        assertEquals("https://api.openai.com/v1", AiClient.normalizeBaseUrl("https://api.openai.com/v1/"))
        assertEquals("http://192.168.1.10:11434/v1", AiClient.normalizeBaseUrl("  http://192.168.1.10:11434/v1/  "))
        assertNull(AiClient.normalizeBaseUrl(""))
        assertNull(AiClient.normalizeBaseUrl("ftp://example.com/v1"))
        assertNull(AiClient.normalizeBaseUrl("not-a-url"))
    }

    @Test
    fun `resolveEndpoint handles all four protocols`() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            AiClient.resolveEndpoint(AiProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "gpt-4o-mini"),
        )
        assertEquals(
            "https://api.openai.com/v1/responses",
            AiClient.resolveEndpoint(AiProtocol.OPENAI_RESPONSES, "https://api.openai.com/v1/", "gpt-4o-mini"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            AiClient.resolveEndpoint(AiProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com", "claude-haiku-4-5"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            AiClient.resolveEndpoint(
                AiProtocol.GOOGLE_GEMINI,
                "https://generativelanguage.googleapis.com/v1beta",
                "gemini-2.5-flash",
            ),
        )
    }

    @Test
    fun `buildRequest and extractResponseText work for all four protocols`() {
        val chatReq = AiClient.buildRequest(
            AiProtocol.OPENAI_CHAT,
            "http://127.0.0.1:8080/v1",
            "local-model",
            "sk-test",
            "sys",
            "user",
            128,
        )
        assertEquals("Bearer sk-test", chatReq.header("Authorization"))
        assertEquals(
            "[\"第01集\"]",
            AiClient.extractResponseText(
                AiProtocol.OPENAI_CHAT,
                """{"choices":[{"message":{"content":"[\"第01集\"]"}}]}""",
            ),
        )

        val respReq = AiClient.buildRequest(
            AiProtocol.OPENAI_RESPONSES,
            "https://api.openai.com/v1",
            "gpt-4o-mini",
            "sk-test",
            "sys",
            "user",
            128,
        )
        assertEquals("Bearer sk-test", respReq.header("Authorization"))
        assertEquals(
            "OK",
            AiClient.extractResponseText(
                AiProtocol.OPENAI_RESPONSES,
                """{"output":[{"content":[{"type":"output_text","text":"OK"}]}]}""",
            ),
        )

        val anthropicReq = AiClient.buildRequest(
            AiProtocol.ANTHROPIC_MESSAGES,
            "https://api.anthropic.com/v1",
            "claude-haiku-4-5",
            "ant-key",
            "sys",
            "user",
            128,
        )
        assertEquals("ant-key", anthropicReq.header("x-api-key"))
        assertNotNull(anthropicReq.header("anthropic-version"))
        assertEquals(
            "[\"庆余年 第二季\"]",
            AiClient.extractResponseText(
                AiProtocol.ANTHROPIC_MESSAGES,
                """{"content":[{"type":"text","text":"[\"庆余年 第二季\"]"}]}""",
            ),
        )

        val geminiReq = AiClient.buildRequest(
            AiProtocol.GOOGLE_GEMINI,
            "https://generativelanguage.googleapis.com/v1beta",
            "gemini-2.5-flash",
            "gem-key",
            "sys",
            "user",
            128,
        )
        assertEquals("gem-key", geminiReq.header("x-goog-api-key"))
        assertEquals(
            "[\"01\", \"02\"]",
            AiClient.extractResponseText(
                AiProtocol.GOOGLE_GEMINI,
                """{"candidates":[{"content":{"parts":[{"text":"[\"01\", \"02\"]"}]}}]}""",
            ),
        )
    }

    @Test
    fun `parseStringArray handles plain json, code fences, wrappers, and rejects mismatched sizes`() {
        assertEquals(listOf("第01集", "第02集"), AiClient.parseStringArray("""["第01集", "第02集"]""", 2))
        assertEquals(
            listOf("庆余年", "繁花"),
            AiClient.parseStringArray("```json\n[\"庆余年\", \"繁花\"]\n```", 2),
        )
        assertEquals(
            listOf("01", "02"),
            AiClient.parseStringArray("""{"titles": ["01", "02"]}""", 2),
        )
        assertNull(AiClient.parseStringArray("""["01"]""", 2))
        assertNull(AiClient.parseStringArray("不是合法JSON", 2))
    }

    @Test
    fun `purifyEpisodes works over plain http endpoint`() = runBlocking {
        var capturedRequest: Request? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedRequest = chain.request()
                val body = """{"choices":[{"message":{"content":"[\"第01集 [4.2GB]\",\"第02集 [3.9GB]\"]"}}]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val aiClient = AiClient(client)
        val config = AiConfig(
            protocol = AiProtocol.OPENAI_CHAT,
            baseUrl = "http://192.168.1.50:11434/v1",
            modelId = "qwen2.5:7b",
            apiKey = "ollama",
        )
        val result = aiClient.purifyEpisodes(
            config = config,
            vodName = "庆余年",
            flagName = "夸克",
            rawNames = listOf("庆余年.S01E01.4K.4.2GB.mp4", "庆余年.S01E02.4K.3.9GB.mp4"),
            keepSize = true,
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf("第01集 [4.2GB]", "第02集 [3.9GB]"), result.getOrNull())
        assertEquals("http://192.168.1.50:11434/v1/chat/completions", capturedRequest?.url?.toString())
    }
}
