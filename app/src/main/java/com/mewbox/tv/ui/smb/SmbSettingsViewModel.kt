package com.mewbox.tv.ui.smb

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbDiscoveredHost
import com.mewbox.tv.domain.smb.SmbRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

sealed interface SmbTestStatus {
    data object Idle : SmbTestStatus
    data object Testing : SmbTestStatus
    data class Success(val message: String) : SmbTestStatus
    data class Error(val message: String) : SmbTestStatus
}

data class SmbConnectionDraft(
    val id: String? = null,
    val name: String = "",
    val host: String = "",
    val portText: String = SmbConnectionConfig.DEFAULT_PORT.toString(),
    val shareName: String = "",
    val domain: String = "",
    val username: String = "",
    val password: String = "",
    val isGuest: Boolean = false,
) {
    fun toConfig(): SmbConnectionConfig {
        val port = portText.trim().toIntOrNull()?.takeIf { it in 1..65535 }
            ?: SmbConnectionConfig.DEFAULT_PORT
        return SmbConnectionConfig(
            id = id ?: UUID.randomUUID().toString(),
            name = name.trim(),
            host = host.trim(),
            port = port,
            shareName = shareName.trim().trim('/', '\\'),
            domain = domain.trim(),
            username = if (isGuest) "" else username.trim(),
            password = if (isGuest) "" else password,
            isGuest = isGuest,
        )
    }

    companion object {
        fun fromConfig(config: SmbConnectionConfig): SmbConnectionDraft = SmbConnectionDraft(
            id = config.id,
            name = config.name,
            host = config.host,
            portText = config.port.toString(),
            shareName = config.shareName,
            domain = config.domain,
            username = config.username,
            password = config.password,
            isGuest = config.isGuest,
        )
    }
}

data class SmbSettingsUiState(
    val connections: List<SmbConnectionConfig> = emptyList(),
    val discoveredHosts: List<SmbDiscoveredHost> = emptyList(),
    val isScanning: Boolean = false,
    val testStatus: SmbTestStatus = SmbTestStatus.Idle,
    val saving: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class SmbSettingsViewModel @Inject constructor(
    private val smbRepository: SmbRepository,
) : ViewModel() {

    private val discoveredFlow = MutableStateFlow<List<SmbDiscoveredHost>>(emptyList())
    private val scanningFlow = MutableStateFlow(false)
    private val testStatusFlow = MutableStateFlow<SmbTestStatus>(SmbTestStatus.Idle)
    private val savingFlow = MutableStateFlow(false)
    private val messageFlow = MutableStateFlow<String?>(null)

    private var scanJob: Job? = null

    val uiState: StateFlow<SmbSettingsUiState> = combine(
        smbRepository.connectionsFlow,
        discoveredFlow,
        scanningFlow,
        testStatusFlow,
        combine(savingFlow, messageFlow) { saving, message -> saving to message },
    ) { connections, discovered, scanning, testStatus, (saving, message) ->
        SmbSettingsUiState(
            connections = connections,
            discoveredHosts = discovered,
            isScanning = scanning,
            testStatus = testStatus,
            saving = saving,
            message = message,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        SmbSettingsUiState(),
    )

    fun startScan() {
        if (scanningFlow.value) return
        scanningFlow.value = true
        discoveredFlow.value = emptyList()
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            try {
                smbRepository.scanLanHosts().collect { hosts ->
                    discoveredFlow.value = hosts
                }
            } finally {
                scanningFlow.value = false
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        scanningFlow.value = false
    }

    fun testConnection(draft: SmbConnectionDraft) {
        if (testStatusFlow.value == SmbTestStatus.Testing) return
        val host = draft.host.trim()
        if (host.isEmpty()) {
            testStatusFlow.value = SmbTestStatus.Error("请先填写主机地址")
            return
        }
        testStatusFlow.value = SmbTestStatus.Testing
        viewModelScope.launch {
            val config = draft.toConfig()
            smbRepository.testConnection(config)
                .onSuccess { shares ->
                    val detail = when {
                        config.shareName.isNotBlank() -> "连接成功，共享「${config.shareName}」可正常访问"
                        shares.isNotEmpty() -> "连接成功，发现 ${shares.size} 个共享：${shares.take(4).joinToString("、")}"
                        else -> "认证成功（服务器未开放共享列表枚举，进入后可手动输入共享名）"
                    }
                    testStatusFlow.value = SmbTestStatus.Success(detail)
                }
                .onFailure { err ->
                    testStatusFlow.value = SmbTestStatus.Error(err.message ?: "连接失败，请检查地址与账号")
                }
        }
    }

    fun resetTestStatus() {
        testStatusFlow.value = SmbTestStatus.Idle
    }

    fun saveConnection(draft: SmbConnectionDraft, onSaved: () -> Unit) {
        if (savingFlow.value) return
        if (draft.host.trim().isEmpty()) {
            messageFlow.value = "请填写主机 IP 或名称"
            return
        }
        savingFlow.value = true
        viewModelScope.launch {
            try {
                smbRepository.upsertConnection(draft.toConfig())
                messageFlow.value = "已保存 SMB 设备"
                onSaved()
            } catch (e: Exception) {
                messageFlow.value = "保存失败：${e.message}"
            } finally {
                savingFlow.value = false
            }
        }
    }

    fun deleteConnection(id: String) {
        viewModelScope.launch {
            smbRepository.deleteConnection(id)
            messageFlow.value = "已删除连接"
        }
    }

    fun consumeMessage() {
        messageFlow.value = null
    }

    override fun onCleared() {
        super.onCleared()
        stopScan()
    }
}
