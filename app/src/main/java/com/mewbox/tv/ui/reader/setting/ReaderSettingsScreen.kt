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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.EdgeVoice
import com.mewbox.tv.bean.OpenAiTtsConfig
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.setting.AppModeRow
import com.mewbox.tv.ui.setting.SettingCard
import com.mewbox.tv.ui.setting.SettingDivider
import com.mewbox.tv.ui.setting.SettingRow
import com.mewbox.tv.ui.setting.SettingSectionLabel
import com.mewbox.tv.ui.setting.ThemeColorPickerSheet
import com.mewbox.tv.ui.setting.ThemeColorRow
import com.mewbox.tv.ui.setting.ThemeModeRow
import com.mewbox.tv.util.AppToast
import java.util.Locale
import kotlin.math.roundToInt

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
        if (ttsState.bookId == "__preview__" && !ttsState.errorMessage.isNullOrBlank()) {
            AppToast.show(ttsState.errorMessage ?: "试听失败", isLong = true)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 顶栏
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
            // 模式切换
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

            // 语音听书配置
            Column {
                SettingSectionLabel("语音听书")
                SettingCard {
                    SettingRow(
                        title = "语音引擎",
                        value = reader.ttsEngine.label,
                        onClick = { showEngineDialog = true },
                    )
                    SettingDivider()

                    when (reader.ttsEngine) {
                        TtsEngineType.Edge -> {
                            SettingRow(
                                title = "旁白音色",
                                value = EdgeVoice.labelOf(reader.edgeNarratorVoice),
                                onClick = { showNarratorDialog = true },
                            )
                            SettingDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clickable {
                                        viewModel.setEdgeDialogVoiceEnabled(!reader.edgeDialogVoiceEnabled)
                                    }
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
                                    onCheckedChange = viewModel::setEdgeDialogVoiceEnabled,
                                )
                            }
                            if (reader.edgeDialogVoiceEnabled) {
                                SettingDivider()
                                SettingRow(
                                    title = "对话音色",
                                    value = EdgeVoice.labelOf(reader.edgeDialogVoice),
                                    onClick = { showDialogVoicePicker = true },
                                )
                            }
                        }
                        TtsEngineType.OpenAi -> {
                            SettingRow(
                                title = "接口配置",
                                value = if (reader.openAiConfig.isConfigured) reader.openAiConfig.voice else "未配置",
                                onClick = { showOpenAiDialog = true },
                            )
                        }
                        TtsEngineType.System -> {
                            val currentLabel = state.systemEngines
                                .firstOrNull { it.packageName == reader.systemTtsEnginePkg }
                                ?.label
                                ?: "系统默认"
                            SettingRow(
                                title = "系统引擎",
                                value = currentLabel,
                                onClick = {
                                    viewModel.loadSystemTtsEngines()
                                    showSystemEngineDialog = true
                                },
                            )
                        }
                    }

                    SettingDivider()
                    // 默认语速
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "默认语速",
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = String.format(Locale.US, "%.1fx", reader.ttsRate),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Slider(
                            value = reader.ttsRate,
                            onValueChange = { v ->
                                val stepped = (v * 10f).roundToInt() / 10f
                                viewModel.setTtsRate(stepped)
                            },
                            valueRange = 0.5f..2.5f,
                        )
                    }

                    SettingDivider()
                    // 试听按钮行
                    val isPreviewPlaying = ttsState.bookId == "__preview__" &&
                        (ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading)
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
                                if (isPreviewPlaying) viewModel.stopPreview() else viewModel.previewVoice()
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
                                    ttsState.bookId == "__preview__" && ttsState.status == TtsPlaybackStatus.Loading -> "合成中…"
                                    isPreviewPlaying -> "停止试听"
                                    else -> "试听一句"
                                },
                            )
                        }
                    }
                }
            }

            // 外观（全局主题同步）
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

            // 档案与云同步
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

            // 缓存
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
        MewSheetShell(
            onDismiss = { showEngineDialog = false },
            variant = MewOverlayVariant.Light,
        ) { focusModifier ->
            val dismiss = LocalMewOverlayDismiss.current ?: { showEngineDialog = false }
            Column(
                modifier = focusModifier
                    .fillMaxWidth()
                    .padding(horizontal = OverlayTokens.Padding)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "选择语音引擎",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                Spacer(Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TtsEngineType.entries.forEach { engine ->
                        val selected = engine == reader.ttsEngine
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    viewModel.setTtsEngine(engine)
                                    dismiss()
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = OverlayTokens.SheetItemBg,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = {
                                        viewModel.setTtsEngine(engine)
                                        dismiss()
                                    },
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = engine.label,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = OverlayTokens.TextPrimary,
                                    )
                                    Text(
                                        text = when (engine) {
                                            TtsEngineType.Edge -> "免费内置微软神经语音，联网即听"
                                            TtsEngineType.OpenAi -> "接入 /v1/audio/speech 兼容大模型服务"
                                            TtsEngineType.System -> "离线可用，调用设备已安装的语音引擎"
                                        },
                                        fontSize = 12.sp,
                                        color = OverlayTokens.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = dismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("关闭") }
            }
        }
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
        val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.5f).dp.coerceIn(200.dp, 380.dp)
        MewSheetShell(
            onDismiss = { showSystemEngineDialog = false },
            variant = MewOverlayVariant.Light,
        ) { focusModifier ->
            val dismiss = LocalMewOverlayDismiss.current ?: { showSystemEngineDialog = false }
            Column(
                modifier = focusModifier
                    .fillMaxWidth()
                    .padding(horizontal = OverlayTokens.Padding)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "选择系统 TTS 引擎",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                Spacer(Modifier.height(14.dp))
                if (state.systemEngines.isEmpty()) {
                    Text(
                        text = "未检测到系统 TTS 引擎（部分精简设备或模拟器需手动安装如 MultiTTS 等引擎）",
                        fontSize = 13.5.sp,
                        color = OverlayTokens.TextSecondary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxListHeight)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.systemEngines.forEach { eng ->
                            val selected = eng.packageName == reader.systemTtsEnginePkg
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        viewModel.setSystemTtsEnginePkg(eng.packageName)
                                        dismiss()
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = OverlayTokens.SheetItemBg,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = eng.label,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = OverlayTokens.TextPrimary,
                                        )
                                        Text(
                                            text = eng.packageName,
                                            fontSize = 12.sp,
                                            color = OverlayTokens.TextSecondary,
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = OverlayTokens.Accent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = dismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("关闭") }
            }
        }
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
private fun EdgeVoicePickerSheet(
    title: String,
    selectedVoiceId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(220.dp, 420.dp)
    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        val dismiss = LocalMewOverlayDismiss.current ?: onDismiss
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EdgeVoice.presets.forEach { voice ->
                    val selected = voice.id == selectedVoiceId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(voice.id) },
                        shape = RoundedCornerShape(12.dp),
                        color = OverlayTokens.SheetItemBg,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = voice.label,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = OverlayTokens.TextPrimary,
                                )
                                Text(
                                    text = voice.desc,
                                    fontSize = 12.sp,
                                    color = OverlayTokens.TextSecondary,
                                )
                            }
                            if (selected) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = OverlayTokens.Accent,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = dismiss,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("取消") }
        }
    }
}

@Composable
private fun OpenAiConfigSheet(
    initial: OpenAiTtsConfig,
    onSave: (OpenAiTtsConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var baseUrl by remember(initial) { mutableStateOf(initial.baseUrl) }
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var model by remember(initial) { mutableStateOf(initial.model.ifBlank { "tts-1" }) }
    var voice by remember(initial) { mutableStateOf(initial.voice.ifBlank { "alloy" }) }

    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        val dismiss = LocalMewOverlayDismiss.current ?: onDismiss
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "自定义 HTTP 语音配置",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("接口地址（支持 /v1/audio/speech）") },
                    placeholder = { Text("https://api.siliconflow.cn") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key（本地服务可留空）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型名（model）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = voice,
                    onValueChange = { voice = it },
                    label = { Text("音色名（voice）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = dismiss,
                    modifier = Modifier.weight(1f),
                ) { Text("取消") }
                Button(
                    onClick = {
                        onSave(OpenAiTtsConfig(baseUrl = baseUrl, apiKey = apiKey, model = model, voice = voice))
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}
