package com.mewbox.tv.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.MewSheetTextField
import com.mewbox.tv.ui.components.OverlayTokens
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun BookActionSheet(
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
internal fun BookRenameSheet(
    titleInput: String,
    onTitleInputChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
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
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = "重命名书籍",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(14.dp))
            MewSheetTextField(
                label = "书名",
                value = titleInput,
                onValueChange = onTitleInputChange,
                placeholder = "请输入书名",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                ),
            )
            Spacer(Modifier.height(18.dp))
            MewSheetActionRow(
                confirmText = "保存",
                onConfirm = {
                    onConfirm()
                    dismiss()
                },
                onCancel = dismiss,
                confirmEnabled = titleInput.isNotBlank(),
            )
        }
    }
}

@Composable
internal fun BookDeleteConfirmSheet(
    bookTitle: String,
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
                text = "移出书架",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = OverlayTokens.DialogTitle,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "确定删除《$bookTitle》？应用内的导入副本与阅读进度将一并清除。",
                fontSize = 14.sp,
                color = OverlayTokens.TextSecondary,
            )
            Spacer(Modifier.height(18.dp))
            MewSheetActionRow(
                confirmText = "删除",
                onConfirm = {
                    onConfirm()
                    dismiss()
                },
                onCancel = dismiss,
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

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    return when {
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", (bytes / 1024.0).coerceAtLeast(1.0))
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
