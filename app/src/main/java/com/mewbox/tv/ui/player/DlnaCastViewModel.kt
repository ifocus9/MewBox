package com.mewbox.tv.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.domain.dlna.DlnaCastManager
import com.mewbox.tv.domain.dlna.DlnaCastState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 播放器 DLNA 投屏 ViewModel：
 * 负责扫描设备、推流起播、远端播控与退出恢复进度的 UI 调度。
 */
@HiltViewModel
class DlnaCastViewModel @Inject constructor(
    private val castManager: DlnaCastManager,
) : ViewModel() {

    val state: StateFlow<DlnaCastState> = castManager.state

    private val _toastEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    fun startScan() {
        castManager.startScan()
    }

    fun stopScan() {
        castManager.stopScan()
    }

    fun castTo(
        device: DlnaDevice,
        media: DlnaCastMedia,
        onSuccess: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val result = castManager.cast(device, media)
            result.onSuccess {
                _toastEvent.tryEmit("已投屏至 ${device.friendlyName}")
                onSuccess()
            }.onFailure { err ->
                _toastEvent.tryEmit(err.message?.takeIf { it.isNotBlank() } ?: "投屏失败，请重试")
            }
        }
    }

    fun togglePlayPause() {
        viewModelScope.launch {
            castManager.togglePlayPause().onFailure { err ->
                _toastEvent.tryEmit(err.message?.takeIf { it.isNotBlank() } ?: "控制失败")
            }
        }
    }

    fun seekTo(positionMs: Long) {
        viewModelScope.launch {
            castManager.seekTo(positionMs).onFailure { err ->
                _toastEvent.tryEmit(err.message?.takeIf { it.isNotBlank() } ?: "调整进度失败")
            }
        }
    }

    fun seekBy(deltaMs: Long) {
        viewModelScope.launch {
            castManager.seekBy(deltaMs).onFailure { err ->
                _toastEvent.tryEmit(err.message?.takeIf { it.isNotBlank() } ?: "调整进度失败")
            }
        }
    }

    fun stopCast(onStopped: (resumePositionMs: Long) -> Unit = {}) {
        viewModelScope.launch {
            val resumeMs = castManager.stopCast()
            onStopped(resumeMs)
        }
    }

    fun clearError() {
        castManager.clearError()
    }

    override fun onCleared() {
        super.onCleared()
        castManager.stopScan()
    }
}
