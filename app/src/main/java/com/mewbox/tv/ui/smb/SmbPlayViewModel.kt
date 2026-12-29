package com.mewbox.tv.ui.smb

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.smb.SmbClientManager
import com.mewbox.tv.bean.Episode
import com.mewbox.tv.bean.Flag
import com.mewbox.tv.bean.SmbFileItem
import com.mewbox.tv.bean.SmbFileType
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.domain.smb.SmbRepository
import com.mewbox.tv.player.PlayerTrack
import com.mewbox.tv.player.Players
import com.mewbox.tv.player.smb.SmbDataSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

data class SmbPlayUiState(
    val vod: Vod = Vod(),
    val flag: Flag? = null,
    val episodes: List<Episode> = emptyList(),
    val currentIndex: Int = 0,
    val isEpisodeReversed: Boolean = false,
    val isCompactEpisodeTitle: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val toastMessage: String? = null,
) {
    val currentEpisode: Episode?
        get() = episodes.getOrNull(currentIndex)

    val hasPrevious: Boolean
        get() = currentIndex > 0

    val hasNext: Boolean
        get() = currentIndex in 0 until episodes.lastIndex
}

@HiltViewModel
class SmbPlayViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val smbRepository: SmbRepository,
    val players: Players,
) : ViewModel() {

    private val connectionId: String = Uri.decode(savedStateHandle.get<String>("connectionId").orEmpty())
    private val shareName: String = Uri.decode(savedStateHandle.get<String>("share").orEmpty())
    private val initialPath: String = SmbClientManager.normalizeSmbPath(
        Uri.decode(savedStateHandle.get<String>("path").orEmpty()),
    )

    private val _uiState = MutableStateFlow(SmbPlayUiState(isLoading = true))
    val uiState: StateFlow<SmbPlayUiState> = _uiState.asStateFlow()

    init {
        startPlayback()
    }

    private fun startPlayback() {
        val fileName = initialPath.substringAfterLast('\\').ifBlank { "SMB 视频" }
        val initialEpisode = Episode(
            name = fileName,
            url = SmbDataSource.buildUri(connectionId, shareName, initialPath),
            index = 0,
        )
        val initialFlag = Flag(flag = "局域网直连", episodes = listOf(initialEpisode))
        _uiState.update {
            it.copy(
                vod = Vod(
                    vodId = initialPath,
                    vodName = fileName,
                    playFlags = listOf(initialFlag),
                ),
                flag = initialFlag,
                episodes = listOf(initialEpisode),
                currentIndex = 0,
                isLoading = false,
            )
        }
        playEpisode(initialEpisode)

        // 后台拉取同目录视频列表，支持选集切换与上下集连播
        viewModelScope.launch {
            val parentDir = SmbClientManager.parentSmbPath(initialPath)
            runCatching {
                smbRepository.listDirectory(connectionId, shareName, parentDir)
            }.onSuccess { items ->
                val siblingVideos = items
                    .filter { !it.isDirectory && it.fileType == SmbFileType.VIDEO }
                    .sortedBy { it.name.lowercase() }
                if (siblingVideos.isEmpty()) return@onSuccess
                val episodes = siblingVideos.mapIndexed { idx, item ->
                    Episode(
                        name = item.name,
                        url = SmbDataSource.buildUri(connectionId, shareName, item.path),
                        index = idx,
                    )
                }
                val selectedIdx = siblingVideos.indexOfFirst {
                    SmbClientManager.normalizeSmbPath(it.path).equals(initialPath, ignoreCase = true)
                }.coerceAtLeast(0)
                val flag = Flag(flag = "同目录视频", episodes = episodes)
                val activeTitle = episodes.getOrNull(selectedIdx)?.name ?: fileName
                _uiState.update {
                    it.copy(
                        vod = it.vod.copy(
                            vodName = activeTitle,
                            playFlags = listOf(flag),
                        ),
                        flag = flag,
                        episodes = episodes,
                        currentIndex = selectedIdx,
                    )
                }
            }.onFailure { err ->
                Timber.w(err, "加载 SMB 同目录视频列表失败")
            }
        }
    }

    private fun playEpisode(episode: Episode) {
        players.play(
            url = episode.url,
            title = episode.name,
            startPosition = 0L,
        )
    }

    fun selectEpisode(episode: Episode) {
        val list = _uiState.value.episodes
        val idx = list.indexOfFirst { it.url == episode.url }
        if (idx < 0) return
        _uiState.update {
            it.copy(
                currentIndex = idx,
                vod = it.vod.copy(vodName = episode.name),
            )
        }
        playEpisode(episode)
    }

    fun playPrevious() {
        val state = _uiState.value
        if (!state.hasPrevious) return
        selectEpisode(state.episodes[state.currentIndex - 1])
    }

    fun playNext() {
        val state = _uiState.value
        if (!state.hasNext) return
        selectEpisode(state.episodes[state.currentIndex + 1])
    }

    fun refreshPlayback() {
        val current = _uiState.value.currentEpisode ?: return
        val pos = players.state.value.currentPosition
        players.play(url = current.url, title = current.name, startPosition = pos)
        _uiState.update { it.copy(toastMessage = "已刷新播放连接") }
    }

    fun toggleEpisodeSort() {
        _uiState.update { it.copy(isEpisodeReversed = !it.isEpisodeReversed) }
    }

    fun toggleEpisodeCompact() {
        _uiState.update { it.copy(isCompactEpisodeTitle = !it.isCompactEpisodeTitle) }
    }

    fun selectTrack(track: PlayerTrack) = players.selectTrack(track)

    fun setTrackTypeDisabled(trackType: Int, disabled: Boolean) = players.setTrackTypeDisabled(trackType, disabled)

    fun resetTrackTypeToDefault(trackType: Int) = players.resetTrackTypeToDefault(trackType)

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        players.stop()
    }
}
