package com.mewbox.tv.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.SyncState
import com.mewbox.tv.bean.SyncStatus
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ForceConfirmAction {
    Upload,
    Restore,
}

/**
 * WebDAV 云同步独立二级设置页（优先适配坚果云，沿用 TmdbSettingsScreen 视觉规范）。
 */
@Composable
fun WebDavSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WebDavSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var pendingForceAction by remember { mutableStateOf<ForceConfirmAction?>(null) }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        WebDavTopBar(
            canSave = state.hasChanges && !state.saving,
            saving = state.saving,
            onBack = onBack,
            onSave = viewModel::save,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. 同步状态摘要卡
            SyncSummaryCard(syncState = state.syncState, enabled = state.enabled)

            // 2. 服务配置卡
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingSectionLabel("服务配置（优先适配坚果云）")
                SettingCard {
                    WebDavSwitchRow(
                        title = "启用 WebDAV 云同步",
                        subtitle = "跨设备同步观影档案、阅读进度与播放历史",
                        checked = state.enabled,
                        onCheckedChange = viewModel::onEnabledChange,
                    )
                    SettingDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        WebDavInputField(
                            label = "服务器地址",
                            value = state.serverUrl,
                            onValueChange = viewModel::onServerUrlChange,
                            placeholder = "https://dav.jianguoyun.com/dav/",
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            ),
                        )
                        WebDavInputField(
                            label = "用户名",
                            value = state.username,
                            onValueChange = viewModel::onUsernameChange,
                            placeholder = "坚果云登录邮箱或 WebDAV 用户名",
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            ),
                        )
                        WebDavInputField(
                            label = "应用专用密码",
                            optionalTag = "非登录密码",
                            value = state.password,
                            onValueChange = viewModel::onPasswordChange,
                            placeholder = "在坚果云安全选项中生成的应用密码",
                            isPassword = true,
                            passwordVisible = passwordVisible,
                            onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            ),
                        )
                        WebDavInputField(
                            label = "远端目录",
                            value = state.remoteDir,
                            onValueChange = viewModel::onRemoteDirChange,
                            placeholder = "/MewBox",
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                },
                            ),
                        )
                    }
                }
            }

            // 3. 同步选项卡
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingSectionLabel("同步选项")
                SettingCard {
                    WebDavSwitchRow(
                        title = "自动同步",
                        subtitle = "退出播放/阅读、切前后台及网络恢复时自动同步",
                        checked = state.autoSync,
                        onCheckedChange = viewModel::onAutoSyncChange,
                    )
                    SettingDivider()
                    WebDavSwitchRow(
                        title = "同时同步播放历史",
                        subtitle = "包含断点续播与音视频/字幕轨偏好（不含订阅源）",
                        checked = state.syncPlaybackHistory,
                        onCheckedChange = viewModel::onSyncPlaybackHistoryChange,
                    )
                }
            }

            // 4. 操作卡片：测试连接 & 立即同步
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingSectionLabel("连接与同步")
                SettingCard {
                    WebDavTestRow(
                        title = "测试连接",
                        subtitle = "探测目录并校验实际读写权限",
                        status = state.testStatus,
                        onClick = viewModel::testConnection,
                    )
                    SettingDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !state.syncState.isSyncing, onClick = viewModel::syncNow)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                        ) {
                            Text(
                                text = "立即同步",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextPrimary,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "拉取云端增量合并并按需上传变更",
                                fontSize = 12.5.sp,
                                color = TextSecondary,
                            )
                        }
                        if (state.syncState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = "立即同步",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            // 5. 底部折叠区：强制覆盖兜底手段
            SettingCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "高级覆盖操作",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = TextSecondary,
                    )
                }

                AnimatedVisibility(
                    visible = advancedExpanded,
                    enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                ) {
                    Column {
                        SettingDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.syncState.isSyncing) {
                                    pendingForceAction = ForceConfirmAction.Upload
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "强制上传覆盖远端",
                                    fontSize = 15.sp,
                                    color = TextPrimary,
                                )
                                Text(
                                    text = "跳过合并，直接以本机数据覆盖云端文件",
                                    fontSize = 12.sp,
                                    color = TextSecondary,
                                )
                            }
                        }
                        SettingDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.syncState.isSyncing) {
                                    pendingForceAction = ForceConfirmAction.Restore
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "强制从远端恢复",
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    text = "跳过合并，直接以云端数据覆盖本机档案与历史",
                                    fontSize = 12.sp,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    pendingForceAction?.let { action ->
        ForceOverrideConfirmSheet(
            action = action,
            onConfirm = {
                pendingForceAction = null
                when (action) {
                    ForceConfirmAction.Upload -> viewModel.forceUpload()
                    ForceConfirmAction.Restore -> viewModel.forceRestore()
                }
            },
            onDismiss = { pendingForceAction = null },
        )
    }
}

