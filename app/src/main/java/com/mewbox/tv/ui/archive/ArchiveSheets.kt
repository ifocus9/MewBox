package com.mewbox.tv.ui.archive

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.ui.components.LocalMewOverlayDismiss
import com.mewbox.tv.ui.components.MewOverlayVariant
import com.mewbox.tv.ui.components.MewSheetActionRow
import com.mewbox.tv.ui.components.MewSheetShell
import com.mewbox.tv.ui.components.OverlayTokens

internal enum class ArchiveActionTarget {
    Watch,
    Reading,
}

internal data class ArchiveActionItem(
    val type: ArchiveActionTarget,
    val id: String,
    val title: String,
    val isCompleted: Boolean,
)

internal data class PendingDeleteBatch(
    val type: ArchiveActionTarget,
    val ids: Set<String>,
    val singleTitle: String? = null,
)

@Composable
internal fun ArchiveRecordActionSheet(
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
internal fun ConfirmDeleteArchiveSheet(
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
