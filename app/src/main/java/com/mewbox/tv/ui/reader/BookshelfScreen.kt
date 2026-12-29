package com.mewbox.tv.ui.reader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.BookshelfFilter
import com.mewbox.tv.bean.BookshelfLayoutMode
import com.mewbox.tv.ui.components.glassTopBarSurface
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast

/**
 * 阅读模式主界面：纸感书架（无底部导航栏）
 * - 顶栏：左「书架」，右玻璃胶囊按钮（导入 / 设置）
 * - 内容：顶部「在读」书脊条（固定按最近阅读）+ 墨线阅读进度，下方网格 / 详情列表双视图
 * - 筛选分区行：全部 / 在读 / 未读 / 已读状态筛选 + 布局切换
 * - 长按弹出 MewSheetShell 底部操作抽屉
 */
@Composable
fun BookshelfScreen(
    onOpenBook: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BookshelfViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()

    var menuBook by remember { mutableStateOf<BookEntity?>(null) }
    var renameBook by remember { mutableStateOf<BookEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteConfirmBook by remember { mutableStateOf<BookEntity?>(null) }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        viewModel.importBooks(uris)
    }

    val launchImport = {
        picker.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream"))
    }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            AppToast.show(msg)
            viewModel.consumeMessage()
        }
    }

    val miniTtsBook = remember(ttsState.bookId, state.books) {
        state.books.firstOrNull { it.id == ttsState.bookId }
    }
    val showMiniTts = ttsState.isActive && !ttsState.isPreview

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BookshelfTopBar(
                importing = state.importing,
                onImport = launchImport,
                onOpenSettings = onOpenSettings,
            )

            if (state.books.isEmpty()) {
                EmptyBookshelf(
                    importing = state.importing,
                    onImport = launchImport,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 列数恒定：列表视图靠 span 跨满整行实现。若切布局时改 columns，
                // 整个网格会重新分列，全宽的「在读 / 全部」行会被带着重排并跳动。
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 10.dp,
                        bottom = if (showMiniTts) 104.dp else 32.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    // 顶部「在读」书脊条 + 墨线阅读进度（仅存在进行中的书籍时展示）
                    if (state.readingBooks.isNotEmpty()) {
                        item(
                            key = "reading_shelf",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            ReadingShelfSection(
                                books = state.readingBooks,
                                chapterTitles = state.chapterTitles,
                                ttsState = ttsState,
                                onRead = onOpenBook,
                                onListen = viewModel::startOrToggleBookTts,
                                onLongClick = { menuBook = it },
                            )
                        }
                    }

                    // 状态筛选 + 布局切换
                    item(
                        key = "section_all",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        BookshelfFilterHeader(
                            filterMode = state.filterMode,
                            filteredCount = state.filteredBooks.size,
                            layoutMode = state.layoutMode,
                            onFilterChange = viewModel::setFilterMode,
                            onToggleLayout = viewModel::toggleLayoutMode,
                        )
                    }

                    if (state.filteredBooks.isEmpty()) {
                        item(
                            key = "filter_empty",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            FilteredEmptyBookshelf(
                                hint = state.filterMode.emptyHint,
                                onShowAll = { viewModel.setFilterMode(BookshelfFilter.All) },
                            )
                        }
                    } else {
                        items(
                            state.filteredBooks,
                            key = { it.id },
                            span = {
                                if (state.layoutMode == BookshelfLayoutMode.Grid) {
                                    GridItemSpan(1)
                                } else {
                                    GridItemSpan(maxLineSpan)
                                }
                            },
                            contentType = { state.layoutMode },
                        ) { book ->
                            if (state.layoutMode == BookshelfLayoutMode.Grid) {
                                BookGridCard(
                                    book = book,
                                    isListening = ttsState.isActive && ttsState.bookId == book.id,
                                    onClick = { onOpenBook(book.id) },
                                    onLongClick = { menuBook = book },
                                )
                            } else {
                                val isPlayingThis = ttsState.isActive && ttsState.bookId == book.id &&
                                    ttsState.isPlayingOrLoading
                                BookListCard(
                                    book = book,
                                    chapterTitle = state.chapterTitles[book.id].orEmpty(),
                                    isListening = ttsState.isActive && ttsState.bookId == book.id,
                                    isPlaying = isPlayingThis,
                                    onClick = { onOpenBook(book.id) },
                                    onLongClick = { menuBook = book },
                                    onListenClick = { viewModel.startOrToggleBookTts(book) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showMiniTts) {
            MiniTtsFloatingBar(
                ttsState = ttsState,
                book = miniTtsBook,
                onOpen = { onOpenBook(ttsState.bookId) },
                onToggle = viewModel::toggleTtsPlayPause,
                onClose = viewModel::stopTts,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    }

    menuBook?.let { target ->
        val isListeningTarget = ttsState.isActive && ttsState.bookId == target.id && ttsState.isPlayingOrLoading
        BookActionSheet(
            book = target,
            chapterTitle = state.chapterTitles[target.id].orEmpty(),
            isListening = isListeningTarget,
            onRead = {
                menuBook = null
                onOpenBook(target.id)
            },
            onListen = {
                menuBook = null
                viewModel.startOrToggleBookTts(target)
            },
            onPinTop = {
                menuBook = null
                viewModel.pinBookToTop(target)
            },
            onRename = {
                menuBook = null
                renameInput = target.title
                renameBook = target
            },
            onDelete = {
                menuBook = null
                deleteConfirmBook = target
            },
            onDismiss = { menuBook = null },
        )
    }

    renameBook?.let { target ->
        BookRenameSheet(
            titleInput = renameInput,
            onTitleInputChange = { renameInput = it },
            onConfirm = { viewModel.renameBook(target.id, renameInput) },
            onDismiss = { renameBook = null },
        )
    }

    deleteConfirmBook?.let { target ->
        BookDeleteConfirmSheet(
            bookTitle = target.title,
            onConfirm = { viewModel.deleteBook(target) },
            onDismiss = { deleteConfirmBook = null },
        )
    }
}

@Composable
private fun BookshelfTopBar(
    importing: Boolean,
    onImport: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(60.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "书架",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircleActionButton(
                icon = Icons.Rounded.Add,
                contentDescription = "导入书籍",
                loading = importing,
                enabled = !importing,
                onClick = onImport,
            )
            GlassCircleActionButton(
                icon = Icons.Rounded.Settings,
                contentDescription = "阅读设置",
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun GlassCircleActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    loading: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .glassTopBarSurface(CircleShape, MewBoxTheme.colors.floatingCardBg)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
