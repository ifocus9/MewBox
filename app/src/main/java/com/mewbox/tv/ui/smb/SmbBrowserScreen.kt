package com.mewbox.tv.ui.smb

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.SmbFileItem
import com.mewbox.tv.bean.SmbFileType
import com.mewbox.tv.bean.SmbSortMode
import com.mewbox.tv.bean.SmbTransferDirection
import com.mewbox.tv.bean.SmbTransferStatus
import com.mewbox.tv.bean.SmbTransferTask
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.setting.SettingCard
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast

/**
 * SMB 局域网文件浏览器：支持共享列表、目录导航、电脑↔手机文件互传与点击直连播放视频。
 */
@Composable
fun SmbBrowserScreen(
    onBack: () -> Unit,
    onBackToSettings: () -> Unit,
    onPlayVideo: (connectionId: String, shareName: String, path: String) -> Unit,
    onEditText: (connectionId: String, shareName: String, path: String, isNew: Boolean) -> Unit,
    shouldRefresh: Boolean = false,
    onRefreshConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: SmbBrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showSortMenu by remember { mutableStateOf(false) }
    var showCreateMenu by remember { mutableStateOf(false) }
    var showCreateFileSheet by remember { mutableStateOf(false) }
    var showCreateFolderSheet by remember { mutableStateOf(false) }
    var showManualShareSheet by remember { mutableStateOf(false) }
    var showTransferQueueSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<SmbFileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<SmbFileItem?>(null) }
    var pendingSaveAsItem by remember { mutableStateOf<SmbFileItem?>(null) }

    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.uploadFiles(uris)
        }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val item = pendingSaveAsItem
        pendingSaveAsItem = null
        if (uri != null && item != null) {
            viewModel.downloadSaveAs(item, uri)
        }
    }

    BackHandler(enabled = state.canNavigateUp) {
        viewModel.navigateUp()
    }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(shouldRefresh) {
        if (shouldRefresh) {
            viewModel.refresh()
            onRefreshConsumed()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // 顶部栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (!viewModel.navigateUp()) {
                        onBack()
                    }
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.connection?.displayName ?: "SMB 文件",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.currentShare.isNotEmpty()) {
                    Text(
                        text = if (state.currentPath.isEmpty()) state.currentShare else "${state.currentShare}\\${state.currentPath}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.currentShare.isNotEmpty()) {
                IconButton(onClick = { uploadLauncher.launch(arrayOf("*/*")) }) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = "上传文件",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Box {
                    IconButton(onClick = { showCreateMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "新建",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    DropdownMenu(
                        expanded = showCreateMenu,
                        onDismissRequest = { showCreateMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("新建文件") },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Rounded.NoteAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showCreateMenu = false
                                showCreateFileSheet = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("新建文件夹") },
                            leadingIcon = {
                                Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                showCreateMenu = false
                                showCreateFolderSheet = true
                            },
                        )
                    }
                }
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "筛选与排序",
                            tint = if (state.videoOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("仅看视频文件") },
                            trailingIcon = if (state.videoOnly) {
                                { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            } else null,
                            onClick = {
                                showSortMenu = false
                                viewModel.toggleVideoOnly()
                            },
                        )
                        HorizontalDivider()
                        SmbSortMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label) },
                                trailingIcon = if (state.sortMode == mode) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                                } else null,
                                onClick = {
                                    showSortMenu = false
                                    viewModel.setSortMode(mode)
                                },
                            )
                        }
                    }
                }
            } else {
                IconButton(onClick = viewModel::refresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            IconButton(onClick = onBackToSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "返回软件设置",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        // 面包屑导航
        if (state.currentShare.isNotEmpty()) {
            SmbBreadcrumbBar(
                allowSwitchShare = state.connection?.shareName.isNullOrBlank(),
                shareName = state.currentShare,
                currentPath = state.currentPath,
                onRootSharesClick = viewModel::navigateToRootShares,
                onShareClick = { viewModel.openShare(state.currentShare) },
                onSegmentClick = viewModel::openDirectory,
            )
        }

        // 主内容区
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                state.loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.error != null -> {
                    SmbErrorState(
                        message = state.error.orEmpty(),
                        onRetry = viewModel::refresh,
                        onManualShare = if (state.currentShare.isEmpty()) {
                            { showManualShareSheet = true }
                        } else null,
                    )
                }
                state.currentShare.isEmpty() -> {
                    SmbShareListView(
                        shares = state.shares,
                        onSelectShare = viewModel::openShare,
                        onManualInputClick = { showManualShareSheet = true },
                    )
                }
                else -> {
                    val items = state.filteredAndSortedItems
                    if (items.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = if (state.videoOnly) "当前目录没有视频文件" else "当前目录为空",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items, key = { it.path }) { item ->
                                SmbFileRow(
                                    item = item,
                                    onClick = {
                                        when {
                                            item.isDirectory -> viewModel.openDirectory(item.path)
                                            item.fileType == SmbFileType.VIDEO -> {
                                                onPlayVideo(viewModel.connectionId, state.currentShare, item.path)
                                            }
                                            item.isEditableText -> onEditText(viewModel.connectionId, state.currentShare, item.path, false)
                                            else -> viewModel.downloadDefault(item)
                                        }
                                    },
                                    onPlay = {
                                        onPlayVideo(viewModel.connectionId, state.currentShare, item.path)
                                    },
                                    onEditText = {
                                        onEditText(viewModel.connectionId, state.currentShare, item.path, false)
                                    },
                                    onDownloadDefault = { viewModel.downloadDefault(item) },
                                    onSaveAs = {
                                        pendingSaveAsItem = item
                                        saveAsLauncher.launch(item.name)
                                    },
                                    onRename = { renameTarget = item },
                                    onDelete = { deleteTarget = item },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 底部传输任务悬浮条：退场动画期间用上一次非空任务快照兜底，避免列表清空瞬间崩溃或闪白
        var lastNonEmptyTasks by remember { mutableStateOf<List<SmbTransferTask>>(emptyList()) }
        LaunchedEffect(state.transferTasks) {
            if (state.transferTasks.isNotEmpty()) {
                lastNonEmptyTasks = state.transferTasks
            }
        }
        AnimatedVisibility(visible = state.transferTasks.isNotEmpty()) {
            SmbTransferSummaryBar(
                tasks = if (state.transferTasks.isNotEmpty()) state.transferTasks else lastNonEmptyTasks,
                onClick = { showTransferQueueSheet = true },
                onClearFinished = viewModel::clearFinishedTransfers,
            )
        }
    }

    if (showCreateFileSheet) {
        SmbNamePromptSheet(
            title = "新建文件",
            initialValue = "",
            placeholder = "例如：note.txt、subtitle.srt",
            confirmText = "创建",
            onConfirm = { name ->
                showCreateFileSheet = false
                viewModel.createFile(name) { shareName, createdItem ->
                    onEditText(viewModel.connectionId, shareName, createdItem.path, true)
                }
            },
            onDismiss = { showCreateFileSheet = false },
        )
    }

    if (showCreateFolderSheet) {
        SmbNamePromptSheet(
            title = "新建文件夹",
            initialValue = "",
            placeholder = "请输入文件夹名称",
            confirmText = "创建",
            onConfirm = { name ->
                showCreateFolderSheet = false
                viewModel.createFolder(name)
            },
            onDismiss = { showCreateFolderSheet = false },
        )
    }

    if (showManualShareSheet) {
        SmbNamePromptSheet(
            title = "输入共享名称",
            initialValue = "",
            placeholder = "例如：Users、Movies 或 D",
            confirmText = "打开",
            onConfirm = { share ->
                showManualShareSheet = false
                viewModel.openShare(share)
            },
            onDismiss = { showManualShareSheet = false },
        )
    }

    renameTarget?.let { target ->
        SmbNamePromptSheet(
            title = "重命名",
            initialValue = target.name,
            placeholder = "输入新名称",
            confirmText = "确定",
            onConfirm = { newName ->
                renameTarget = null
                viewModel.renameItem(target, newName)
            },
            onDismiss = { renameTarget = null },
        )
    }

    deleteTarget?.let { target ->
        SmbDeleteConfirmSheet(
            title = if (target.isDirectory) "删除文件夹？" else "删除文件？",
            message = if (target.isDirectory) {
                "将递归删除电脑上的文件夹「${target.name}」及其全部内容，操作不可恢复。"
            } else {
                "将从电脑共享目录删除「${target.name}」，操作不可恢复。"
            },
            onConfirm = {
                deleteTarget = null
                viewModel.deleteItem(target)
            },
            onDismiss = { deleteTarget = null },
        )
    }

    if (showTransferQueueSheet) {
        SmbTransferQueueSheet(
            tasks = state.transferTasks,
            onCancelTask = viewModel::cancelTransfer,
            onClearFinished = viewModel::clearFinishedTransfers,
            onDismiss = { showTransferQueueSheet = false },
        )
    }
}

@Composable
private fun SmbBreadcrumbBar(
    allowSwitchShare: Boolean,
    shareName: String,
    currentPath: String,
    onRootSharesClick: () -> Unit,
    onShareClick: () -> Unit,
    onSegmentClick: (String) -> Unit,
) {
    val segments = remember(currentPath) {
        currentPath.split('\\').filter { it.isNotBlank() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (allowSwitchShare) {
            Text(
                text = "共享",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRootSharesClick)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = shareName,
            fontSize = 13.sp,
            fontWeight = if (segments.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
            color = if (segments.isEmpty()) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onShareClick)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
        var accumulated = ""
        segments.forEachIndexed { index, segment ->
            accumulated = if (accumulated.isEmpty()) segment else "$accumulated\\$segment"
            val targetPath = accumulated
            val isLast = index == segments.lastIndex
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = segment,
                fontSize = 13.sp,
                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isLast) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = !isLast) { onSegmentClick(targetPath) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SmbShareListView(
    shares: List<String>,
    onSelectShare: (String) -> Unit,
    onManualInputClick: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (shares.isEmpty()) {
            item {
                SettingCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "未发现公开列出的共享文件夹",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "部分 Windows 系统会限制远程枚举共享名，你可以直接手动输入共享文件夹名称打开。",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onManualInputClick, shape = RoundedCornerShape(12.dp)) {
                            Text("输入共享名称")
                        }
                    }
                }
            }
        } else {
            items(shares, key = { it }) { share ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectShare(share) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderShared,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = share,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                TextButton(
                    onClick = onManualInputClick,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("没有找到？手动输入共享名")
                }
            }
        }
    }
}

@Composable
private fun SmbFileRow(
    item: SmbFileItem,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onEditText: () -> Unit,
    onDownloadDefault: () -> Unit,
    onSaveAs: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val (icon, tint) = smbFileIcon(item.fileType)
    val metaText = buildList {
        if (!item.isDirectory) add(formatByteSize(item.size))
        val time = formatModifiedTime(item.lastModifiedMs)
        if (time.isNotEmpty()) add(time)
    }.joinToString(" · ")

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(26.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metaText.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaText,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
                    if (!item.isDirectory) {
                        if (item.fileType == SmbFileType.VIDEO) {
                            DropdownMenuItem(
                                text = { Text("直接播放") },
                                onClick = {
                                    menuExpanded = false
                                    onPlay()
                                },
                            )
                        }
                        if (item.isEditableText) {
                            DropdownMenuItem(
                                text = { Text("编辑文本") },
                                onClick = {
                                    menuExpanded = false
                                    onEditText()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("下载到 Downloads/MewBox") },
                            onClick = {
                                menuExpanded = false
                                onDownloadDefault()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("另存为...") },
                            onClick = {
                                menuExpanded = false
                                onSaveAs()
                            },
                        )
                        HorizontalDivider()
                    }
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuExpanded = false
                            onRename()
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
}

@Composable
private fun smbFileIcon(type: SmbFileType): Pair<ImageVector, androidx.compose.ui.graphics.Color> {
    return when (type) {
        SmbFileType.DIRECTORY -> Icons.Rounded.Folder to MaterialTheme.colorScheme.primary
        SmbFileType.VIDEO -> Icons.Rounded.Movie to MaterialTheme.colorScheme.tertiary
        SmbFileType.AUDIO -> Icons.Rounded.AudioFile to MaterialTheme.colorScheme.secondary
        SmbFileType.IMAGE -> Icons.Rounded.Image to MaterialTheme.colorScheme.secondary
        SmbFileType.DOCUMENT -> Icons.Rounded.Description to MaterialTheme.colorScheme.onSurfaceVariant
        SmbFileType.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun SmbErrorState(
    message: String,
    onRetry: () -> Unit,
    onManualShare: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = message,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry, shape = RoundedCornerShape(12.dp)) {
                Text("重试")
            }
            if (onManualShare != null) {
                TextButton(onClick = onManualShare) {
                    Text("手动输入共享名")
                }
            }
        }
    }
}

@Composable
private fun SmbTransferSummaryBar(
    tasks: List<SmbTransferTask>,
    onClick: () -> Unit,
    onClearFinished: () -> Unit,
) {
    val running = tasks.filter { it.status == SmbTransferStatus.RUNNING }
    val latest = running.firstOrNull() ?: tasks.firstOrNull() ?: return
    val progress = if (latest.totalBytes > 0L) {
        (latest.transferredBytes.toFloat() / latest.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val dirLabel = if (latest.direction == SmbTransferDirection.DOWNLOAD) "下载" else "上传"
    val statusText = when {
        running.isNotEmpty() -> {
            val speed = formatTransferSpeed(latest.speedBytesPerSec)
            val countHint = if (running.size > 1) "等 ${running.size} 项" else ""
            "正在$dirLabel ${latest.fileName}$countHint ${if (speed.isNotEmpty()) "· $speed" else ""}"
        }
        latest.status == SmbTransferStatus.COMPLETED -> "已完成 ${latest.fileName}"
        latest.status == SmbTransferStatus.CANCELLED -> "已取消 ${latest.fileName}"
        else -> "传输失败：${latest.errorMessage ?: latest.fileName}"
    }

    Surface(
        tonalElevation = 3.dp,
        color = MewBoxTheme.colors.floatingCardBg,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (latest.direction == SmbTransferDirection.DOWNLOAD) {
                        Icons.Rounded.Download
                    } else {
                        Icons.Rounded.SwapVert
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (running.isEmpty()) {
                    Text(
                        text = "清除",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onClearFinished)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                } else {
                    Text(
                        text = "查看详情",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (running.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }
        }
    }
}

@Composable
private fun SmbTransferQueueSheet(
    tasks: List<SmbTransferTask>,
    onCancelTask: (String) -> Unit,
    onClearFinished: () -> Unit,
    onDismiss: () -> Unit,
) {
    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = OverlayTokens.Padding)
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "传输队列",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                TextButton(onClick = onClearFinished) {
                    Text("清空已完成")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (tasks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "暂无传输任务",
                        fontSize = 14.sp,
                        color = OverlayTokens.TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(tasks, key = { it.id }) { task ->
                        val dirLabel = if (task.direction == SmbTransferDirection.DOWNLOAD) "下载" else "上传"
                        val progress = if (task.totalBytes > 0L) {
                            (task.transferredBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "[$dirLabel] ${task.fileName}",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = OverlayTokens.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (task.status == SmbTransferStatus.RUNNING) {
                                    IconButton(
                                        onClick = { onCancelTask(task.id) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "取消",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                            if (task.status == SmbTransferStatus.RUNNING) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                )
                                val speed = formatTransferSpeed(task.speedBytesPerSec)
                                Text(
                                    text = "${formatByteSize(task.transferredBytes)} / ${formatByteSize(task.totalBytes)} ${if (speed.isNotEmpty()) "· $speed" else ""}",
                                    fontSize = 12.sp,
                                    color = OverlayTokens.TextSecondary,
                                )
                            } else {
                                val stateText = when (task.status) {
                                    SmbTransferStatus.COMPLETED -> "已完成 · ${task.savedLocationHint.orEmpty()}"
                                    SmbTransferStatus.CANCELLED -> "已取消"
                                    SmbTransferStatus.FAILED -> "失败：${task.errorMessage ?: "未知错误"}"
                                    SmbTransferStatus.RUNNING -> ""
                                }
                                Text(
                                    text = stateText,
                                    fontSize = 12.sp,
                                    color = if (task.status == SmbTransferStatus.FAILED) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        OverlayTokens.TextSecondary
                                    },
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
private fun SmbNamePromptSheet(
    title: String,
    initialValue: String,
    placeholder: String,
    confirmText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }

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
                .padding(horizontal = OverlayTokens.Padding)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(placeholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )
            MewSheetActionRow(
                confirmText = confirmText,
                onConfirm = {
                    val trimmed = text.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed)
                    }
                },
                onCancel = dismiss,
            )
        }
    }
}