@Composable
private fun SyncSummaryCard(
    syncState: SyncState,
    enabled: Boolean,
) {
    val extendedColors = MewBoxTheme.colors
    val statusText = when {
        !enabled -> "未启用"
        syncState.status == SyncStatus.Checking -> "检查远端中"
        syncState.status == SyncStatus.Merging -> "合并数据中"
        syncState.status == SyncStatus.Uploading -> "上传数据中"
        syncState.status == SyncStatus.Success -> "同步正常"
        syncState.status == SyncStatus.RateLimited -> "限流退避中"
        syncState.status == SyncStatus.Error -> "同步异常"
        else -> "等待同步"
    }
    val badgeBg = when (syncState.status) {
        SyncStatus.Success -> extendedColors.successBg
        SyncStatus.RateLimited, SyncStatus.Error -> extendedColors.errorBg
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeFg = when (syncState.status) {
        SyncStatus.Success -> extendedColors.successText
        SyncStatus.RateLimited, SyncStatus.Error -> extendedColors.errorText
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    SettingCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "同步状态",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(badgeBg)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = statusText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeFg,
                    )
                }
            }

            val lastSyncText = if (syncState.lastSyncAt > 0L) {
                "上次同步：" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(syncState.lastSyncAt))
            } else {
                "尚未完成过云同步"
            }
            Text(
                text = lastSyncText,
                fontSize = 12.5.sp,
                color = TextSecondary,
            )

            val summary = syncState.summary
            Text(
                text = "本地数据：观影 ${summary.watchCount} · 阅读 ${summary.readingCount} · 播放历史 ${summary.historyCount}",
                fontSize = 12.5.sp,
                color = TextSecondary,
            )

            val nowMs = System.currentTimeMillis()
            val backoffHint = if (syncState.backoffUntil > nowMs) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(syncState.backoffUntil))
                "坚果云请求频繁，将在 $timeStr 后自动恢复"
            } else {
                syncState.message
            }
            if (backoffHint.isNotBlank() && syncState.status != SyncStatus.Idle) {
                Text(
                    text = backoffHint,
                    fontSize = 12.5.sp,
                    color = if (syncState.status == SyncStatus.RateLimited || syncState.status == SyncStatus.Error) {
                        extendedColors.errorText
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        }
    }
}

