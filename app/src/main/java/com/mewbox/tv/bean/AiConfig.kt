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

/** AI 大模型与标题净化配置 */
data class AiConfig(
    val protocol: AiProtocol = AiProtocol.OPENAI_CHAT,
    val baseUrl: String = "",
    val modelId: String = "",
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

/** AI 标题净化运行状态（仅在开启净化且配置了远程模型时展示） */
sealed interface AiPurifyStatus {
    data object Hidden : AiPurifyStatus
    data object Running : AiPurifyStatus
    data class Success(
        val fromCache: Boolean = false,
        val partial: Boolean = false,
        val failureReason: String? = null,
    ) : AiPurifyStatus
    data class Fallback(val reason: String? = null) : AiPurifyStatus
}
