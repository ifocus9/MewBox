package com.mewbox.tv.ui.smb

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.smb.SmbClientManager
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbFileItem
import com.mewbox.tv.bean.SmbFileType
import com.mewbox.tv.bean.SmbSortMode
import com.mewbox.tv.bean.SmbTransferTask
import com.mewbox.tv.domain.smb.SmbRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SmbBrowserUiState(
    val connection: SmbConnectionConfig? = null,
    val currentShare: String = "",
    val currentPath: String = "",
    val shares: List<String> = emptyList(),
    val items: List<SmbFileItem> = emptyList(),
    val sortMode: SmbSortMode = SmbSortMode.NAME_ASC,
    val videoOnly: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val transferTasks: List<SmbTransferTask> = emptyList(),
    val message: String? = null,
) {
    val canNavigateUp: Boolean
        get() = currentPath.isNotEmpty() || (currentShare.isNotEmpty() && connection?.shareName.isNullOrBlank())

    val filteredAndSortedItems: List<SmbFileItem>
        get() {
            val base = if (videoOnly) {
                items.filter { it.isDirectory || it.fileType == SmbFileType.VIDEO }
            } else {
                items
            }
            val comparator = when (sortMode) {
                SmbSortMode.NAME_ASC -> compareBy<SmbFileItem> { !it.isDirectory }.thenBy { it.name.lowercase() }
                SmbSortMode.TIME_DESC -> compareBy<SmbFileItem> { !it.isDirectory }.thenByDescending { it.lastModifiedMs }
                SmbSortMode.SIZE_DESC -> compareBy<SmbFileItem> { !it.isDirectory }.thenByDescending { it.size }
            }
            return base.sortedWith(comparator)
        }
}

