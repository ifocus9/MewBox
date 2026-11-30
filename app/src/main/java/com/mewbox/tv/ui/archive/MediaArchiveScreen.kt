package com.mewbox.tv.ui.archive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.ui.components.EmptyState
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewProgressBar
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.components.PosterPlaceholder
import com.mewbox.tv.ui.components.glassTopBarSurface
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast
import kotlin.math.abs

private enum class ArchiveActionTarget {
    Watch,
    Reading,
}

private data class ArchiveActionItem(
    val type: ArchiveActionTarget,
    val id: String,
    val title: String,
    val isCompleted: Boolean,
)

private data class PendingDeleteBatch(
    val type: ArchiveActionTarget,
    val ids: Set<String>,
    val singleTitle: String? = null,
)

/**
 * 统一「观影与阅读记录」二级档案页：
 * - 顶部双文字 Tab（观影记录 | 阅读记录）+ HorizontalPager 左右切换
 * - 胶囊筛选栏融合计数 + 按时间/进度排序切换 + iOS 风格时间分组卡片
 * - 长按单条修改状态/删除，右上角编辑按钮支持批量标记已看/已读与批量删除
 */
@Composable
fun MediaArchiveScreen(
    initialTab: String = "watch",
    onBack: () -> Unit,
    onNavigateToSearch: (String) -> Unit,
    onOpenBook: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MediaArchiveViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable(initialTab) {
        mutableIntStateOf(if (initialTab == "reading") 1 else 0)
    }
    var isManageMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var actionSheetItem by remember { mutableStateOf<ArchiveActionItem?>(null) }
    var pendingDelete by remember { mutableStateOf<PendingDeleteBatch?>(null) }

    val pagerState = rememberPagerState(initialPage = selectedTab, pageCount = { 2 })
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    val currentVisibleIds = remember(selectedTab, state.filteredWatchRecords, state.filteredReadingRecords) {
        if (selectedTab == 0) {
            state.filteredWatchRecords.map { it.id }
        } else {
            state.filteredReadingRecords.map { it.id }
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(selectedTab) {
        selectedIds = emptySet()
        if (pagerState.currentPage != selectedTab) {
            isProgrammaticScroll = true
            try {
                pagerState.animateScrollToPage(selectedTab)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            if (!isProgrammaticScroll && page != selectedTab) {
                selectedTab = page
            }
        }
    }

    LaunchedEffect(currentVisibleIds, isManageMode) {
        if (!isManageMode) {
            selectedIds = emptySet()
        } else {
            val validSet = currentVisibleIds.toSet()
            selectedIds = selectedIds.intersect(validSet)
        }
    }

    val exitManageMode: () -> Unit = {
        isManageMode = false
        selectedIds = emptySet()
    }

    BackHandler(enabled = isManageMode) {
        exitManageMode()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ArchiveTopBar(
            selectedTab = selectedTab,
            isManageMode = isManageMode,
            hasAnyItem = if (selectedTab == 0) state.watchRecords.isNotEmpty() else state.readingRecords.isNotEmpty(),
            selectedCount = selectedIds.size,
            isAllSelected = currentVisibleIds.isNotEmpty() && selectedIds.size == currentVisibleIds.size,
            onBack = { if (isManageMode) exitManageMode() else onBack() },
            onSelectTab = { selectedTab = it },
            onEnterManage = {
                selectedIds = emptySet()
                isManageMode = true
            },
            onToggleSelectAll = {
                selectedIds = if (selectedIds.size == currentVisibleIds.size) {
                    emptySet()
                } else {
                    currentVisibleIds.toSet()
                }
            },
            onExitManage = exitManageMode,
        )

        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !isManageMode,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .let { if (isManageMode) it else it.navigationBarsPadding() },
        ) { page ->
            if (page == 0) {
                WatchArchiveTab(
                    state = state,
                    isManageMode = isManageMode,
                    selectedIds = selectedIds,
                    onSelectFilter = viewModel::setWatchFilter,
                    onToggleSort = viewModel::toggleWatchSort,
                    onClickItem = { record ->
                        if (isManageMode) {
                            selectedIds = if (record.id in selectedIds) {
                                selectedIds - record.id
                            } else {
                                selectedIds + record.id
                            }
                        } else {
                            onNavigateToSearch(record.title)
                        }
                    },
                    onLongClickItem = { record ->
                        if (!isManageMode) {
                            actionSheetItem = ArchiveActionItem(
                                type = ArchiveActionTarget.Watch,
                                id = record.id,
                                title = record.title,
                                isCompleted = record.status == WatchRecordEntity.STATUS_WATCHED,
                            )
                        }
                    },
                )
            } else {
                ReadingArchiveTab(
                    state = state,
                    isManageMode = isManageMode,
                    selectedIds = selectedIds,
                    onSelectFilter = viewModel::setReadingFilter,
                    onToggleSort = viewModel::toggleReadingSort,
                    onClickItem = { record, localBook ->
                        if (isManageMode) {
                            selectedIds = if (record.id in selectedIds) {
                                selectedIds - record.id
                            } else {
                                selectedIds + record.id
                            }
                        } else if (localBook != null) {
                            onOpenBook(localBook.id)
                        } else {
                            AppToast.show("重新导入同文件即可自动续读")
                        }
                    },
                    onLongClickItem = { record ->
                        if (!isManageMode) {
                            actionSheetItem = ArchiveActionItem(
                                type = ArchiveActionTarget.Reading,
                                id = record.id,
                                title = record.title,
                                isCompleted = record.status == ReadingRecordEntity.STATUS_FINISHED,
                            )
                        }
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = isManageMode,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
        ) {
            val isWatchTab = selectedTab == 0
            ArchiveBatchActionBar(
                selectedCount = selectedIds.size,
                markCompletedLabel = if (isWatchTab) "标记已看" else "标记已读",
                onMarkCompleted = {
                    val ids = selectedIds
                    if (isWatchTab) {
                        viewModel.markWatchRecordsWatched(ids)
                    } else {
                        viewModel.markReadingRecordsFinished(ids)
                    }
                    exitManageMode()
                },
                onDeleteSelected = {
                    pendingDelete = PendingDeleteBatch(
                        type = if (isWatchTab) ArchiveActionTarget.Watch else ArchiveActionTarget.Reading,
                        ids = selectedIds,
                    )
                },
            )
        }
    }

    actionSheetItem?.let { item ->
        ArchiveRecordActionSheet(
            item = item,
            onToggleStatus = {
                when (item.type) {
                    ArchiveActionTarget.Watch -> viewModel.setWatchRecordStatus(item.id, watched = !item.isCompleted)
                    ArchiveActionTarget.Reading -> viewModel.setReadingRecordStatus(item.id, finished = !item.isCompleted)
                }
                actionSheetItem = null
            },
            onRequestDelete = {
                actionSheetItem = null
                pendingDelete = PendingDeleteBatch(
                    type = item.type,
                    ids = setOf(item.id),
                    singleTitle = item.title,
                )
            },
            onDismiss = { actionSheetItem = null },
        )
    }

    pendingDelete?.let { target ->
        ConfirmDeleteArchiveSheet(
            batch = target,
            onConfirm = {
                when (target.type) {
                    ArchiveActionTarget.Watch -> viewModel.deleteWatchRecords(target.ids)
                    ArchiveActionTarget.Reading -> viewModel.deleteReadingRecords(target.ids)
                }
                if (isManageMode) {
                    exitManageMode()
                }
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun ArchiveTopBar(
    selectedTab: Int,
    isManageMode: Boolean,
    hasAnyItem: Boolean,
    selectedCount: Int,
    isAllSelected: Boolean,
    onBack: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onEnterManage: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitManage: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }

        if (isManageMode) {
            Text(
                text = if (selectedCount > 0) "已选 $selectedCount 项" else "选择记录",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )
            TextButton(onClick = onToggleSelectAll) {
                Text(
                    text = if (isAllSelected) "取消全选" else "全选",
                    fontWeight = FontWeight.Medium,
                )
            }
            TextButton(onClick = onExitManage) {
                Text("完成", fontWeight = FontWeight.Medium)
            }
        } else {
            Box(modifier = Modifier.weight(1f)) {
                ArchiveTextTabs(
                    selectedIndex = selectedTab,
                    onSelect = onSelectTab,
                )
            }
            if (hasAnyItem) {
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(40.dp)
                        .glassTopBarSurface(CircleShape, MaterialTheme.colorScheme.surfaceBright)
                        .clip(CircleShape)
                        .clickable(onClick = onEnterManage),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "管理记录",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Spacer(Modifier.width(12.dp))
            }
        }
    }
}

@Composable
private fun ArchiveTextTabs(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val titles = listOf("观影记录", "阅读记录")
    val density = LocalDensity.current
    var tabBounds by remember { mutableStateOf(listOf(0f to 0f, 0f to 0f)) }

    Box(modifier = Modifier.padding(horizontal = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            titles.forEachIndexed { index, label ->
                val isSelected = selectedIndex == index
                val color by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onBackground
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    },
                    animationSpec = tween(180),
                    label = "archiveTabColor_$index",
                )
                Box(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            val left = coords.positionInParent().x
                            val width = coords.size.width.toFloat()
                            val prev = tabBounds[index]
                            if (abs(prev.first - left) > 0.5f || abs(prev.second - width) > 0.5f) {
                                tabBounds = tabBounds.toMutableList().apply { set(index, left to width) }
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(index) },
                        )
                        .padding(vertical = 10.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 18.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = color,
                    )
                }
            }
        }

        val (rawLeft, rawWidth) = tabBounds[selectedIndex]
        if (rawWidth > 0f) {
            val indicatorWidth = 22.dp
            val targetOffset = with(density) { (rawLeft + rawWidth / 2f).toDp() - indicatorWidth / 2 }
            val animatedOffset by animateDpAsState(
                targetValue = targetOffset,
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                label = "archiveTabIndicator",
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = animatedOffset, y = (-2).dp)
                    .width(indicatorWidth)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun WatchArchiveTab(
    state: MediaArchiveUiState,
    isManageMode: Boolean,
    selectedIds: Set<String>,
    onSelectFilter: (ArchiveStatusFilter) -> Unit,
    onToggleSort: () -> Unit,
    onClickItem: (WatchRecordEntity) -> Unit,
    onLongClickItem: (WatchRecordEntity) -> Unit,
) {
    val items = state.filteredWatchRecords
    val groups = remember(items, state.watchSort) {
        groupArchiveItems(
            items = items,
            sortMode = state.watchSort,
            timestampOf = { it.lastWatchedAt.takeIf { ts -> ts > 0L } ?: it.updatedAt },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = if (isManageMode) 20.dp else 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "watch_controls") {
            ArchiveFilterSortBar(
                selectedFilter = state.watchFilter,
                counts = state.watchCounts,
                inProgressLabel = "在看",
                completedLabel = "已看",
                sortMode = state.watchSort,
                onSelectFilter = onSelectFilter,
                onToggleSort = onToggleSort,
            )
        }
        if (groups.isEmpty()) {
            item(key = "watch_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                ) {
                    EmptyState(message = "暂无观影档案\n观看影片满 2 分钟或达 15% 自动收录")
                }
            }
        } else {
            items(groups, key = { "watch_${it.key}" }) { group ->
                ArchiveGroupSection(
                    title = group.label,
                    count = group.items.size,
                ) {
                    group.items.forEachIndexed { index, record ->
                        if (index > 0) {
                            ArchiveGroupDivider()
                        }
                        WatchArchiveRow(
                            record = record,
                            isManageMode = isManageMode,
                            isSelected = record.id in selectedIds,
                            onClick = { onClickItem(record) },
                            onLongClick = { onLongClickItem(record) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingArchiveTab(
    state: MediaArchiveUiState,
    isManageMode: Boolean,
    selectedIds: Set<String>,
    onSelectFilter: (ArchiveStatusFilter) -> Unit,
    onToggleSort: () -> Unit,
    onClickItem: (ReadingRecordEntity, BookEntity?) -> Unit,
    onLongClickItem: (ReadingRecordEntity) -> Unit,
) {
    val items = state.filteredReadingRecords
    val groups = remember(items, state.readingSort) {
        groupArchiveItems(
            items = items,
            sortMode = state.readingSort,
            timestampOf = { it.lastReadAt.takeIf { ts -> ts > 0L } ?: it.updatedAt },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = if (isManageMode) 20.dp else 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "reading_controls") {
            ArchiveFilterSortBar(
                selectedFilter = state.readingFilter,
                counts = state.readingCounts,
                inProgressLabel = "在读",
                completedLabel = "已读",
                sortMode = state.readingSort,
                onSelectFilter = onSelectFilter,
                onToggleSort = onToggleSort,
            )
        }
        if (groups.isEmpty()) {
            item(key = "reading_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                ) {
                    EmptyState(message = "暂无阅读档案\n阅读或听书时自动记录章节进度")
                }
            }
        } else {
            items(groups, key = { "reading_${it.key}" }) { group ->
                ArchiveGroupSection(
                    title = group.label,
                    count = group.items.size,
                ) {
                    group.items.forEachIndexed { index, record ->
                        if (index > 0) {
                            ArchiveGroupDivider()
                        }
                        val localBook = state.localBookByHash[record.id]
                        ReadingArchiveRow(
                            record = record,
                            localBook = localBook,
                            isManageMode = isManageMode,
                            isSelected = record.id in selectedIds,
                            onClick = { onClickItem(record, localBook) },
                            onLongClick = { onLongClickItem(record) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveFilterSortBar(
    selectedFilter: ArchiveStatusFilter,
    counts: ArchiveCounts,
    inProgressLabel: String,
    completedLabel: String,
    sortMode: ArchiveSortMode,
    onSelectFilter: (ArchiveStatusFilter) -> Unit,
    onToggleSort: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArchiveStatusFilter.entries.forEach { filter ->
                val isSelected = filter == selectedFilter
                val label = when (filter) {
                    ArchiveStatusFilter.All -> "全部"
                    ArchiveStatusFilter.InProgress -> inProgressLabel
                    ArchiveStatusFilter.Completed -> completedLabel
                }
                val count = counts.countFor(filter)
                val bg = if (isSelected) {
                    MaterialTheme.colorScheme.onBackground
                } else {
                    MaterialTheme.colorScheme.surface
                }
                val fg = if (isSelected) {
                    MaterialTheme.colorScheme.background
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelectFilter(filter) },
                    shape = RoundedCornerShape(50),
                    color = bg,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                        )
                        Text(
                            text = count.toString(),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = fg.copy(alpha = 0.72f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onToggleSort),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "切换排序",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = sortMode.label,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ArchiveGroupSection(
    title: String,
    count: Int,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "$count 项",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun ArchiveGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchArchiveRow(
    record: WatchRecordEntity,
    isManageMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val isWatched = record.status == WatchRecordEntity.STATUS_WATCHED
    val subtitle = remember(record) { buildWatchSubtitle(record) }
    val timeText = remember(record.lastWatchedAt, record.finishedAt) {
        val ts = record.lastWatchedAt.takeIf { it > 0L } ?: record.finishedAt
        if (ts > 0L) formatArchiveShortDateTime(ts) else ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isManageMode) {
            ArchiveSelectionCheckbox(isSelected = isSelected)
            Spacer(Modifier.width(10.dp))
        }

        Box(
            modifier = Modifier
                .width(56.dp)
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(10.dp)),
        ) {
            var loadFailed by remember(record.posterUrl) { mutableStateOf(false) }
            if (record.posterUrl.isNotBlank() && !loadFailed) {
                AsyncImage(
                    model = record.posterUrl,
                    contentDescription = record.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onState = { state ->
                        if (state is AsyncImagePainter.State.Error) {
                            loadFailed = true
                        }
                    },
                )
            } else {
                PosterPlaceholder(title = record.title, modifier = Modifier.fillMaxSize())
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = record.title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isWatched) {
                ArchiveCompletedStatusRow(
                    badgeText = "已看完",
                    timeText = timeText,
                )
            } else {
                ArchiveProgressRow(progress = record.progress)
            }
        }

        if (!isManageMode) {
            Spacer(Modifier.width(10.dp))
            ArchiveResumeButton(
                contentDescription = "续播 ${record.title}",
                onClick = onClick,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReadingArchiveRow(
    record: ReadingRecordEntity,
    localBook: BookEntity?,
    isManageMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val isFinished = record.status == ReadingRecordEntity.STATUS_FINISHED
    val hasLocalBook = localBook != null
    val subtitle = remember(record, hasLocalBook) { buildReadingSubtitle(record, hasLocalBook) }
    val timeText = remember(record.lastReadAt, record.finishedAt) {
        val ts = record.lastReadAt.takeIf { it > 0L } ?: record.finishedAt
        if (ts > 0L) formatArchiveShortDateTime(ts) else ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isManageMode) {
            ArchiveSelectionCheckbox(isSelected = isSelected)
            Spacer(Modifier.width(10.dp))
        }

        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 66.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.AutoStories,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = record.format.uppercase(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = record.title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isFinished) {
                ArchiveCompletedStatusRow(
                    badgeText = "已读完",
                    timeText = timeText,
                )
            } else {
                ArchiveProgressRow(progress = record.progress)
            }
        }

        if (!isManageMode) {
            Spacer(Modifier.width(10.dp))
            ArchiveResumeButton(
                contentDescription = "续读 ${record.title}",
                onClick = onClick,
            )
        }
    }
}

@Composable
private fun ArchiveSelectionCheckbox(isSelected: Boolean) {
    Icon(
        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
        contentDescription = if (isSelected) "已选中" else "未选中",
        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier.size(22.dp),
    )
}

@Composable
private fun ArchiveCompletedStatusRow(
    badgeText: String,
    timeText: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MewBoxTheme.colors.successText,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = badgeText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (timeText.isNotBlank()) {
            Text(
                text = timeText,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun ArchiveProgressRow(progress: Float) {
    val clamped = progress.coerceIn(0f, 1f)
    val percent = (clamped * 100f).toInt().coerceIn(0, 100)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MewProgressBar(
            progress = if (clamped > 0f) clamped.coerceAtLeast(0.02f) else 0f,
            height = 3.dp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$percent%",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ArchiveResumeButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ArchiveBatchActionBar(
    selectedCount: Int,
    markCompletedLabel: String,
    onMarkCompleted: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    val hasSelection = selectedCount > 0
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    onClick = onMarkCompleted,
                    enabled = hasSelection,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (hasSelection) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircleOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = markCompletedLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                TextButton(
                    onClick = onDeleteSelected,
                    enabled = hasSelection,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (hasSelection) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = MaterialTheme.colorScheme.error,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "删除",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchiveRecordActionSheet(
    item: ArchiveActionItem,
    onToggleStatus: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isWatch = item.type == ArchiveActionTarget.Watch
    val toggleLabel = when {
        isWatch && item.isCompleted -> "标记为在看"
        isWatch -> "标记为已看"
        item.isCompleted -> "标记为在读"
        else -> "标记为已读"
    }
    val deleteLabel = if (isWatch) "删除观影记录" else "删除阅读记录"

    MewSheetShell(
        onDismiss = onDismiss,
        variant = MewOverlayVariant.Light,
    ) { focusModifier ->
        Column(
            modifier = focusModifier
                .fillMaxWidth()
                .padding(horizontal = OverlayTokens.Padding)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = item.title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            ArchiveSheetOptionRow(
                icon = if (item.isCompleted) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.CheckCircleOutline,
                label = toggleLabel,
                tint = if (item.isCompleted) OverlayTokens.TextPrimary else MaterialTheme.colorScheme.primary,
                onClick = onToggleStatus,
            )
            ArchiveSheetOptionRow(
                icon = Icons.Rounded.DeleteOutline,
                label = deleteLabel,
                tint = MaterialTheme.colorScheme.error,
                onClick = onRequestDelete,
            )
        }
    }
}

@Composable
private fun ArchiveSheetOptionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = OverlayTokens.SheetItemBg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = tint,
            )
        }
    }
}

@Composable
private fun ConfirmDeleteArchiveSheet(
    batch: PendingDeleteBatch,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val typeLabel = if (batch.type == ArchiveActionTarget.Watch) "观影记录" else "阅读记录"
    val message = if (batch.ids.size == 1 && !batch.singleTitle.isNullOrBlank()) {
        "确定删除《${batch.singleTitle}》？删除后将在云同步时同步移除该条档案记录。"
    } else {
        "确定删除所选的 ${batch.ids.size} 条$typeLabel？删除后将在云同步时同步移除这些档案记录。"
    }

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
                text = "删除$typeLabel",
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
