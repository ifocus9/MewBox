package com.mewbox.tv.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.ai.AiClient
import com.mewbox.tv.api.ai.AiConfigRepository
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import com.mewbox.tv.bean.AiProvider
import com.mewbox.tv.domain.ai.TitlePurificationService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AiTestStatus {
    data object Idle : AiTestStatus
    data object Testing : AiTestStatus
    data class Success(val message: String) : AiTestStatus
    data class Error(val message: String) : AiTestStatus
}

data class AiSettingsUiState(
    val loaded: Boolean = false,
    val provider: AiProvider = AiProvider.OPENAI,
    val protocol: AiProtocol = AiProtocol.OPENAI_CHAT,
    val baseUrl: String = AiProvider.OPENAI.defaultBaseUrl,
    val modelId: String = AiProvider.OPENAI.defaultModelId,
    val apiKey: String = "",
    val episodePurifyEnabled: Boolean = false,
    val keepResourceSize: Boolean = false,
    val searchTitlePurifyEnabled: Boolean = false,
    val savedConfig: AiConfig = AiConfig(),
    val testStatus: AiTestStatus = AiTestStatus.Idle,
    val cacheCount: Int = 0,
    val saving: Boolean = false,
    val savedAndExit: Boolean = false,
    val message: String? = null,
) {
    val hasChanges: Boolean
        get() = loaded && (
            provider != savedConfig.provider ||
                protocol != savedConfig.protocol ||
                baseUrl.trim() != savedConfig.baseUrl.trim() ||
                modelId.trim() != savedConfig.modelId.trim() ||
                apiKey.trim() != savedConfig.apiKey.trim() ||
                episodePurifyEnabled != savedConfig.episodePurifyEnabled ||
                keepResourceSize != savedConfig.keepResourceSize ||
                searchTitlePurifyEnabled != savedConfig.searchTitlePurifyEnabled
            )
}

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val aiConfigRepository: AiConfigRepository,
    private val aiClient: AiClient,
    private val titlePurificationService: TitlePurificationService,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiSettingsUiState())
    val uiState: StateFlow<AiSettingsUiState> = _uiState.asStateFlow()

    private var testJob: Job? = null

    init {
        viewModelScope.launch {
            val config = aiConfigRepository.getConfig()
            val cacheCount = titlePurificationService.getCacheCount()
            _uiState.update {
                it.copy(
                    loaded = true,
                    provider = config.provider,
                    protocol = config.protocol,
                    baseUrl = config.baseUrl,
                    modelId = config.modelId,
                    apiKey = config.apiKey,
                    episodePurifyEnabled = config.episodePurifyEnabled,
                    keepResourceSize = config.keepResourceSize,
                    searchTitlePurifyEnabled = config.searchTitlePurifyEnabled,
                    savedConfig = config,
                    cacheCount = cacheCount,
                )
            }
        }
    }

    fun onProviderSelected(provider: AiProvider) {
        testJob?.cancel()
        _uiState.update { state ->
            if (provider == AiProvider.CUSTOM) {
                state.copy(provider = provider, testStatus = AiTestStatus.Idle)
            } else {
                state.copy(
                    provider = provider,
                    protocol = provider.defaultProtocol,
                    baseUrl = provider.defaultBaseUrl,
                    modelId = provider.defaultModelId,
                    testStatus = AiTestStatus.Idle,
                )
            }
        }
    }

    fun onProtocolSelected(protocol: AiProtocol) {
        testJob?.cancel()
        _uiState.update { it.copy(protocol = protocol, testStatus = AiTestStatus.Idle) }
    }

    fun onBaseUrlChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(baseUrl = value, testStatus = AiTestStatus.Idle) }
    }

    fun onModelIdChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(modelId = value, testStatus = AiTestStatus.Idle) }
    }

    fun onApiKeyChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(apiKey = value, testStatus = AiTestStatus.Idle) }
    }

    fun onEpisodePurifyChange(enabled: Boolean) {
        _uiState.update { it.copy(episodePurifyEnabled = enabled) }
    }

    fun onKeepResourceSizeChange(enabled: Boolean) {
        _uiState.update { it.copy(keepResourceSize = enabled) }
    }

    fun onSearchTitlePurifyChange(enabled: Boolean) {
        _uiState.update { it.copy(searchTitlePurifyEnabled = enabled) }
    }

    fun testConnection() {
        val snapshot = _uiState.value
        if (snapshot.testStatus is AiTestStatus.Testing) return
        val draft = snapshot.toDraftConfig()
        if (AiClient.normalizeBaseUrl(draft.baseUrl) == null) {
            _uiState.update {
                it.copy(testStatus = AiTestStatus.Error("请输入合法的 HTTP 或 HTTPS 服务地址"))
            }
            return
        }
        if (draft.modelId.isEmpty()) {
            _uiState.update { it.copy(testStatus = AiTestStatus.Error("请先填写模型 ID")) }
            return
        }
        if (draft.apiKey.isEmpty()) {
            _uiState.update { it.copy(testStatus = AiTestStatus.Error("请先填写 API Key")) }
            return
        }

        _uiState.update { it.copy(testStatus = AiTestStatus.Testing) }
        testJob = viewModelScope.launch {
            val result = aiClient.testConnection(draft)
            _uiState.update { state ->
                val status = result.fold(
                    onSuccess = { msg -> AiTestStatus.Success(msg) },
                    onFailure = { err -> AiTestStatus.Error(err.message ?: "连接失败") },
                )
                state.copy(testStatus = status)
            }
        }
    }

    fun clearPurifyCache() {
        viewModelScope.launch {
            val cleared = titlePurificationService.clearCache()
            val msg = if (cleared > 0) "已清除 $cleared 条净化缓存" else "净化缓存已是空的"
            _uiState.update { it.copy(cacheCount = 0, message = msg) }
        }
    }

    fun save() {
        val snapshot = _uiState.value
        if (snapshot.saving) return
        val draft = snapshot.toDraftConfig()
        if (draft.baseUrl.isNotEmpty() && AiClient.normalizeBaseUrl(draft.baseUrl) == null) {
            _uiState.update { it.copy(message = "服务地址无效，请输入合法的 HTTP 或 HTTPS 地址") }
            return
        }
        if (draft.apiKey.isNotEmpty() && draft.baseUrl.isEmpty()) {
            _uiState.update { it.copy(message = "已填写 API Key，请填写服务地址") }
            return
        }
        if (draft.apiKey.isNotEmpty() && draft.modelId.isEmpty()) {
            _uiState.update { it.copy(message = "已填写 API Key，请填写模型 ID") }
            return
        }

        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            aiConfigRepository.saveConfig(draft)
            _uiState.update {
                it.copy(
                    provider = draft.provider,
                    protocol = draft.protocol,
                    baseUrl = draft.baseUrl,
                    modelId = draft.modelId,
                    apiKey = draft.apiKey,
                    episodePurifyEnabled = draft.episodePurifyEnabled,
                    keepResourceSize = draft.keepResourceSize,
                    searchTitlePurifyEnabled = draft.searchTitlePurifyEnabled,
                    savedConfig = draft,
                    saving = false,
                    savedAndExit = true,
                    message = "AI 设置已保存",
                )
            }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    fun consumeSavedAndExit() {
        _uiState.update { it.copy(savedAndExit = false) }
    }

    private fun AiSettingsUiState.toDraftConfig(): AiConfig = AiConfig(
        provider = provider,
        protocol = protocol,
        baseUrl = baseUrl.trim(),
        modelId = modelId.trim(),
        apiKey = apiKey.trim(),
        episodePurifyEnabled = episodePurifyEnabled,
        keepResourceSize = keepResourceSize,
        searchTitlePurifyEnabled = searchTitlePurifyEnabled,
    )
}
