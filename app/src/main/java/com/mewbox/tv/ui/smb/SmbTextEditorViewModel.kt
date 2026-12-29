package com.mewbox.tv.ui.smb

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.domain.smb.SmbRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SmbTextEditorUiState(
    val shareName: String = "",
    val filePath: String = "",
    val fileName: String = "",
    val initialContent: String = "",
    val content: String = "",
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val hasSavedAtLeastOnce: Boolean = false,
) {
    val hasUnsavedChanges: Boolean
        get() = !loading && !loadFailed && content != initialContent
}

@HiltViewModel
class SmbTextEditorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val smbRepository: SmbRepository,
) : ViewModel() {

    private val connectionId: String = Uri.decode(savedStateHandle.get<String>("connectionId").orEmpty())
    private val shareName: String = Uri.decode(savedStateHandle.get<String>("share").orEmpty())
    private val filePath: String = Uri.decode(savedStateHandle.get<String>("path").orEmpty())
    private val isNew: Boolean = savedStateHandle.get<Boolean>("isNew") ?: false

    private val fileName: String = filePath.substringAfterLast('\\').substringAfterLast('/').ifBlank { filePath }

    private val _uiState = MutableStateFlow(
        SmbTextEditorUiState(
            shareName = shareName,
            filePath = filePath,
            fileName = fileName,
            loading = !isNew,
        ),
    )
    val uiState: StateFlow<SmbTextEditorUiState> = _uiState.asStateFlow()

    init {
        if (!isNew) {
            loadContent()
        }
    }

    fun loadContent() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadFailed = false, error = null) }
            runCatching {
                smbRepository.readTextFile(connectionId, shareName, filePath)
            }.onSuccess { text ->
                _uiState.update {
                    it.copy(
                        initialContent = text,
                        content = text,
                        loading = false,
                        loadFailed = false,
                        error = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        loading = false,
                        loadFailed = true,
                        error = err.message ?: "读取文件失败",
                    )
                }
            }
        }
    }

    fun updateContent(newContent: String) {
        _uiState.update { it.copy(content = newContent, error = null) }
    }

    fun save() {
        val current = _uiState.value
        if (current.loading || current.loadFailed || current.saving) return
        _uiState.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            runCatching {
                smbRepository.writeTextFile(connectionId, shareName, filePath, current.content)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        initialContent = current.content,
                        saving = false,
                        error = null,
                        message = "已保存 ${current.fileName}",
                        hasSavedAtLeastOnce = true,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        saving = false,
                        error = err.message ?: "保存失败",
                    )
                }
            }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
