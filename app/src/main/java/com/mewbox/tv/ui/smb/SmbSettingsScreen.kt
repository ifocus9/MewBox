package com.mewbox.tv.ui.smb

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbDiscoveredHost
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.setting.SettingCard
import com.mewbox.tv.ui.setting.SettingDivider
import com.mewbox.tv.ui.setting.SettingSectionLabel
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast

/**
 * SMB 局域网共享设备管理页：支持添加/编辑设备、局域网 mDNS 扫描、连接测试与点击浏览文件。
 */
@Composable
fun SmbSettingsScreen(
    onBack: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SmbSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var editingDraft by remember { mutableStateOf<SmbConnectionDraft?>(null) }
    var pendingDeleteTarget by remember { mutableStateOf<SmbConnectionConfig?>(null) }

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
                text = "SMB 局域网共享",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    viewModel.resetTestStatus()
                    editingDraft = SmbConnectionDraft()
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "添加设备",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.connections.isEmpty()) {
                SmbEmptyConnectionsCard(
                    onAddClick = {
                        viewModel.resetTestStatus()
                        editingDraft = SmbConnectionDraft()
                    },
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingSectionLabel("已保存设备（点击浏览共享文件）")
                    SettingCard {
                        state.connections.forEachIndexed { index, config ->
                            if (index > 0) SettingDivider()
                            SmbConnectionRow(
                                config = config,
                                onOpen = { onOpenBrowser(config.id) },
                                onEdit = {
                                    viewModel.resetTestStatus()
                                    editingDraft = SmbConnectionDraft.fromConfig(config)
                                },
                                onDelete = { pendingDeleteTarget = config },
                            )
                        }
                    }
                }
            }
        }
    }

    editingDraft?.let { initialDraft ->
        SmbConnectionEditorSheet(
            initialDraft = initialDraft,
            discoveredHosts = state.discoveredHosts,
            isScanning = state.isScanning,
            testStatus = state.testStatus,
            saving = state.saving,
            onStartScan = viewModel::startScan,
            onStopScan = viewModel::stopScan,
            onTestConnection = viewModel::testConnection,
            onResetTestStatus = viewModel::resetTestStatus,
            onSave = { draft ->
                viewModel.saveConnection(draft) {
                    editingDraft = null
                }
            },
            onDismiss = {
                viewModel.stopScan()
                editingDraft = null
            },
        )
    }

    pendingDeleteTarget?.let { target ->
        SmbDeleteConfirmSheet(
            title = "删除 SMB 设备？",
            message = "确定要移除「${target.displayName}」（${target.host}）的连接配置吗？",
            onConfirm = {
                viewModel.deleteConnection(target.id)
                pendingDeleteTarget = null
            },
            onDismiss = { pendingDeleteTarget = null },
        )
    }
}

@Composable
private fun SmbEmptyConnectionsCard(onAddClick: () -> Unit) {
    SettingCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
            Text(
                text = "暂无 SMB 共享设备",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "添加同一局域网内的 Windows 电脑或 NAS，即可互传文件并直接播放电脑上的视频。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 19.sp,
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onAddClick,
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("添加电脑 / NAS")
            }
        }
    }
}

