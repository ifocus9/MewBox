package com.mewbox.tv.ui.reader.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.EdgeVoice
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.reader.tts.SystemTtsEngineInfo
import com.mewbox.tv.ui.setting.AppModeRow
import com.mewbox.tv.ui.setting.SettingCard
import com.mewbox.tv.ui.setting.SettingDivider
import com.mewbox.tv.ui.setting.SettingRow
import com.mewbox.tv.ui.setting.SettingSectionLabel
import com.mewbox.tv.ui.setting.ThemeColorPickerSheet
import com.mewbox.tv.ui.setting.ThemeColorRow
import com.mewbox.tv.ui.setting.ThemeModeRow
import com.mewbox.tv.util.AppToast

/**
 * 阅读模式独立设置页（无影视业务耦合）。
 */
@Composable
fun ReaderSettingsScreen(
    onBack: () -> Unit,
    onSwitchToVideoMode: () -> Unit,
    onNavigateToArchive: () -> Unit = {},
    onNavigateToWebDav: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: ReaderSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()
    val reader = state.readerSettings

    var showEngineDialog by rememberSaveable { mutableStateOf(false) }
    var showNarratorDialog by rememberSaveable { mutableStateOf(false) }
    var showDialogVoicePicker by rememberSaveable { mutableStateOf(false) }
    var showSystemEngineDialog by rememberSaveable { mutableStateOf(false) }
    var showOpenAiDialog by rememberSaveable { mutableStateOf(false) }
    var showThemeColorPicker by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(ttsState.errorMessage) {
        if (ttsState.isPreview && !ttsState.errorMessage.isNullOrBlank()) {
            AppToast.show(ttsState.errorMessage ?: "试听失败", isLong = true)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                text = "阅读设置",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                SettingSectionLabel("应用模式")
                SettingCard {
                    AppModeRow(
                        selectedMode = AppMode.Reader,
                        onSelect = { mode ->
                            if (mode == AppMode.Video) {
                                onSwitchToVideoMode()
                            }
                        },
                    )
                }
            }

            TtsSettingsSection(
                reader = reader,
                ttsState = ttsState,
                systemEngines = state.systemEngines,
                onOpenEnginePicker = { showEngineDialog = true },
                onOpenNarratorPicker = { showNarratorDialog = true },
                onToggleDialogVoice = viewModel::setEdgeDialogVoiceEnabled,
                onOpenDialogVoicePicker = { showDialogVoicePicker = true },
                onOpenAiConfig = { showOpenAiDialog = true },
                onOpenSystemEnginePicker = {
                    viewModel.loadSystemTtsEngines()
                    showSystemEngineDialog = true
                },
                onPreviewVoice = viewModel::previewVoice,
                onStopPreview = viewModel::stopPreview,
            )

            Column {
                SettingSectionLabel("外观")
                SettingCard {
                    ThemeModeRow(
                        selectedMode = state.themeMode,
                        onSelect = viewModel::setThemeMode,
                    )
                    SettingDivider()
                    ThemeColorRow(
                        selectedArgb = state.themeColorArgb,
                        onClick = { showThemeColorPicker = true },
                    )
                }
            }

            Column {
                SettingSectionLabel("记录与同步")
                SettingCard {
                    SettingRow(
                        title = "观影与阅读记录",
                        value = if (state.archiveTotalCount > 0) "${state.archiveTotalCount} 条" else "",
                        onClick = onNavigateToArchive,
                    )
                    SettingDivider()
                    SettingRow(
                        title = "WebDAV 云同步",
                        value = if (state.webDavEnabled) "已开启" else "未开启",
                        onClick = onNavigateToWebDav,
                    )
                }
            }

            Column {
                SettingSectionLabel("存储")
                SettingCard {
                    SettingRow(
                        title = "语音合成缓存",
                        value = state.ttsCacheSize,
                        onClick = viewModel::clearTtsCache,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showEngineDialog) {
        TtsEnginePickerSheet(
            selectedEngine = reader.ttsEngine,
            onSelect = viewModel::setTtsEngine,
            onDismiss = { showEngineDialog = false },
        )
    }

    if (showNarratorDialog) {
        EdgeVoicePickerSheet(
            title = "选择旁白音色",
            selectedVoiceId = reader.edgeNarratorVoice,
            onSelect = {
                viewModel.setEdgeNarratorVoice(it)
                showNarratorDialog = false
            },
            onDismiss = { showNarratorDialog = false },
        )
    }

    if (showDialogVoicePicker) {
        EdgeVoicePickerSheet(
            title = "选择对话音色",
            selectedVoiceId = reader.edgeDialogVoice,
            onSelect = {
                viewModel.setEdgeDialogVoice(it)
                showDialogVoicePicker = false
            },
            onDismiss = { showDialogVoicePicker = false },
        )
    }

    if (showSystemEngineDialog) {
        SystemTtsEnginePickerSheet(
            engines = state.systemEngines,
            selectedPackageName = reader.systemTtsEnginePkg,
            onSelect = viewModel::setSystemTtsEnginePkg,
            onDismiss = { showSystemEngineDialog = false },
        )
    }

    if (showOpenAiDialog) {
        OpenAiConfigSheet(
            initial = reader.openAiConfig,
            onSave = {
                viewModel.saveOpenAiConfig(it)
                showOpenAiDialog = false
            },
            onDismiss = { showOpenAiDialog = false },
        )
    }

    if (showThemeColorPicker) {
        ThemeColorPickerSheet(
            initialArgb = state.themeColorArgb,
            onConfirm = viewModel::setThemeColor,
            onDismiss = { showThemeColorPicker = false },
        )
    }
}

@Composable
private fun TtsSettingsSection(
    reader: ReaderSettings,
    ttsState: TtsUiState,
    systemEngines: List<SystemTtsEngineInfo>,
    onOpenEnginePicker: () -> Unit,
    onOpenNarratorPicker: () -> Unit,
    onToggleDialogVoice: (Boolean) -> Unit,
    onOpenDialogVoicePicker: () -> Unit,
    onOpenAiConfig: () -> Unit,
    onOpenSystemEnginePicker: () -> Unit,
    onPreviewVoice: () -> Unit,
    onStopPreview: () -> Unit,
) {
    Column {
        SettingSectionLabel("语音听书")
        SettingCard {
            SettingRow(
                title = "语音引擎",
                value = reader.ttsEngine.label,
                onClick = onOpenEnginePicker,
            )
            SettingDivider()

            when (reader.ttsEngine) {
                TtsEngineType.Edge -> {
                    SettingRow(
                        title = "旁白音色",
                        value = EdgeVoice.labelOf(reader.edgeNarratorVoice),
                        onClick = onOpenNarratorPicker,
                    )
                    SettingDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clickable { onToggleDialogVoice(!reader.edgeDialogVoiceEnabled) }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "对话独立音色",
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = reader.edgeDialogVoiceEnabled,
                            onCheckedChange = onToggleDialogVoice,
                        )
                    }
                    if (reader.edgeDialogVoiceEnabled) {
                        SettingDivider()
                        SettingRow(
                            title = "对话音色",
                            value = EdgeVoice.labelOf(reader.edgeDialogVoice),
                            onClick = onOpenDialogVoicePicker,
                        )
                    }
                }
                TtsEngineType.OpenAi -> {
                    SettingRow(
                        title = "接口配置",
                        value = if (reader.openAiConfig.isConfigured) reader.openAiConfig.voice else "未配置",
                        onClick = onOpenAiConfig,
                    )
                }
                TtsEngineType.System -> {
                    val currentLabel = systemEngines
                        .firstOrNull { it.packageName == reader.systemTtsEnginePkg }
                        ?.label
                        ?: "系统默认"
                    SettingRow(
                        title = "系统引擎",
                        value = currentLabel,
                        onClick = onOpenSystemEnginePicker,
                    )
                }
            }

            SettingDivider()
            val isPreviewPlaying = ttsState.isPreview && ttsState.isPlayingOrLoading
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "音色试听",
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        if (isPreviewPlaying) onStopPreview() else onPreviewVoice()
                    },
                ) {
                    Icon(
                        imageVector = if (isPreviewPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            ttsState.isPreview && ttsState.status == TtsPlaybackStatus.Loading -> "合成中…"
                            isPreviewPlaying -> "停止试听"
                            else -> "试听一句"
                        },
                    )
                }
            }
        }
    }
}
