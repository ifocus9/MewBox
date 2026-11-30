package com.mewbox.tv.ui.archive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.components.PosterPlaceholder
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private enum class PendingDeleteTarget {
    Watch,
    Reading,
}

private data class PendingDeleteItem(
    val type: PendingDeleteTarget,
    val id: String,
    val title: String,
)

/**
 * 统一「观影与阅读记录」二级档案页：
 * - 顶部双文字 Tab（观影记录 | 阅读记录）+ HorizontalPager 左右切换
 * - 顶部精简统计卡 + 状态筛选胶囊 + 永久档案列表（点击找源搜索 / 本地续读，长按或管理删除写墓碑）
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
    var pendingDelete by remember { mutableStateOf<PendingDeleteItem?>(null) }

    val pagerState = rememberPagerState(initialPage = selectedTab, pageCount = { 2 })
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(selectedTab) {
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

    BackHandler(enabled = isManageMode) {
        isManageMode = false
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
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (isManageMode) isManageMode = false else onBack()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                ArchiveTextTabs(
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }

            val hasAnyItem = if (selectedTab == 0) {
                state.watchRecords.isNotEmpty()
            } else {
                state.readingRecords.isNotEmpty()
            }
            if (isManageMode) {
                TextButton(onClick = { isManageMode = false }) {
                    Icon(
                        imageVector = Icons.Rounded.Done,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("完成", fontWeight = FontWeight.Medium)
                }
            } else if (hasAnyItem) {
                IconButton(onClick = { isManageMode = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "管理记录",
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Spacer(Modifier.width(12.dp))
            }
        }

        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !isManageMode,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .navigationBarsPadding(),
        ) { page ->
            if (page == 0) {
                WatchArchiveTab(
                    state = state,
                    isManageMode = isManageMode,
                    onSelectFilter = viewModel::setWatchFilter,
                    onClickItem = { record ->
                        if (isManageMode) {
                            pendingDelete = PendingDeleteItem(PendingDeleteTarget.Watch, record.id, record.title)
                        } else {
                            onNavigateToSearch(record.title)
                        }
                    },
                    onDeleteRequest = { record ->
                        pendingDelete = PendingDeleteItem(PendingDeleteTarget.Watch, record.id, record.title)
                    },
                )
            } else {
                ReadingArchiveTab(
                    state = state,
                    isManageMode = isManageMode,
                    onSelectFilter = viewModel::setReadingFilter,
                    onClickItem = { record, localBook ->
                        if (isManageMode) {
                            pendingDelete = PendingDeleteItem(PendingDeleteTarget.Reading, record.id, record.title)
                        } else if (localBook != null) {
                            onOpenBook(localBook.id)
                        } else {
                            AppToast.show("重新导入同文件即可自动续读")
                        }
                    },
                    onDeleteRequest = { record ->
                        pendingDelete = PendingDeleteItem(PendingDeleteTarget.Reading, record.id, record.title)
                    },
                )
            }
        }
    }

    pendingDelete?.let { target ->
        ConfirmDeleteArchiveSheet(
            title = target.title,
            typeLabel = if (target.type == PendingDeleteTarget.Watch) "观影记录" else "阅读记录",
            onConfirm = {
                when (target.type) {
                    PendingDeleteTarget.Watch -> viewModel.deleteWatchRecord(target.id)
                    PendingDeleteTarget.Reading -> viewModel.deleteReadingRecord(target.id)
                }
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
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
                        .clickable { onSelect(index) }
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
            val indicatorWidth = 24.dp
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
    onSelectFilter: (ArchiveStatusFilter) -> Unit,
    onClickItem: (WatchRecordEntity) -> Unit,
    onDeleteRequest: (WatchRecordEntity) -> Unit,
) {
    val items = state.filteredWatchRecords
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "watch_stats") {
            ArchiveStatsCard(
                firstLabel = "累计已看",
                firstValue = state.watchStats.completedTotal,
                secondLabel = "今年已看",
                secondValue = state.watchStats.completedThisYear,
                thirdLabel = "在看",
                thirdValue = state.watchStats.inProgressCount,
            )
        }
        item(key = "watch_filters") {
            FilterCapsuleRow(
                selected = state.watchFilter,
                completedLabel = "已看",
                inProgressLabel = "在看",
                onSelect = onSelectFilter,
            )
        }
        if (items.isEmpty()) {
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
            items(items, key = { it.id }) { record ->
                WatchArchiveRow(
                    record = record,
                    isManageMode = isManageMode,
                    onClick = { onClickItem(record) },
                    onLongClick = { onDeleteRequest(record) },
                    onDeleteClick = { onDeleteRequest(record) },
                )
            }
        }
    }
}

@Composable
private fun ReadingArchiveTab(
    state: MediaArchiveUiState,
    isManageMode: Boolean,
    onSelectFilter: (ArchiveStatusFilter) -> Unit,
    onClickItem: (ReadingRecordEntity, BookEntity?) -> Unit,
    onDeleteRequest: (ReadingRecordEntity) -> Unit,
) {
    val items = state.filteredReadingRecords
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "reading_stats") {
            ArchiveStatsCard(
                firstLabel = "累计已读",
                firstValue = state.readingStats.completedTotal,
                secondLabel = "今年已读",
                secondValue = state.readingStats.completedThisYear,
                thirdLabel = "在读",
                thirdValue = state.readingStats.inProgressCount,
            )
        }
        item(key = "reading_filters") {
            FilterCapsuleRow(
                selected = state.readingFilter,
                completedLabel = "已读",
                inProgressLabel = "在读",
                onSelect = onSelectFilter,
            )
        }
        if (items.isEmpty()) {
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
            items(items, key = { it.id }) { record ->
                val localBook = state.localBookByHash[record.id]
                ReadingArchiveRow(
                    record = record,
                    localBook = localBook,
                    isManageMode = isManageMode,
                    onClick = { onClickItem(record, localBook) },
                    onLongClick = { onDeleteRequest(record) },
                    onDeleteClick = { onDeleteRequest(record) },
                )
            }
        }
    }
}

@Composable
private fun ArchiveStatsCard(
    firstLabel: String,
    firstValue: Int,
    secondLabel: String,
    secondValue: Int,
    thirdLabel: String,
    thirdValue: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            StatColumn(label = firstLabel, value = firstValue, modifier = Modifier.weight(1f))
            StatColumn(label = secondLabel, value = secondValue, modifier = Modifier.weight(1f))
            StatColumn(label = thirdLabel, value = thirdValue, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatColumn(
    label: String,
    value: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value.toString(),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FilterCapsuleRow(
    selected: ArchiveStatusFilter,
    completedLabel: String,
    inProgressLabel: String,
    onSelect: (ArchiveStatusFilter) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ArchiveStatusFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            val label = when (filter) {
                ArchiveStatusFilter.All -> "全部"
                ArchiveStatusFilter.Completed -> completedLabel
                ArchiveStatusFilter.InProgress -> inProgressLabel
            }
            val bg = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surface
            }
            val fg = if (isSelected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onSelect(filter) },
                shape = RoundedCornerShape(50),
                color = bg,
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchArchiveRow(
    record: WatchRecordEntity,
    isManageMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val isWatched = record.status == WatchRecordEntity.STATUS_WATCHED
    val extendedColors = MewBoxTheme.colors
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(68.dp)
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = record.title,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isWatched) extendedColors.successBg else MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = if (isWatched) "已看" else "在看",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isWatched) extendedColors.successText else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                val metaParts = buildList {
                    if (record.year.isNotBlank()) add(record.year)
                    when (record.mediaType) {
                        WatchRecordEntity.MEDIA_TYPE_MOVIE -> add("电影")
                        WatchRecordEntity.MEDIA_TYPE_TV -> add("剧集")
                    }
                    if (record.watchCount > 1) add("${record.watchCount}刷")
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                val progressText = buildString {
                    if (record.lastEpisodeName.isNotBlank()) {
                        append(record.lastEpisodeName)
                        append(" · ")
                    }
                    append("${(record.progress * 100f).toInt().coerceIn(0, 100)}%")
                    if (record.totalWatchedSeconds >= 60L) {
                        append(" · 累计")
                        append(formatDurationShort(record.totalWatchedSeconds))
                    }
                }
                Text(
                    text = progressText,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (record.progress > 0f) {
                    LinearProgressIndicator(
                        progress = { record.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape),
                    )
                }

                if (record.lastWatchedAt > 0L) {
                    Text(
                        text = formatDateTime(record.lastWatchedAt),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            }

            if (isManageMode) {
                IconButton(onClick = onDeleteClick) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReadingArchiveRow(
    record: ReadingRecordEntity,
    localBook: BookEntity?,
    isManageMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val isFinished = record.status == ReadingRecordEntity.STATUS_FINISHED
    val extendedColors = MewBoxTheme.colors
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 48.dp, height = 64.dp)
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
                        text = record.format.uppercase(Locale.ROOT),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = record.title,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isFinished) extendedColors.successBg else MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = if (isFinished) "已读" else "在读",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isFinished) extendedColors.successText else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                val subParts = buildList {
                    if (record.author.isNotBlank()) add(record.author)
                    add(if (localBook != null) "本地已关联" else "仅云端记录")
                }
                Text(
                    text = subParts.joinToString(" · "),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val chapterLine = buildString {
                    if (record.lastChapterTitle.isNotBlank()) {
                        append(record.lastChapterTitle)
                        append(" · ")
                    }
                    append("${(record.progress * 100f).toInt().coerceIn(0, 100)}%")
                    if (record.totalReadSeconds >= 60L) {
                        append(" · ")
                        append(formatDurationShort(record.totalReadSeconds))
                    }
                }
                Text(
                    text = chapterLine,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LinearProgressIndicator(
                    progress = { record.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape),
                )

                if (record.lastReadAt > 0L) {
                    Text(
                        text = formatDateTime(record.lastReadAt),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            }

            if (isManageMode) {
                IconButton(onClick = onDeleteClick) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmDeleteArchiveSheet(
    title: String,
    typeLabel: String,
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
                text = "删除$typeLabel",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "确定删除《$title》？删除后将在云同步时同步移除该条档案记录。",
                fontSize = 14.sp,
                color = OverlayTokens.TextSecondary,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    onClick = dismiss,
                    modifier = Modifier.weight(1f),
                ) { Text("取消") }
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("确认删除") }
            }
        }
    }
}

private fun formatDurationShort(totalSeconds: Long): String {
    val minutes = totalSeconds / 60L
    if (minutes < 60L) return "${minutes}分钟"
    val hours = minutes / 60L
    val remMin = minutes % 60L
    return if (remMin == 0L) "${hours}小时" else "${hours}小时${remMin}分"
}

private fun formatDateTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
