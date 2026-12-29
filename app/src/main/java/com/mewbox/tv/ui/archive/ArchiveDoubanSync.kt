package com.mewbox.tv.ui.archive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.mewbox.tv.api.douban.DoubanApi
import com.mewbox.tv.ui.components.MewProgressBar
import com.mewbox.tv.ui.components.glassTopBarSurface

/**
 * 观影记录海报加载模型：
 * 对豆瓣 CDN 图片自动注入 Referer 与浏览器 UA（防 418 / 403），非豆瓣图片原样透传。
 */
@Composable
internal fun rememberArchivePosterModel(posterUrl: String): Any {
    val context = LocalContext.current
    return remember(context, posterUrl) {
        if (DoubanApi.isDoubanImageUrl(posterUrl)) {
            ImageRequest.Builder(context)
                .data(posterUrl)
                .httpHeaders(
                    NetworkHeaders.Builder()
                        .set("Referer", DoubanApi.DOUBAN_REFERER)
                        .set("User-Agent", DoubanApi.BROWSER_UA)
                        .build(),
                )
                .build()
        } else {
            posterUrl
        }
    }
}

/**
 * 顶部豆瓣同步圆形玻璃按钮：
 * - 单击：已配置 uid 直接同步看过与在看，未配置则弹出 uid 设置抽屉；同步中单击不重复触发
 * - 长按：随时修改或清除豆瓣 uid
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DoubanSyncTopButton(
    isSyncing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .glassTopBarSurface(CircleShape, MaterialTheme.colorScheme.surfaceBright)
            .clip(CircleShape)
            .combinedClickable(
                enabled = !isSyncing,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (isSyncing) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Sync,
                contentDescription = "同步豆瓣记录",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * 观影记录顶部的非阻塞豆瓣同步进度条，支持随时取消。
 */
@Composable
internal fun DoubanSyncProgressBanner(
    syncState: DoubanSyncUiState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = syncState.isSyncing,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val progressText = when {
            syncState.totalInPhase > 0 ->
                "正在同步豆瓣「${syncState.phaseLabel}」 ${syncState.fetchedInPhase}/${syncState.totalInPhase}"
            syncState.fetchedInPhase > 0 ->
                "正在同步豆瓣「${syncState.phaseLabel}」 已获取 ${syncState.fetchedInPhase} 条"
            else ->
                "正在连接豆瓣拉取「${syncState.phaseLabel}」..."
        }
        val fraction = if (syncState.totalInPhase > 0) {
            (syncState.fetchedInPhase.toFloat() / syncState.totalInPhase.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = progressText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancel) {
                        Text("取消", fontSize = 13.sp)
                    }
                }
                if (syncState.totalInPhase > 0) {
                    MewProgressBar(
                        progress = fraction,
                        height = 3.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp),
                    )
                }
            }
        }
    }
}
