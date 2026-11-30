package com.mewbox.tv.ui.reader

import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.BookshelfLayoutMode
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens
import com.mewbox.tv.ui.components.glassTopBarSurface
import com.mewbox.tv.ui.theme.MewBoxTheme
import com.mewbox.tv.util.AppToast
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 阅读模式主界面：精装书房风格（无底部导航栏）
 * - 顶栏：左「书架」，右玻璃胶囊按钮（视图切换 / 导入 / 设置）
 * - 内容：顶部「继续阅读」Hero 焦点大卡 + 下方精装网格 / 详情列表双视图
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
    val showMiniTts = ttsState.isActive && ttsState.bookId != "__preview__"

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BookshelfTopBar(
                bookCount = state.books.size,
                layoutMode = state.layoutMode,
                importing = state.importing,
                onToggleLayout = viewModel::toggleLayoutMode,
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
                val heroBook = state.books.first()
                val columnCount = if (state.layoutMode == BookshelfLayoutMode.Grid) 3 else 1

                LazyVerticalGrid(
                    columns = GridCells.Fixed(columnCount),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 10.dp,
                        bottom = if (showMiniTts) 104.dp else 32.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(
                        if (state.layoutMode == BookshelfLayoutMode.Grid) 18.dp else 12.dp,
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    // 顶部「继续阅读」焦点大卡
                    item(
                        key = "hero_${heroBook.id}",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        val isListeningHero = ttsState.isActive && ttsState.bookId == heroBook.id &&
                            (ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading)
                        ContinueReadingHeroCard(
                            book = heroBook,
                            chapterTitle = state.chapterTitles[heroBook.id].orEmpty(),
                            isListening = isListeningHero,
                            onRead = { onOpenBook(heroBook.id) },
                            onListen = { viewModel.startOrToggleBookTts(heroBook) },
                            onLongClick = { menuBook = heroBook },
                        )
                    }

                    // 分区标题
                    item(
                        key = "section_all",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Text(
                            text = "全部藏书",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                        )
                    }

                    if (state.layoutMode == BookshelfLayoutMode.Grid) {
                        items(state.books, key = { it.id }) { book ->
                            BookGridCard(
                                book = book,
                                isListening = ttsState.isActive && ttsState.bookId == book.id,
                                onClick = { onOpenBook(book.id) },
                                onLongClick = { menuBook = book },
                            )
                        }
                    } else {
                        items(state.books, key = { it.id }) { book ->
                            val isPlayingThis = ttsState.isActive && ttsState.bookId == book.id &&
                                (ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading)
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

    // 长按底部操作抽屉（MewSheetShell）
    menuBook?.let { target ->
        val isListeningTarget = ttsState.isActive && ttsState.bookId == target.id &&
            (ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading)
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

    // 重命名底部抽屉
    renameBook?.let { target ->
        MewSheetShell(
            onDismiss = { renameBook = null },
            variant = MewOverlayVariant.Light,
        ) { focusModifier ->
            val dismiss = LocalMewOverlayDismiss.current ?: { renameBook = null }
            Column(
                modifier = focusModifier
                    .fillMaxWidth()
                    .padding(horizontal = OverlayTokens.Padding)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "重命名书籍",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("书名") },
                    modifier = Modifier.fillMaxWidth(),
                )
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
                            viewModel.renameBook(target.id, renameInput)
                            dismiss()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("保存") }
                }
            }
        }
    }

    // 删除确认底部抽屉
    deleteConfirmBook?.let { target ->
        MewSheetShell(
            onDismiss = { deleteConfirmBook = null },
            variant = MewOverlayVariant.Light,
        ) { focusModifier ->
            val dismiss = LocalMewOverlayDismiss.current ?: { deleteConfirmBook = null }
            Column(
                modifier = focusModifier
                    .fillMaxWidth()
                    .padding(horizontal = OverlayTokens.Padding)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = "移出书架",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = OverlayTokens.DialogTitle,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "确定删除《${target.title}》？应用内的导入副本与阅读进度将一并清除。",
                    fontSize = 14.sp,
                    color = OverlayTokens.TextSecondary,
                )
                Spacer(Modifier.height(18.dp))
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
                            viewModel.deleteBook(target)
                            dismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        modifier = Modifier.weight(1f),
                    ) { Text("删除") }
                }
            }
        }
    }
}

