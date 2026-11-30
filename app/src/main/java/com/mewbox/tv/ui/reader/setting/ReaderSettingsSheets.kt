package com.mewbox.tv.ui.reader.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.EdgeVoice
import com.mewbox.tv.bean.OpenAiTtsConfig
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.reader.tts.SystemTtsEngineInfo
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.MewSheetTextField
import com.mewbox.tv.ui.components.OverlayTokens

@Composable
internal fun TtsEnginePickerSheet(
    selectedEngine: TtsEngineType,
    onSelect: (TtsEngineType) -> Unit,
    onDismiss: () -> Unit,
) {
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
                text = "选择语音引擎",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TtsEngineType.entries.forEach { engine ->
                    val selected = engine == selectedEngine
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                onSelect(engine)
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
                                    onSelect(engine)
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
        }
    }
}

@Composable
internal fun SystemTtsEnginePickerSheet(
    engines: List<SystemTtsEngineInfo>,
    selectedPackageName: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.5f).dp.coerceIn(200.dp, 380.dp)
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
                text = "选择系统 TTS 引擎",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(14.dp))
            if (engines.isEmpty()) {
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
                    engines.forEach { eng ->
                        val selected = eng.packageName == selectedPackageName
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onSelect(eng.packageName)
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
        }
    }
}

@Composable
internal fun EdgeVoicePickerSheet(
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
        }
    }
}

@Composable
internal fun OpenAiConfigSheet(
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
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .imePadding()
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
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MewSheetTextField(
                    label = "接口地址（支持 /v1/audio/speech）",
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    placeholder = "https://api.siliconflow.cn",
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Down) },
                    ),
                )
                MewSheetTextField(
                    label = "API Key（本地服务可留空）",
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    placeholder = "留空则不发送认证头",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Down) },
                    ),
                )
                MewSheetTextField(
                    label = "模型名（model）",
                    value = model,
                    onValueChange = { model = it },
                    placeholder = "tts-1",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Down) },
                    ),
                )
                MewSheetTextField(
                    label = "音色名（voice）",
                    value = voice,
                    onValueChange = { voice = it },
                    placeholder = "alloy",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                        },
                    ),
                )
            }
            Spacer(Modifier.height(18.dp))
            MewSheetActionRow(
                confirmText = "保存",
                onConfirm = {
                    onSave(OpenAiTtsConfig(baseUrl = baseUrl, apiKey = apiKey, model = model, voice = voice))
                },
                onCancel = dismiss,
            )
        }
    }
}