@Composable
private fun SmbConnectionRow(
    config: SmbConnectionConfig,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val subtitleParts = buildList {
        add("${config.host}:${config.port}")
        if (config.shareName.isNotBlank()) add("共享 ${config.shareName}")
        add(if (config.isGuest || config.username.isBlank()) "访客" else config.username)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Computer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = config.displayName,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitleParts.joinToString(" · "),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("浏览文件") },
                    onClick = {
                        menuExpanded = false
                        onOpen()
                    },
                )
                DropdownMenuItem(
                    text = { Text("编辑") },
                    onClick = {
                        menuExpanded = false
                        onEdit()
                    },
                )
                DropdownMenuItem(
                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun SmbConnectionEditorSheet(
    initialDraft: SmbConnectionDraft,
    discoveredHosts: List<SmbDiscoveredHost>,
    isScanning: Boolean,
    testStatus: SmbTestStatus,
    saving: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onTestConnection: (SmbConnectionDraft) -> Unit,
    onResetTestStatus: () -> Unit,
    onSave: (SmbConnectionDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialDraft) { mutableStateOf(initialDraft) }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val extendedColors = MewBoxTheme.colors

    DisposableEffect(Unit) {
        onDispose { onStopScan() }
    }

    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        val dismiss = LocalMewOverlayDismiss.current ?: onDismiss
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OverlayTokens.Padding)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (initialDraft.id == null) "添加 SMB 设备" else "编辑 SMB 设备",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )

            // 局域网扫描快捷填充
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "局域网发现",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = OverlayTokens.TextSecondary,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { if (isScanning) onStopScan() else onStartScan() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                            Text("停止扫描", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text("扫描局域网", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (discoveredHosts.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        discoveredHosts.forEach { host ->
                            AssistChip(
                                onClick = {
                                    onResetTestStatus()
                                    draft = draft.copy(
                                        host = host.host,
                                        portText = host.port.toString(),
                                        name = draft.name.ifBlank { host.name },
                                    )
                                },
                                label = { Text("${host.name} (${host.host})", maxLines = 1) },
                            )
                        }
                    }
                }
            }

            SmbInputField(
                label = "设备名称（可选）",
                value = draft.name,
                onValueChange = { draft = draft.copy(name = it) },
                placeholder = "例如：书房电脑 / 群晖 NAS",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SmbInputField(
                    label = "主机地址（IP 或主机名）",
                    value = draft.host,
                    onValueChange = {
                        onResetTestStatus()
                        draft = draft.copy(host = it)
                    },
                    placeholder = "192.168.1.100",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                )
                SmbInputField(
                    label = "端口",
                    value = draft.portText,
                    onValueChange = {
                        onResetTestStatus()
                        draft = draft.copy(portText = it.filter { ch -> ch.isDigit() }.take(5))
                    },
                    placeholder = "445",
                    modifier = Modifier.width(88.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .clickable {
                        onResetTestStatus()
                        draft = draft.copy(isGuest = !draft.isGuest)
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("访客 / 匿名登录", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OverlayTokens.TextPrimary)
                    Text("无密码共享时开启", fontSize = 12.sp, color = OverlayTokens.TextSecondary)
                }
                Switch(
                    checked = draft.isGuest,
                    onCheckedChange = { checked ->
                        onResetTestStatus()
                        draft = draft.copy(isGuest = checked)
                    },
                )
            }

            if (!draft.isGuest) {
                SmbInputField(
                    label = "用户名",
                    value = draft.username,
                    onValueChange = {
                        onResetTestStatus()
                        draft = draft.copy(username = it)
                    },
                    placeholder = "Windows 账户名或邮箱前缀",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                )
                SmbInputField(
                    label = "密码",
                    value = draft.password,
                    onValueChange = {
                        onResetTestStatus()
                        draft = draft.copy(password = it)
                    },
                    placeholder = "登录密码",
                    isPassword = true,
                    passwordVisible = passwordVisible,
                    onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                )
            }

            SmbInputField(
                label = "指定共享文件夹（可选）",
                value = draft.shareName,
                onValueChange = {
                    onResetTestStatus()
                    draft = draft.copy(shareName = it)
                },
                placeholder = "留空则自动列出电脑上的共享文件夹",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                ),
            )

            // 测试连接按钮与结果反馈
            OutlinedButton(
                onClick = {
                    keyboard?.hide()
                    onTestConnection(draft)
                },
                enabled = testStatus != SmbTestStatus.Testing,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                if (testStatus == SmbTestStatus.Testing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在测试连接...")
                } else {
                    Text("测试连接")
                }
            }

            AnimatedVisibility(
                visible = testStatus is SmbTestStatus.Success || testStatus is SmbTestStatus.Error,
                enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
            ) {
                val isSuccess = testStatus is SmbTestStatus.Success
                val msg = when (testStatus) {
                    is SmbTestStatus.Success -> testStatus.message
                    is SmbTestStatus.Error -> testStatus.message
                    else -> ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSuccess) extendedColors.successBg else extendedColors.errorBg)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isSuccess) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (isSuccess) extendedColors.successText else extendedColors.errorText,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = msg,
                        fontSize = 12.5.sp,
                        color = if (isSuccess) extendedColors.successText else extendedColors.errorText,
                        lineHeight = 18.sp,
                    )
                }
            }

            Spacer(Modifier.height(2.dp))
            MewSheetActionRow(
                confirmText = if (saving) "保存中..." else "保存",
                onConfirm = {
                    if (!saving) {
                        keyboard?.hide()
                        onSave(draft)
                    }
                },
                onCancel = dismiss,
            )
        }
    }
}

@Composable
private fun SmbInputField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePasswordVisible: (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant

    Column(modifier = modifier) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = OverlayTokens.TextSecondary,
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        color = OverlayTokens.TextPrimary,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    visualTransformation = if (isPassword && !passwordVisible) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (isPassword && onTogglePasswordVisible != null) {
                Icon(
                    imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(20.dp)
                        .clickable(onClick = onTogglePasswordVisible),
                )
            } else if (value.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "清空",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(18.dp)
                        .clickable { onValueChange("") },
                )
            }
        }
    }
}

@Composable
internal fun SmbDeleteConfirmSheet(
    title: String,
    message: String,
    onConfirm: () -> Unit,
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
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                fontSize = 14.sp,
                color = OverlayTokens.TextSecondary,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(18.dp))
            MewSheetActionRow(
                confirmText = "确认删除",
                onConfirm = onConfirm,
                onCancel = dismiss,
            )
        }
    }
}