@Composable
private fun BookshelfTopBar(
    bookCount: Int,
    layoutMode: BookshelfLayoutMode,
    importing: Boolean,
    onToggleLayout: () -> Unit,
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
        if (bookCount > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$bookCount",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (bookCount > 0) {
                GlassCircleActionButton(
                    icon = if (layoutMode == BookshelfLayoutMode.Grid) {
                        Icons.AutoMirrored.Rounded.ViewList
                    } else {
                        Icons.Rounded.GridView
                    },
                    contentDescription = "切换视图",
                    onClick = onToggleLayout,
                )
            }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReadingHeroCard(
    book: BookEntity,
    chapterTitle: String,
    isListening: Boolean,
    onRead: () -> Unit,
    onListen: () -> Unit,
    onLongClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val progressPct = (book.progress * 100f).roundToInt()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(onClick = onRead, onLongClick = onLongClick),
        shape = RoundedCornerShape(20.dp),
        color = MewBoxTheme.colors.floatingCardBg,
        shadowElevation = 2.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookCoverArt(
                    book = book,
                    isListening = isListening,
                    modifier = Modifier.width(96.dp),
                    cornerRadius = 11.dp,
                )
                Spacer(Modifier.width(16.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "正在阅读",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primary,
                    )
                    Text(
                        text = book.title,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 22.sp,
                    )
                    Text(
                        text = chapterTitle.ifBlank { "共 ${book.chapterCount} 章" },
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(book.progress.coerceIn(0f, 1f))
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(primary),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "$progressPct%",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onRead,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp),
                        ) {
                            Text("继续阅读", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        FilledTonalIconButton(
                            onClick = onListen,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (isListening) primary else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            ),
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                                contentDescription = if (isListening) "暂停听书" else "开始听书",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookGridCard(
    book: BookEntity,
    isListening: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val progressText = formatGridProgress(book.progress)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        BookCoverArt(
            book = book,
            isListening = isListening,
            progressBadge = progressText,
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 11.dp,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookListCard(
    book: BookEntity,
    chapterTitle: String,
    isListening: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onListenClick: () -> Unit,
) {
    val progressPct = (book.progress * 100f).roundToInt()
    val relativeTime = remember(book.lastReadAt) {
        DateUtils.getRelativeTimeSpanString(
            book.lastReadAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(16.dp),
        color = MewBoxTheme.colors.floatingCardBg,
        border = BorderStroke(0.5.dp, MewBoxTheme.colors.subtleBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCoverArt(
                book = book,
                isListening = isListening,
                compact = true,
                modifier = Modifier.width(56.dp),
                cornerRadius = 7.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = book.title,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = chapterTitle.ifBlank { "${book.chapterCount} 章" },
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { book.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(3.5.dp)
                            .clip(CircleShape),
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${book.bookFormat.label} · $progressPct% · $relativeTime",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalIconButton(
                onClick = onListenClick,
                modifier = Modifier.size(36.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (isPlaying) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                    contentDescription = if (isPlaying) "暂停" else "听书",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun BookActionSheet(
    book: BookEntity,
    chapterTitle: String,
    isListening: Boolean,
    onRead: () -> Unit,
    onListen: () -> Unit,
    onPinTop: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val progressPct = (book.progress * 100f).roundToInt()
    val sizeText = remember(book.fileSize) { formatFileSize(book.fileSize) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookCoverArt(
                    book = book,
                    compact = true,
                    modifier = Modifier.width(50.dp),
                    cornerRadius = 7.dp,
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = OverlayTokens.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = buildString {
                            append(book.bookFormat.label)
                            append(" · ${book.chapterCount} 章")
                            append(" · $sizeText")
                            append(" · 已读 $progressPct%")
                        },
                        fontSize = 12.5.sp,
                        color = OverlayTokens.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chapterTitle.isNotBlank()) {
                        Text(
                            text = chapterTitle,
                            fontSize = 12.sp,
                            color = OverlayTokens.Accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            SheetActionItem(
                icon = Icons.AutoMirrored.Rounded.MenuBook,
                label = "继续阅读",
                onClick = { dismiss(); onRead() },
            )
            SheetActionItem(
                icon = if (isListening) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                label = if (isListening) "暂停听书" else "开始听书",
                onClick = { dismiss(); onListen() },
            )
            SheetActionItem(
                icon = Icons.Rounded.VerticalAlignTop,
                label = "置顶到最近阅读",
                onClick = { dismiss(); onPinTop() },
            )
            SheetActionItem(
                icon = Icons.Rounded.Edit,
                label = "重命名书籍",
                onClick = { dismiss(); onRename() },
            )
            SheetActionItem(
                icon = Icons.Rounded.DeleteOutline,
                label = "移出书架",
                tint = MaterialTheme.colorScheme.error,
                onClick = { dismiss(); onDelete() },
            )
        }
    }
}

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = OverlayTokens.TextPrimary,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Medium,
            color = tint,
        )
    }
}

@Composable
private fun EmptyBookshelf(
    importing: Boolean,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MewBoxTheme.colors.floatingCardBg,
            border = BorderStroke(0.75.dp, MewBoxTheme.colors.subtleBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(72.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "书架空空如也",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "本地导入即刻阅读，不启动后台视频服务",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("TXT 自动分章", "EPUB 封面目录", "Edge 听书").forEach { tag ->
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = tag,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
                Button(
                    onClick = onImport,
                    enabled = !importing,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (importing) "导入中…" else "导入本地书籍")
                }
            }
        }
    }
}

@Composable
private fun MiniTtsFloatingBar(
    ttsState: TtsUiState,
    book: BookEntity?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPlaying = ttsState.status == TtsPlaybackStatus.Playing || ttsState.status == TtsPlaybackStatus.Loading
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(20.dp),
        color = MewBoxTheme.colors.floatingCardBg,
        shadowElevation = 8.dp,
        border = BorderStroke(0.75.dp, MewBoxTheme.colors.subtleBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (book != null) {
                BookCoverArt(
                    book = book,
                    compact = true,
                    modifier = Modifier.width(34.dp),
                    cornerRadius = 6.dp,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = 6.dp)
                        .size(22.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ttsState.bookTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = ttsState.errorMessage ?: ttsState.chapterTitle.ifBlank { "听书中" },
                    fontSize = 12.sp,
                    color = if (ttsState.errorMessage != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "停止听书",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatGridProgress(progress: Float): String? {
    val pct = (progress * 100f).roundToInt()
    return when {
        pct <= 0 -> null
        pct >= 100 -> "已读完"
        else -> "$pct%"
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    return when {
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", (bytes / 1024.0).coerceAtLeast(1.0))
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
