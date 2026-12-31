package com.mewbox.tv.api.ai

import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 统一多协议大模型 HTTP 客户端。
 *
 * 支持 OpenAI Chat Completions、OpenAI Responses、Anthropic Messages 与 Google Gemini 四种协议；
 * 服务地址同时支持 HTTP 与 HTTPS（便于接入局域网自建 Ollama / vLLM 服务）。
 * 严禁向日志或异常信息输出明文 API Key。
 */
@Singleton
class AiClient @Inject constructor(
    @param:Named("ai") private val okHttpClient: OkHttpClient,
) {
    private val testClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 发送最小探测请求测试模型连接与鉴权。
     */
    suspend fun testConnection(config: AiConfig): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(config.baseUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("服务地址无效，请输入合法的 HTTP 或 HTTPS 地址"))
        val modelId = config.modelId.trim()
        if (modelId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("请先填写模型 ID"))
        }
        val apiKey = config.apiKey.trim()
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("请先填写 API Key"))
        }

        val startMs = System.currentTimeMillis()
        val result = executePrompt(
            client = testClient,
            protocol = config.protocol,
            baseUrl = baseUrl,
            modelId = modelId,
            apiKey = apiKey,
            systemPrompt = "你是连通性测试助手。",
            userPrompt = "请只回复 OK",
            // 思考型模型的思考内容也计入 max_tokens，上限太小会在输出正文前被截断，
            // 表现为 content 为空、解析不到文本（如商汤 sensenova-6.8-flash-lite 默认开思考）。
            maxTokens = 512,
        )
        result.map {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            "连接成功（${elapsed}ms）"
        }
    }

    /**
     * 批量净化详情页分集标题，严格要求返回与输入等长、同序的 JSON 字符串数组。
     */
    suspend fun purifyEpisodes(
        config: AiConfig,
        vodName: String,
        flagName: String,
        rawNames: List<String>,
        keepSize: Boolean,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        if (rawNames.isEmpty()) return@withContext Result.success(emptyList())
        val baseUrl = normalizeBaseUrl(config.baseUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("服务地址无效"))
        val modelId = config.modelId.trim()
        val apiKey = config.apiKey.trim()
        if (modelId.isEmpty() || apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("模型配置不完整"))
        }

        val systemPrompt = buildEpisodeSystemPrompt(keepSize)
        val inputJson = JsonArray(rawNames.map { JsonPrimitive(it) }).toString()
        val userPrompt = buildString {
            if (vodName.isNotBlank()) append("片名：").append(vodName.trim()).append('\n')
            if (flagName.isNotBlank()) append("线路：").append(flagName.trim()).append('\n')
            append("请整理以下 ").append(rawNames.size).append(" 条分集名，只输出等长 JSON 字符串数组：\n")
            append(inputJson)
        }

        val maxTokens = (rawNames.size * 32 + 256).coerceIn(512, 4096)
        executePrompt(
            client = okHttpClient,
            protocol = config.protocol,
            baseUrl = baseUrl,
            modelId = modelId,
            apiKey = apiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = maxTokens,
        ).mapCatching { rawText ->
            parseStringArray(rawText, rawNames.size)
                ?: throw IOException("模型返回格式无效或条目数量不匹配")
        }
    }

    /**
     * 批量净化搜索结果标题，要求保留片名、季度及显式更新状态。
     */
    suspend fun purifySearchTitles(
        config: AiConfig,
        rawTitles: List<String>,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        if (rawTitles.isEmpty()) return@withContext Result.success(emptyList())
        val baseUrl = normalizeBaseUrl(config.baseUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("服务地址无效"))
        val modelId = config.modelId.trim()
        val apiKey = config.apiKey.trim()
        if (modelId.isEmpty() || apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("模型配置不完整"))
        }

        val inputJson = JsonArray(rawTitles.map { JsonPrimitive(it) }).toString()
        val userPrompt = "请净化以下 ${rawTitles.size} 条搜索结果标题，只输出等长 JSON 字符串数组：\n$inputJson"
        val maxTokens = (rawTitles.size * 40 + 256).coerceIn(512, 4096)

        executePrompt(
            client = okHttpClient,
            protocol = config.protocol,
            baseUrl = baseUrl,
            modelId = modelId,
            apiKey = apiKey,
            systemPrompt = SEARCH_TITLE_SYSTEM_PROMPT,
            userPrompt = userPrompt,
            maxTokens = maxTokens,
        ).mapCatching { rawText ->
            parseStringArray(rawText, rawTitles.size)
                ?: throw IOException("模型返回格式无效或条目数量不匹配")
        }
    }

    private suspend fun executePrompt(
        client: OkHttpClient,
        protocol: AiProtocol,
        baseUrl: String,
        modelId: String,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): Result<String> {
        val request = runCatching {
            buildRequest(
                protocol = protocol,
                baseUrl = baseUrl,
                modelId = modelId,
                apiKey = apiKey,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                maxTokens = maxTokens,
            )
        }.getOrElse { return Result.failure(it) }

        return try {
            client.newCall(request).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return Result.failure(IOException(formatHttpError(response.code, body)))
                }
                val text = extractResponseText(protocol, body)
                    ?: return Result.failure(IOException(describeParseFailure(body)))
                Result.success(text)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = when (e) {
                is SocketTimeoutException -> "请求超时，请检查网络或服务地址是否可达"
                is UnknownHostException -> "无法解析服务器域名，请检查服务地址"
                else -> "请求失败：${e.message ?: e.javaClass.simpleName}"
            }
            Result.failure(IOException(msg, e))
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val ANTHROPIC_VERSION = "2023-06-01"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private const val SEARCH_TITLE_SYSTEM_PROMPT =
            "你是影视搜索标题净化助手。" +
                "请清洗输入 JSON 数组中的每一条影视标题，去掉分辨率(4K/2160P/1080P/720P等)、" +
                "HDR/杜比/编码/帧率/音轨/字幕组/网盘前缀或后缀/文件大小/广告词与多余符号。" +
                "必须保留：片名本身、季度信息（如第二季、S02）、以及原标题中显式存在的更新状态（如更新至12集、全24集、完结）。" +
                "禁止臆造原标题中没有的季度或更新状态。" +
                "只输出一个与输入数组长度完全相同、顺序完全一致的 JSON 字符串数组，不要输出任何额外说明或代码块。"

        private fun buildEpisodeSystemPrompt(keepSize: Boolean): String {
            val sizeRule = if (keepSize) {
                "如果原条目包含资源体积（如 4.2GB、850MB），请在净化后的名称末尾以 [4.2GB] 格式保留。"
            } else {
                "去掉资源体积标记，除非同集存在多个版本需要靠体积区分。"
            }
            return "你是影视分集名称整理助手。" +
                "请清洗输入 JSON 数组中的每一条分集名称，去掉重复片名、分辨率、编码、字幕组、扩展名、哈希值与多余括号噪音，" +
                "保留简洁清晰的分集标签（如 第01集、S01E01、01、番外1、正片、2025-01-01）。" +
                "若存在同集多版本，可保留简短区分标签（如 4K、国语、HDR）。" +
                sizeRule +
                "只输出一个与输入数组长度完全相同、顺序完全一致的 JSON 字符串数组，不要输出任何额外说明或代码块。"
        }

        /**
         * 校验并规范化服务地址。同时放行 http 与 https 协议，去除末尾多余斜杠。
         */
        fun normalizeBaseUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val parsed = trimmed.toHttpUrlOrNull() ?: return null
            val scheme = parsed.scheme.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (parsed.host.isBlank()) return null
            return trimmed
        }

        /**
         * 按协议拼接实际请求 Endpoint。
         */
        fun resolveEndpoint(
            protocol: AiProtocol,
            baseUrl: String,
            modelId: String,
        ): String {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val cleanModel = modelId.trim()
            return when (protocol) {
                AiProtocol.OPENAI_CHAT -> {
                    if (cleanBase.endsWith("/chat/completions", ignoreCase = true)) {
                        cleanBase
                    } else {
                        "$cleanBase/chat/completions"
                    }
                }
                AiProtocol.OPENAI_RESPONSES -> {
                    if (cleanBase.endsWith("/responses", ignoreCase = true)) {
                        cleanBase
                    } else {
                        "$cleanBase/responses"
                    }
                }
                AiProtocol.ANTHROPIC_MESSAGES -> {
                    when {
                        cleanBase.endsWith("/messages", ignoreCase = true) -> cleanBase
                        cleanBase.endsWith("/v1", ignoreCase = true) -> "$cleanBase/messages"
                        else -> "$cleanBase/v1/messages"
                    }
                }
                AiProtocol.GOOGLE_GEMINI -> {
                    when {
                        cleanBase.contains(":generateContent", ignoreCase = true) -> cleanBase
                        cleanBase.endsWith("/models", ignoreCase = true) -> "$cleanBase/$cleanModel:generateContent"
                        else -> "$cleanBase/models/$cleanModel:generateContent"
                    }
                }
            }
        }

        internal fun buildRequest(
            protocol: AiProtocol,
            baseUrl: String,
            modelId: String,
            apiKey: String,
            systemPrompt: String,
            userPrompt: String,
            maxTokens: Int,
        ): Request {
            val endpoint = resolveEndpoint(protocol, baseUrl, modelId)
            val parsedUrl = endpoint.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("无法解析请求地址：$endpoint")
            val bodyString = buildRequestBody(protocol, baseUrl, modelId, systemPrompt, userPrompt, maxTokens)
            val builder = Request.Builder()
                .url(parsedUrl)
                .post(bodyString.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")

            when (protocol) {
                AiProtocol.OPENAI_CHAT,
                AiProtocol.OPENAI_RESPONSES,
                -> builder.header("Authorization", "Bearer $apiKey")
                AiProtocol.ANTHROPIC_MESSAGES -> {
                    builder.header("x-api-key", apiKey)
                    builder.header("anthropic-version", ANTHROPIC_VERSION)
                }
                AiProtocol.GOOGLE_GEMINI -> {
                    builder.header("x-goog-api-key", apiKey)
                }
            }
            return builder.build()
        }

        internal fun buildRequestBody(
            protocol: AiProtocol,
            baseUrl: String,
            modelId: String,
            systemPrompt: String,
            userPrompt: String,
            maxTokens: Int,
        ): String {
            val obj: JsonObject = when (protocol) {
                AiProtocol.OPENAI_CHAT -> buildJsonObject {
                    put("model", modelId)
                    put("temperature", 0.1)
                    put("max_tokens", maxTokens)
                    putThinkingOffParams(baseUrl, modelId)
                    putJsonArray("messages") {
                        add(buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        })
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        })
                    }
                }
                AiProtocol.OPENAI_RESPONSES -> buildJsonObject {
                    put("model", modelId)
                    put("instructions", systemPrompt)
                    put("input", userPrompt)
                    put("max_output_tokens", maxTokens)
                    // 商汤 Responses 接口不支持 thinking 字段，关思考走 reasoning.effort=none；
                    // 其他服务商不发，避免严格校验的接口因未知取值报错。
                    if (hostOf(baseUrl).endsWith("sensenova.cn")) {
                        putJsonObject("reasoning") { put("effort", "none") }
                    }
                }
                AiProtocol.ANTHROPIC_MESSAGES -> buildJsonObject {
                    put("model", modelId)
                    put("max_tokens", maxTokens)
                    put("temperature", 0.1)
                    put("system", systemPrompt)
                    putJsonArray("messages") {
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        })
                    }
                }
                AiProtocol.GOOGLE_GEMINI -> buildJsonObject {
                    putJsonObject("systemInstruction") {
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", systemPrompt) })
                        }
                    }
                    putJsonArray("contents") {
                        add(buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                add(buildJsonObject { put("text", userPrompt) })
                            }
                        })
                    }
                    putJsonObject("generationConfig") {
                        put("temperature", 0.1)
                        put("maxOutputTokens", maxTokens)
                    }
                }
            }
            return obj.toString()
        }

        private fun hostOf(baseUrl: String): String =
            baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase().orEmpty()

        /**
         * 标题净化是格式转换类简单任务，不需要模型思考：思考既拖慢批量净化，
         * 又会占用 max_tokens 把正文截断。按服务商各自的非标准参数关思考，
         * 只对已知支持的域名/模型发送，避免未知字段让严格校验的接口报错。
         */
        private fun JsonObjectBuilder.putThinkingOffParams(baseUrl: String, modelId: String) {
            val host = hostOf(baseUrl)
            val model = modelId.trim().lowercase()
            when {
                // 商汤日日新：默认开思考，thinking.type=disabled 或 reasoning_effort=none 均可关闭。
                host.endsWith("sensenova.cn") -> {
                    putJsonObject("thinking") { put("type", "disabled") }
                    put("reasoning_effort", "none")
                }
                // 智谱：thinking 参数仅 GLM-4.5 及以上支持，旧版 glm-4-flash 不发。
                host.endsWith("bigmodel.cn") && isThinkingCapableGlm(model) -> {
                    putJsonObject("thinking") { put("type", "disabled") }
                }
                // 硅基流动 / 阿里云百炼：混合思考的 Qwen3 系用 enable_thinking 布尔开关。
                (host.endsWith("siliconflow.cn") || host.endsWith("aliyuncs.com")) &&
                    model.contains("qwen3") -> {
                    put("enable_thinking", false)
                }
            }
        }

        private fun isThinkingCapableGlm(model: String): Boolean {
            val version = Regex("""glm-(\d+)(?:\.(\d+))?""").find(model) ?: return false
            val major = version.groupValues[1].toIntOrNull() ?: return false
            val minor = version.groupValues[2].toIntOrNull() ?: 0
            return major > 4 || (major == 4 && minor >= 5)
        }

        /**
         * HTTP 成功但解析不到正文时，给出可行动的原因，而不是笼统的解析失败：
         * 优先透传响应体里的 error，其次指出 finish_reason=length 的截断。
         */
        internal fun describeParseFailure(responseBody: String): String {
            val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
                ?: return "未能从模型响应中解析到文本内容"
            val errorMessage = when (val err = root["error"]) {
                is JsonObject -> err["message"]?.let { it as? JsonPrimitive }?.contentOrNull
                is JsonPrimitive -> err.contentOrNull
                else -> null
            }?.takeIf { it.isNotBlank() }?.take(160)
            if (errorMessage != null) {
                return "模型接口返回错误：$errorMessage"
            }
            val finishReason = (root["choices"] as? JsonArray)
                ?.firstOrNull()?.let { it as? JsonObject }
                ?.get("finish_reason")?.let { it as? JsonPrimitive }?.contentOrNull
            return if (finishReason == "length") {
                "模型输出被截断（finish_reason=length），正文为空；思考型模型请关闭思考或调大输出上限"
            } else {
                "未能从模型响应中解析到文本内容"
            }
        }

        internal fun extractResponseText(protocol: AiProtocol, responseBody: String): String? {
            if (responseBody.isBlank()) return null
            val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
                ?: return null
            val text = when (protocol) {
                AiProtocol.OPENAI_CHAT -> extractOpenAiChatText(root)
                AiProtocol.OPENAI_RESPONSES -> extractOpenAiResponsesText(root)
                AiProtocol.ANTHROPIC_MESSAGES -> extractAnthropicText(root)
                AiProtocol.GOOGLE_GEMINI -> extractGeminiText(root)
            }
            return text?.trim()?.takeIf { it.isNotEmpty() }
        }

        private fun extractOpenAiChatText(root: JsonObject): String? {
            val firstChoice = root["choices"]?.let { it as? JsonArray }?.firstOrNull()?.let { it as? JsonObject }
                ?: return null
            val content = firstChoice["message"]?.let { it as? JsonObject }?.get("content") ?: return null
            return when (content) {
                is JsonPrimitive -> content.contentOrNull
                is JsonArray -> content.mapNotNull { elem ->
                    (elem as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                }.joinToString("")
                else -> null
            }
        }

        private fun extractOpenAiResponsesText(root: JsonObject): String? {
            root["output_text"]?.let { it as? JsonPrimitive }?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }

            val outputs = root["output"]?.let { it as? JsonArray } ?: return null
            val parts = mutableListOf<String>()
            for (item in outputs) {
                val contentArray = (item as? JsonObject)?.get("content") as? JsonArray ?: continue
                for (block in contentArray) {
                    val text = (block as? JsonObject)?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull
                    if (!text.isNullOrEmpty()) parts.add(text)
                }
            }
            return parts.joinToString("").takeIf { it.isNotEmpty() }
        }

        private fun extractAnthropicText(root: JsonObject): String? {
            val contentArray = root["content"] as? JsonArray ?: return null
            val parts = mutableListOf<String>()
            for (block in contentArray) {
                val obj = block as? JsonObject ?: continue
                val type = obj["type"]?.let { it as? JsonPrimitive }?.contentOrNull
                if (type != null && type != "text") continue
                val text = obj["text"]?.let { it as? JsonPrimitive }?.contentOrNull
                if (!text.isNullOrEmpty()) parts.add(text)
            }
            return parts.joinToString("").takeIf { it.isNotEmpty() }
        }

        private fun extractGeminiText(root: JsonObject): String? {
            val firstCandidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: return null
            val partsArray = (firstCandidate["content"] as? JsonObject)?.get("parts") as? JsonArray
                ?: return null
            val parts = mutableListOf<String>()
            for (part in partsArray) {
                val text = (part as? JsonObject)?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull
                if (!text.isNullOrEmpty()) parts.add(text)
            }
            return parts.joinToString("").takeIf { it.isNotEmpty() }
        }

        /**
         * 容错解析模型返回的 JSON 字符串数组：支持裸数组、Markdown 代码块包裹、以及常见包装对象。
         */
        internal fun parseStringArray(rawText: String, expectedSize: Int): List<String>? {
            if (expectedSize <= 0) return emptyList()
            val stripped = stripCodeFence(rawText).trim()
            val candidates = mutableListOf(stripped)

            val firstBracket = stripped.indexOf('[')
            val lastBracket = stripped.lastIndexOf(']')
            if (firstBracket in 0 until lastBracket) {
                candidates.add(stripped.substring(firstBracket, lastBracket + 1))
            }

            val firstBrace = stripped.indexOf('{')
            val lastBrace = stripped.lastIndexOf('}')
            if (firstBrace in 0 until lastBrace) {
                candidates.add(stripped.substring(firstBrace, lastBrace + 1))
            }

            for (candidate in candidates) {
                val parsed = runCatching { json.parseToJsonElement(candidate) }.getOrNull() ?: continue
                val array = extractArrayElement(parsed) ?: continue
                if (array.size != expectedSize) continue
                val items = array.mapNotNull { elem ->
                    (elem as? JsonPrimitive)?.contentOrNull
                        ?.replace(Regex("[\\r\\n]+"), " ")
                        ?.replace(Regex("\\s{2,}"), " ")
                        ?.trim()
                }
                if (items.size == expectedSize) return items
            }
            return null
        }

        private fun extractArrayElement(element: JsonElement): JsonArray? = when (element) {
            is JsonArray -> element
            is JsonObject -> {
                listOf("items", "results", "titles", "data", "episodes")
                    .firstNotNullOfOrNull { key -> element[key] as? JsonArray }
            }
            else -> null
        }

        private fun stripCodeFence(text: String): String {
            var s = text.trim()
            if (s.startsWith("```")) {
                val firstNewline = s.indexOf('\n')
                if (firstNewline >= 0) {
                    s = s.substring(firstNewline + 1)
                }
                if (s.endsWith("```")) {
                    s = s.removeSuffix("```")
                }
            }
            return s.trim()
        }

        private fun formatHttpError(code: Int, body: String): String {
            val apiMsg = runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                when (val err = root["error"]) {
                    is JsonObject -> err["message"]?.let { it as? JsonPrimitive }?.contentOrNull
                    is JsonPrimitive -> err.contentOrNull
                    else -> root["message"]?.let { it as? JsonPrimitive }?.contentOrNull
                }
            }.getOrNull()?.takeIf { it.isNotBlank() }?.take(160)

            val hint = when (code) {
                401 -> "API Key 无效或未授权"
                403 -> "无权限访问该模型或接口"
                404 -> "接口路径或模型不存在"
                429 -> "请求过于频繁或额度不足"
                in 500..599 -> "服务端异常"
                else -> "请求异常"
            }
            return if (apiMsg != null) "HTTP $code（$hint）：$apiMsg" else "HTTP $code：$hint"
        }
    }
}
