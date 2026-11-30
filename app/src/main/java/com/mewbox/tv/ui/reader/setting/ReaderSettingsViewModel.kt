package com.mewbox.tv.ui.reader.setting

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mewbox.tv.api.config.ReaderSettingsRepository
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.bean.OpenAiTtsConfig
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.ThemeColor
import com.mewbox.tv.bean.ThemeMode
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.reader.tts.ReaderTtsController
import com.mewbox.tv.reader.tts.SystemTtsEngine
import com.mewbox.tv.reader.tts.SystemTtsEngineInfo
import com.mewbox.tv.ui.theme.applyApplicationNightMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import javax.inject.Inject

data class ReaderSettingsUiState(
    val readerSettings: ReaderSettings = ReaderSettings(),
    val themeMode: ThemeMode = ThemeMode.Auto,
    val themeColorArgb: Int = ThemeColor.DEFAULT_ARGB,
    val systemEngines: List<SystemTtsEngineInfo> = emptyList(),
    val ttsCacheSize: String = "0.0 MB",
    val archiveTotalCount: Int = 0,
    val webDavEnabled: Boolean = false,
    val message: String? = null,
)

/**
 * 独立阅读设置页 ViewModel（与影视 SettingsViewModel 完全解耦）。
 */
@HiltViewModel
class ReaderSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val readerSettingsRepository: ReaderSettingsRepository,
    private val systemTtsEngine: SystemTtsEngine,
    private val ttsController: ReaderTtsController,
    archiveRepository: ArchiveRepository,
    webDavConfigRepository: WebDavConfigRepository,
) : ViewModel() {

    private val systemEnginesFlow = MutableStateFlow<List<SystemTtsEngineInfo>>(emptyList())
    private val ttsCacheSizeFlow = MutableStateFlow("0.0 MB")
    private val messageFlow = MutableStateFlow<String?>(null)

    val ttsState: StateFlow<TtsUiState> = ttsController.state

    private val archiveAndSyncFlow = combine(
        archiveRepository.observeTotalArchiveCount(),
        webDavConfigRepository.configFlow,
    ) { count, webdav -> count to webdav.enabled }

    val uiState: StateFlow<ReaderSettingsUiState> = combine(
        readerSettingsRepository.settingsFlow,
        settingsRepository.themeModeFlow,
        settingsRepository.themeColorArgbFlow,
        systemEnginesFlow,
        combine(ttsCacheSizeFlow, messageFlow, archiveAndSyncFlow) { cache, msg, (count, webDavEnabled) ->
            Triple(cache, msg, count to webDavEnabled)
        },
    ) { reader, themeMode, themeColor, sysEngines, (cache, msg, archiveSync) ->
        ReaderSettingsUiState(
            readerSettings = reader,
            themeMode = themeMode,
            themeColorArgb = themeColor,
            systemEngines = sysEngines,
            ttsCacheSize = cache,
            archiveTotalCount = archiveSync.first,
            webDavEnabled = archiveSync.second,
            message = msg,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ReaderSettingsUiState(
            themeMode = settingsRepository.currentThemeMode,
            themeColorArgb = settingsRepository.currentThemeColorArgb,
        ),
    )

    init {
        refreshCacheSize()
        loadSystemTtsEngines()
    }

    fun loadSystemTtsEngines() {
        viewModelScope.launch {
            systemEnginesFlow.value = systemTtsEngine.listEngines()
        }
    }

    fun setTtsEngine(engine: TtsEngineType) {
        viewModelScope.launch { readerSettingsRepository.setTtsEngine(engine) }
    }

    fun setEdgeNarratorVoice(voiceId: String) {
        viewModelScope.launch { readerSettingsRepository.setEdgeNarratorVoice(voiceId) }
    }

    fun setEdgeDialogVoiceEnabled(enabled: Boolean) {
        viewModelScope.launch { readerSettingsRepository.setEdgeDialogVoiceEnabled(enabled) }
    }

    fun setEdgeDialogVoice(voiceId: String) {
        viewModelScope.launch { readerSettingsRepository.setEdgeDialogVoice(voiceId) }
    }

    fun setSystemTtsEnginePkg(pkg: String) {
        viewModelScope.launch { readerSettingsRepository.setSystemTtsEnginePkg(pkg) }
    }

    fun setTtsRate(rate: Float) {
        viewModelScope.launch { readerSettingsRepository.setTtsRate(rate) }
    }

    fun saveOpenAiConfig(config: OpenAiTtsConfig) {
        viewModelScope.launch {
            readerSettingsRepository.setOpenAiConfig(config)
            messageFlow.value = "已保存自定义 HTTP 语音配置"
        }
    }

    fun previewVoice() {
        ttsController.previewCurrentVoice()
    }

    fun stopPreview() {
        ttsController.stop()
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            applyApplicationNightMode(context, mode)
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setThemeColor(argb: Int) {
        viewModelScope.launch {
            settingsRepository.setThemeColorArgb(argb)
        }
    }

    fun refreshCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(context.cacheDir, "tts_audio")
            ttsCacheSizeFlow.value = formatBytes(dirSize(dir))
        }
    }

    fun clearTtsCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(context.cacheDir, "tts_audio")
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.deleteRecursively() }
            }
            ttsCacheSizeFlow.value = formatBytes(dirSize(dir))
            messageFlow.value = "已清理语音缓存"
        }
    }

    fun consumeMessage() {
        messageFlow.value = null
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0.0 MB"
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var idx = 0
        while (v >= 1024.0 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return String.format(Locale.US, "%.1f %s", v, units[idx])
    }
}