@HiltViewModel
class SmbBrowserViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val smbRepository: SmbRepository,
) : ViewModel() {

    val connectionId: String = Uri.decode(savedStateHandle.get<String>("connectionId").orEmpty())

    private val internalState = MutableStateFlow(SmbBrowserUiState(loading = true))

    val uiState: StateFlow<SmbBrowserUiState> = combine(
        internalState,
        smbRepository.transferTasks,
    ) { state, tasks ->
        state.copy(transferTasks = tasks)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        SmbBrowserUiState(loading = true),
    )

    init {
        loadInitial()
    }

    private fun loadInitial() {
        viewModelScope.launch {
            internalState.update { it.copy(loading = true, error = null) }
            val config = smbRepository.getConnection(connectionId)
            if (config == null) {
                internalState.update { it.copy(loading = false, error = "找不到该 SMB 连接配置") }
                return@launch
            }
            internalState.update { it.copy(connection = config) }
            val fixedShare = config.shareName.trim().trim('/', '\\')
            val lastLocation = smbRepository.getLastLocation(connectionId)
            if (fixedShare.isNotEmpty()) {
                val targetPath = if (lastLocation?.shareName == fixedShare) lastLocation.path else ""
                if (targetPath.isNotEmpty()) {
                    loadDirectory(fixedShare, targetPath, fallbackToRootOnError = true)
                } else {
                    openShare(fixedShare)
                }
            } else if (lastLocation != null && lastLocation.shareName.isNotEmpty()) {
                loadDirectory(lastLocation.shareName, lastLocation.path, fallbackToRootOnError = true)
            } else {
                loadShares()
            }
        }
    }

    fun refresh() {
        val current = internalState.value
        if (current.currentShare.isEmpty()) {
            loadShares()
        } else {
            loadDirectory(current.currentShare, current.currentPath)
        }
    }

    private fun loadShares() {
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    currentShare = "",
                    currentPath = "",
                    items = emptyList(),
                    loading = true,
                    error = null,
                )
            }
            runCatching { smbRepository.listShares(connectionId) }
                .onSuccess { shares ->
                    smbRepository.clearLastLocation(connectionId)
                    internalState.update {
                        it.copy(shares = shares, loading = false)
                    }
                }
                .onFailure { err ->
                    internalState.update {
                        it.copy(loading = false, error = err.message ?: "连接失败，请检查网络或账号")
                    }
                }
        }
    }

    fun openShare(shareName: String) {
        val cleanShare = shareName.trim().trim('/', '\\')
        if (cleanShare.isEmpty()) return
        loadDirectory(cleanShare, "")
    }

    fun openDirectory(path: String) {
        val share = internalState.value.currentShare
        if (share.isEmpty()) return
        loadDirectory(share, path)
    }

    fun navigateUp(): Boolean {
        val current = internalState.value
        if (current.currentPath.isNotEmpty()) {
            val parent = SmbClientManager.parentSmbPath(current.currentPath)
            loadDirectory(current.currentShare, parent)
            return true
        }
        if (current.currentShare.isNotEmpty() && current.connection?.shareName.isNullOrBlank()) {
            loadShares()
            return true
        }
        return false
    }

    fun navigateToRootShares() {
        if (internalState.value.connection?.shareName.isNullOrBlank()) {
            loadShares()
        } else {
            loadDirectory(internalState.value.currentShare, "")
        }
    }

    private fun loadDirectory(
        shareName: String,
        path: String,
        fallbackToRootOnError: Boolean = false,
    ) {
        viewModelScope.launch {
            val normalizedPath = SmbClientManager.normalizeSmbPath(path)
            internalState.update {
                it.copy(
                    currentShare = shareName,
                    currentPath = normalizedPath,
                    loading = true,
                    error = null,
                )
            }
            runCatching { smbRepository.listDirectory(connectionId, shareName, normalizedPath) }
                .onSuccess { items ->
                    smbRepository.saveLastLocation(connectionId, shareName, normalizedPath)
                    internalState.update {
                        it.copy(items = items, loading = false)
                    }
                }
                .onFailure { err ->
                    if (fallbackToRootOnError) {
                        smbRepository.clearLastLocation(connectionId)
                        val fixedShare = internalState.value.connection?.shareName?.trim()?.trim('/', '\\').orEmpty()
                        if (fixedShare.isNotEmpty()) {
                            loadDirectory(fixedShare, "", fallbackToRootOnError = false)
                        } else {
                            loadShares()
                        }
                    } else {
                        internalState.update {
                            it.copy(loading = false, error = err.message ?: "读取目录失败")
                        }
                    }
                }
        }
    }

    fun setSortMode(mode: SmbSortMode) {
        internalState.update { it.copy(sortMode = mode) }
    }

    fun toggleVideoOnly() {
        internalState.update { it.copy(videoOnly = !it.videoOnly) }
    }

    fun downloadDefault(item: SmbFileItem) {
        val share = internalState.value.currentShare
        if (share.isEmpty() || item.isDirectory) return
        internalState.update { it.copy(message = "开始下载 ${item.name}") }
        smbRepository.downloadToDefaultFolder(connectionId, share, item) { result ->
            result.onSuccess { savedHint ->
                internalState.update { it.copy(message = "已保存至 $savedHint") }
            }.onFailure { err ->
                internalState.update { it.copy(message = "下载失败：${err.message}") }
            }
        }
    }

    fun downloadSaveAs(item: SmbFileItem, targetUri: Uri) {
        val share = internalState.value.currentShare
        if (share.isEmpty() || item.isDirectory) return
        internalState.update { it.copy(message = "开始保存 ${item.name}") }
        smbRepository.downloadToUri(connectionId, share, item, targetUri) { result ->
            result.onSuccess { savedHint ->
                internalState.update { it.copy(message = "已保存：$savedHint") }
            }.onFailure { err ->
                internalState.update { it.copy(message = "保存失败：${err.message}") }
            }
        }
    }

    fun uploadFiles(uris: List<Uri>) {
        val current = internalState.value
        if (current.currentShare.isEmpty() || uris.isEmpty()) return
        internalState.update { it.copy(message = "已加入 ${uris.size} 个上传任务") }
        smbRepository.uploadFromUris(
            connectionId = connectionId,
            shareName = current.currentShare,
            remoteDirPath = current.currentPath,
            uris = uris,
        ) {
            refresh()
        }
    }

    fun createFolder(folderName: String) {
        val current = internalState.value
        if (current.currentShare.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                smbRepository.createDirectory(connectionId, current.currentShare, current.currentPath, folderName)
            }.onSuccess {
                internalState.update { it.copy(message = "已创建文件夹「${folderName.trim()}」") }
                refresh()
            }.onFailure { err ->
                internalState.update { it.copy(message = "创建失败：${err.message}") }
            }
        }
    }

    fun createFile(
        fileName: String,
        onCreatedEditable: (shareName: String, item: SmbFileItem) -> Unit = { _, _ -> },
    ) {
        val current = internalState.value
        if (current.currentShare.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                smbRepository.createTextFile(connectionId, current.currentShare, current.currentPath, fileName)
            }.onSuccess { createdItem ->
                refresh()
                if (createdItem.isEditableText) {
                    onCreatedEditable(current.currentShare, createdItem)
                } else {
                    internalState.update { it.copy(message = "已创建文件「${createdItem.name}」") }
                }
            }.onFailure { err ->
                internalState.update { it.copy(message = "创建失败：${err.message}") }
            }
        }
    }

    fun renameItem(item: SmbFileItem, newName: String) {
        val current = internalState.value
        if (current.currentShare.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                smbRepository.renameEntry(connectionId, current.currentShare, item.path, newName, item.isDirectory)
            }.onSuccess {
                internalState.update { it.copy(message = "重命名成功") }
                refresh()
            }.onFailure { err ->
                internalState.update { it.copy(message = "重命名失败：${err.message}") }
            }
        }
    }

    fun deleteItem(item: SmbFileItem) {
        val current = internalState.value
        if (current.currentShare.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                smbRepository.deleteEntry(connectionId, current.currentShare, item.path, item.isDirectory)
            }.onSuccess {
                internalState.update { it.copy(message = "已删除 ${item.name}") }
                refresh()
            }.onFailure { err ->
                internalState.update { it.copy(message = "删除失败：${err.message}") }
            }
        }
    }

    fun cancelTransfer(taskId: String) = smbRepository.cancelTransfer(taskId)

    fun clearFinishedTransfers() = smbRepository.clearFinishedTransfers()

    fun consumeMessage() {
        internalState.update { it.copy(message = null) }
    }
}
