package com.mewbox.tv.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.sync.RemoteSyncStorage
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.bean.SyncState
import com.mewbox.tv.bean.WebDavConfig
import com.mewbox.tv.domain.sync.SyncCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface WebDavTestStatus {
    data object Idle : WebDavTestStatus
    data object Testing : WebDavTestStatus
    data class Success(val message: String) : WebDavTestStatus
    data class Error(val message: String) : WebDavTestStatus
}

data class WebDavSettingsUiState(
    val loaded: Boolean = false,
    val enabled: Boolean = false,
    val serverUrl: String = WebDavConfig.DEFAULT_SERVER_URL,
    val username: String = "",
    val password: String = "",
    val remoteDir: String = WebDavConfig.DEFAULT_REMOTE_DIR,
    val autoSync: Boolean = true,
    val syncPlaybackHistory: Boolean = true,
    val savedConfig: WebDavConfig = WebDavConfig(),
    val testStatus: WebDavTestStatus = WebDavTestStatus.Idle,
    val syncState: SyncState = SyncState(),
    val saving: Boolean = false,
    val message: String? = null,
) {
    val hasChanges: Boolean
        get() = loaded && (
            enabled != savedConfig.enabled ||
                serverUrl.trim() != savedConfig.serverUrl.trim() ||
                username.trim() != savedConfig.username.trim() ||
                password != savedConfig.password ||
                WebDavConfigRepository.normalizeRemoteDir(remoteDir) !=
                WebDavConfigRepository.normalizeRemoteDir(savedConfig.remoteDir) ||
                autoSync != savedConfig.autoSync ||
                syncPlaybackHistory != savedConfig.syncPlaybackHistory
            )
}

@HiltViewModel
class WebDavSettingsViewModel @Inject constructor(
    private val configRepository: WebDavConfigRepository,
    private val remoteSyncStorage: RemoteSyncStorage,
    private val syncCoordinator: SyncCoordinator,
) : ViewModel() {

    private val _uiState = MutableStateFlow(WebDavSettingsUiState())
    val uiState: StateFlow<WebDavSettingsUiState> = _uiState.asStateFlow()

    private var testJob: Job? = null

    init {
        viewModelScope.launch {
            val initial = configRepository.getConfig()
            _uiState.update {
                it.copy(
                    loaded = true,
                    enabled = initial.enabled,
                    serverUrl = initial.serverUrl,
                    username = initial.username,
                    password = initial.password,
                    remoteDir = initial.remoteDir,
                    autoSync = initial.autoSync,
                    syncPlaybackHistory = initial.syncPlaybackHistory,
                    savedConfig = initial,
                )
            }
        }
        viewModelScope.launch {
            syncCoordinator.state.collect { sync ->
                _uiState.update { it.copy(syncState = sync) }
            }
        }
    }

    fun onEnabledChange(enabled: Boolean) {
        _uiState.update { it.copy(enabled = enabled) }
    }

    fun onServerUrlChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(serverUrl = value, testStatus = WebDavTestStatus.Idle) }
    }

    fun onUsernameChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(username = value, testStatus = WebDavTestStatus.Idle) }
    }

    fun onPasswordChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(password = value, testStatus = WebDavTestStatus.Idle) }
    }

    fun onRemoteDirChange(value: String) {
        testJob?.cancel()
        _uiState.update { it.copy(remoteDir = value, testStatus = WebDavTestStatus.Idle) }
    }

    fun onAutoSyncChange(autoSync: Boolean) {
        _uiState.update { it.copy(autoSync = autoSync) }
    }

    fun onSyncPlaybackHistoryChange(enabled: Boolean) {
        _uiState.update { it.copy(syncPlaybackHistory = enabled) }
    }

    fun testConnection() {
        val snap = _uiState.value
        if (snap.testStatus is WebDavTestStatus.Testing) return
        val candidate = buildCandidateConfig(snap)
        if (!candidate.isConfigured) {
            _uiState.update {
                it.copy(testStatus = WebDavTestStatus.Error("请先填写服务器地址、用户名与应用专用密码"))
            }
            return
        }
        _uiState.update { it.copy(testStatus = WebDavTestStatus.Testing) }
        testJob = viewModelScope.launch {
            val result = remoteSyncStorage.testConnection(candidate)
            _uiState.update { state ->
                val status = result.fold(
                    onSuccess = { msg -> WebDavTestStatus.Success(msg) },
                    onFailure = { err -> WebDavTestStatus.Error(err.message ?: "连接失败") },
                )
                state.copy(testStatus = status)
            }
        }
    }

    fun save() {
        val snap = _uiState.value
        if (snap.saving) return
        viewModelScope.launch {
            _uiState.update { it.copy(saving = true) }
            val normalized = persistForm(snap)
            _uiState.update {
                it.copy(
                    enabled = normalized.enabled,
                    serverUrl = normalized.serverUrl,
                    username = normalized.username,
                    password = normalized.password,
                    remoteDir = normalized.remoteDir,
                    autoSync = normalized.autoSync,
                    syncPlaybackHistory = normalized.syncPlaybackHistory,
                    savedConfig = normalized,
                    saving = false,
                    message = "WebDAV 配置已保存",
                )
            }
        }
    }

    fun syncNow() {
        val snap = _uiState.value
        if (snap.syncState.isSyncing) return
        viewModelScope.launch {
            if (snap.hasChanges) {
                val normalized = persistForm(snap)
                _uiState.update {
                    it.copy(
                        remoteDir = normalized.remoteDir,
                        savedConfig = normalized,
                    )
                }
            }
            val result = syncCoordinator.syncNow()
            _uiState.update {
                it.copy(
                    message = result.getOrElse { err -> err.message ?: "同步失败" },
                )
            }
        }
    }

    fun forceUpload() {
        val snap = _uiState.value
        if (snap.syncState.isSyncing) return
        viewModelScope.launch {
            if (snap.hasChanges) {
                val normalized = persistForm(snap)
                _uiState.update { it.copy(remoteDir = normalized.remoteDir, savedConfig = normalized) }
            }
            val result = syncCoordinator.forceSync(SyncCoordinator.ForceDirection.Upload)
            _uiState.update {
                it.copy(message = result.getOrElse { err -> err.message ?: "强制上传失败" })
            }
        }
    }

    fun forceRestore() {
        val snap = _uiState.value
        if (snap.syncState.isSyncing) return
        viewModelScope.launch {
            if (snap.hasChanges) {
                val normalized = persistForm(snap)
                _uiState.update { it.copy(remoteDir = normalized.remoteDir, savedConfig = normalized) }
            }
            val result = syncCoordinator.forceSync(SyncCoordinator.ForceDirection.Restore)
            _uiState.update {
                it.copy(message = result.getOrElse { err -> err.message ?: "强制恢复失败" })
            }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private suspend fun persistForm(snap: WebDavSettingsUiState): WebDavConfig {
        val candidate = buildCandidateConfig(snap)
        configRepository.saveConfig(candidate)
        return candidate
    }

    private fun buildCandidateConfig(snap: WebDavSettingsUiState): WebDavConfig = WebDavConfig(
        enabled = snap.enabled,
        serverUrl = snap.serverUrl.trim().ifBlank { WebDavConfig.DEFAULT_SERVER_URL },
        username = snap.username.trim(),
        password = snap.password,
        remoteDir = WebDavConfigRepository.normalizeRemoteDir(snap.remoteDir),
        autoSync = snap.autoSync,
        syncPlaybackHistory = snap.syncPlaybackHistory,
    )
}