@Composable
private fun WebDavTopBar(
    canSave: Boolean,
    saving: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (canSave) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        animationSpec = tween(durationMillis = 180),
        label = "webdavSaveBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (canSave) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        animationSpec = tween(durationMillis = 180),
        label = "webdavSaveText",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(56.dp)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = TextPrimary,
            )
        }
        Text(
            text = "WebDAV 云同步",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = onSave,
            enabled = canSave,
            modifier = Modifier.height(34.dp),
            shape = RoundedCornerShape(17.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = containerColor,
                contentColor = contentColor,
                disabledContainerColor = containerColor,
                disabledContentColor = contentColor,
            ),
            elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
        ) {
            if (saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = contentColor,
                )
            } else {
                Text(
                    text = "保存",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun WebDavSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                fontSize = 12.5.sp,
                color = TextSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun WebDavInputField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    optionalTag: String? = null,
    isPassword: Boolean = false,
    passwordVisible: Boolean = true,
    onTogglePasswordVisible: (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    var isFocused by remember { mutableStateOf(false) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) primaryColor.copy(alpha = 0.55f) else Color.Transparent,
        animationSpec = tween(durationMillis = 160),
        label = "webdavInputBorder",
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
            if (!optionalTag.isNullOrEmpty()) {
                Text(
                    text = optionalTag,
                    fontSize = 11.5.sp,
                    color = TextSecondary,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 14.sp,
                        color = TextSecondary,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = TextPrimary),
                    cursorBrush = SolidColor(primaryColor),
                    visualTransformation = if (isPassword && !passwordVisible) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                )
            }
            if (isPassword && onTogglePasswordVisible != null) {
                IconButton(
                    onClick = onTogglePasswordVisible,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (value.isNotEmpty()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除",
                        tint = TextSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            } else if (!isPassword) {
                Spacer(Modifier.width(8.dp))
            }
        }
    }
}

@Composable
private fun WebDavTestRow(
    title: String,
    subtitle: String,
    status: WebDavTestStatus,
    onClick: () -> Unit,
) {
    val isTesting = status is WebDavTestStatus.Testing
    val extendedColors = MewBoxTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isTesting, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = TextSecondary,
                )
            }
            val bg = when (status) {
                WebDavTestStatus.Idle, WebDavTestStatus.Testing -> MaterialTheme.colorScheme.primaryContainer
                is WebDavTestStatus.Success -> extendedColors.successBg
                is WebDavTestStatus.Error -> extendedColors.errorBg
            }
            val fg = when (status) {
                WebDavTestStatus.Idle, WebDavTestStatus.Testing -> MaterialTheme.colorScheme.onPrimaryContainer
                is WebDavTestStatus.Success -> extendedColors.successText
                is WebDavTestStatus.Error -> extendedColors.errorText
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                when (status) {
                    WebDavTestStatus.Idle -> Text("测试", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
                    WebDavTestStatus.Testing -> {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = fg)
                        Text("测试中", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
                    }
                    is WebDavTestStatus.Success -> {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                        Text("正常", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
                    }
                    is WebDavTestStatus.Error -> {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                        Text("失败", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
                    }
                }
            }
        }

        val detailMessage = when (status) {
            is WebDavTestStatus.Success -> status.message
            is WebDavTestStatus.Error -> status.message
            WebDavTestStatus.Idle, WebDavTestStatus.Testing -> ""
        }
        AnimatedVisibility(
            visible = status is WebDavTestStatus.Success || status is WebDavTestStatus.Error,
            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
        ) {
            val isSuccess = status is WebDavTestStatus.Success
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSuccess) extendedColors.successBg else extendedColors.errorBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = detailMessage,
                    fontSize = 12.5.sp,
                    color = if (isSuccess) extendedColors.successText else extendedColors.errorText,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
private fun ForceOverrideConfirmSheet(
    action: ForceConfirmAction,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isRestore = action == ForceConfirmAction.Restore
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
                text = if (isRestore) "确认强制从远端恢复？" else "确认强制上传覆盖远端？",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (isRestore) {
                    "将直接使用云端 archive.json 与 playback_backup.json 替换本机观影档案、阅读档案及播放历史，本机未同步改动将丢失。"
                } else {
                    "将跳过合并，直接用本机档案与播放历史覆盖云端文件。"
                },
                fontSize = 14.sp,
                color = OverlayTokens.TextSecondary,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(onClick = dismiss, modifier = Modifier.weight(1f)) {
                    Text("取消")
                }
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRestore) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        contentColor = if (isRestore) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text(if (isRestore) "确认覆盖本地" else "确认覆盖远端")
                }
            }
        }
    }
}
