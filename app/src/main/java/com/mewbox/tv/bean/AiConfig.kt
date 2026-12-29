package com.mewbox.tv.bean

/** 大模型接口协议类型 */
enum class AiProtocol(
    val storageValue: String,
    val displayName: String,
) {
    OPENAI_CHAT("openai_chat", "OpenAI Chat Completions"),
    OPENAI_RESPONSES("openai_responses", "OpenAI Responses"),
    ANTHROPIC_MESSAGES("anthropic_messages", "Anthropic Messages"),
    GOOGLE_GEMINI("google_gemini", "Google Gemini"),
    ;

    companion object {
        fun fromStorage(value: String?): AiProtocol =
            entries.firstOrNull { it.storageValue == value } ?: OPENAI_CHAT
    }
}

/** 常用大模型 API 提供商预设 */
enum class AiProvider(
    val storageValue: String,
    val displayName: String,
    val defaultProtocol: AiProtocol,
    val defaultBaseUrl: String,
    val defaultModelId: String,
) {
    OPENAI(
        storageValue = "openai",
        displayName = "OpenAI",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModelId = "gpt-4o-mini",
    ),
    DEEPSEEK(
        storageValue = "deepseek",
        displayName = "DeepSeek",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModelId = "deepseek-chat",
    ),
    GEMINI(
        storageValue = "gemini",
        displayName = "Google Gemini",
        defaultProtocol = AiProtocol.GOOGLE_GEMINI,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModelId = "gemini-2.5-flash",
    ),
    ANTHROPIC(
        storageValue = "anthropic",
        displayName = "Anthropic",
        defaultProtocol = AiProtocol.ANTHROPIC_MESSAGES,
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModelId = "claude-haiku-4-5",
    ),
    SILICONFLOW(
        storageValue = "siliconflow",
        displayName = "硅基流动",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "https://api.siliconflow.cn/v1",
        defaultModelId = "Qwen/Qwen2.5-7B-Instruct",
    ),
    DASHSCOPE(
        storageValue = "dashscope",
        displayName = "通义千问",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModelId = "qwen-turbo",
    ),
    ZHIPU(
        storageValue = "zhipu",
        displayName = "智谱 GLM",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModelId = "glm-4-flash",
    ),
    CUSTOM(
        storageValue = "custom",
        displayName = "自定义",
        defaultProtocol = AiProtocol.OPENAI_CHAT,
        defaultBaseUrl = "",
        defaultModelId = "",
    ),
    ;

    companion object {
        fun fromStorage(value: String?): AiProvider =
            entries.firstOrNull { it.storageValue == value } ?: OPENAI
    }
}

/** AI 大模型与标题净化配置 */
data class AiConfig(
    val provider: AiProvider = AiProvider.OPENAI,
    val protocol: AiProtocol = AiProtocol.OPENAI_CHAT,
    val baseUrl: String = AiProvider.OPENAI.defaultBaseUrl,
    val modelId: String = AiProvider.OPENAI.defaultModelId,
    val apiKey: String = "",
    val episodePurifyEnabled: Boolean = false,
    val keepResourceSize: Boolean = false,
    val searchTitlePurifyEnabled: Boolean = false,
) {
    /** 是否具备发起远程大模型请求所需的完整配置 */
    val hasRemoteModel: Boolean
        get() = apiKey.isNotBlank() && baseUrl.isNotBlank() && modelId.isNotBlank()

    /** 用于区分缓存的模型指纹（协议 + 地址 + 模型 ID） */
    val modelFingerprint: String
        get() = "${protocol.storageValue}|${baseUrl.trim().trimEnd('/')}|${modelId.trim()}"
}
