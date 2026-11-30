package com.mewbox.tv.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mewbox.tv.ui.theme.MewBoxTheme
import kotlinx.coroutines.launch

/**
 * 全项目弹层（BottomSheet / 自绘覆盖层）唯一的样式与行为契约来源。
 *
 * 设计原则：统一「外壳」和「行为」，不统一「形态」和「内容」。
 * - 改圆角 / 背景 / 遮罩 / 内边距只需改本文件的 [OverlayTokens]。
 */
object OverlayTokens {

    /** 底部 Sheet 顶部圆角 */
    val SheetCorner = 16.dp

    val Padding = 20.dp
    val SheetMaxHeightFraction = 0.8f
    val ButtonCorner = 12.dp
    val ButtonHeight = 44.dp
    val ButtonSpacing = 10.dp

    /** 底部抽屉半透明遮罩色（跟随深浅色主题） */
    val ScrimColor: Color
        @Composable
        @ReadOnlyComposable
        get() = MewBoxTheme.colors.scrim

    val DarkBg = Color(0xFF211F26)
    val DarkContent = Color.White

    val DialogTitle: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurface

    val TextPrimary: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurface

    val TextSecondary: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurfaceVariant

    val SheetItemBg: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceVariant

    val OutlinedText: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.onSurfaceVariant

    val Accent: Color
        @Composable
        @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.primary
}

/** 配色变体：亮色卡片 / 播放器深色卡片 */
enum class MewOverlayVariant { Light, Dark }

/**
 * 提供给弹层内部按钮（如取消）的平滑退场关闭回调；
 * 底部抽屉会先下滑收起再移除窗口。
 */
val LocalMewOverlayDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * 统一的底部 Sheet 外壳。
 *
 * 内部统一负责：skipPartiallyExpanded、统一遮罩色 [OverlayTokens.ScrimColor]、
 * 容器色（亮色跟随主题、深色用令牌）、顶部圆角、dragHandle、返回键平滑收起、遥控器初始焦点。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MewSheetShell(
    onDismiss: () -> Unit,
    variant: MewOverlayVariant = MewOverlayVariant.Light,
    content: @Composable (focusModifier: Modifier) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var isDismissing by remember { mutableStateOf(false) }

    val dismissSheet: () -> Unit = {
        if (!isDismissing) {
            isDismissing = true
            scope.launch {
                sheetState.hide()
            }.invokeOnCompletion {
                if (!sheetState.isVisible) {
                    onDismiss()
                } else {
                    isDismissing = false
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = OverlayTokens.ScrimColor,
        containerColor = when (variant) {
            MewOverlayVariant.Light -> MaterialTheme.colorScheme.surface
            MewOverlayVariant.Dark -> OverlayTokens.DarkBg
        },
        contentColor = when (variant) {
            MewOverlayVariant.Light -> MaterialTheme.colorScheme.onSurface
            else -> OverlayTokens.DarkContent
        },
        shape = RoundedCornerShape(
            topStart = OverlayTokens.SheetCorner,
            topEnd = OverlayTokens.SheetCorner,
        ),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = if (variant == MewOverlayVariant.Light) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = if (MewBoxTheme.isDark) 0.25f else 0.35f)
                } else {
                    Color.White.copy(alpha = 0.35f)
                },
            )
        },
    ) {
        // 先平滑下滑收起再移除，避免直接硬销毁吞掉退场动画
        BackHandler(onBack = dismissSheet)
        // 等一帧让节点附着后再抢焦点
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
        }
        // 焦点必须落在 Sheet 内容容器上：挂在 ModalBottomSheet 根上会落到上半屏
        // 的 scrim 遮罩节点，遥控器按方向键无法进入下方的 Sheet 内容。
        CompositionLocalProvider(LocalMewOverlayDismiss provides dismissSheet) {
            content(
                Modifier
                    .focusRequester(focusRequester)
                    .focusable(),
            )
        }
    }
}

/**
 * 自绘覆盖层（右侧抽屉、侧边悬浮条等）共用的返回键契约。
 * 它们不经过 Sheet，需要自己接住返回键，行为与上面外壳保持一致。
 */
@Composable
fun MewOverlayBackHandler(
    enabled: Boolean = true,
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = enabled, onBack = onDismiss)
}

/** 自绘覆盖层共用的初始焦点契约：把遥控器焦点收进覆盖层内部。 */
@Composable
fun rememberOverlayFocusRequester(): FocusRequester {
    val focusRequester = remember { FocusRequester() }
    // 等一帧再请求，避免调用方节点尚未组合时请求被吞掉
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }
    return focusRequester
}

/**
 * 底部抽屉主确认按钮：主题主色填充、12dp 圆角、44dp 高度、零阴影。
 */
@Composable
fun MewSheetPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(OverlayTokens.ButtonHeight),
        shape = RoundedCornerShape(OverlayTokens.ButtonCorner),
        colors = ButtonDefaults.buttonColors(
            containerColor = primaryColor,
            contentColor = onPrimaryColor,
            disabledContainerColor = primaryColor.copy(alpha = 0.4f),
            disabledContentColor = onPrimaryColor.copy(alpha = 0.7f),
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 底部抽屉次级/取消按钮：浅灰底 [OverlayTokens.SheetItemBg]、12dp 圆角、44dp 高度、零阴影。
 */
@Composable
fun MewSheetSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val containerColor = OverlayTokens.SheetItemBg
    val contentColor = OverlayTokens.OutlinedText
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(OverlayTokens.ButtonHeight),
        shape = RoundedCornerShape(OverlayTokens.ButtonCorner),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor.copy(alpha = 0.5f),
            disabledContentColor = contentColor.copy(alpha = 0.5f),
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 底部抽屉标准双按钮栏（左取消次级按钮 + 右确定主按钮，等宽 10dp 间距）。
 */
@Composable
fun MewSheetActionRow(
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    cancelText: String = "取消",
    confirmEnabled: Boolean = true,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OverlayTokens.ButtonSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MewSheetSecondaryButton(
            text = cancelText,
            onClick = onCancel,
            modifier = Modifier.weight(1f),
        )
        MewSheetPrimaryButton(
            text = confirmText,
            onClick = onConfirm,
            enabled = confirmEnabled,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 底部抽屉统一单行输入框：浅灰底 [OverlayTokens.SheetItemBg]、12dp 圆角、聚焦主色描边、默认带一键清除。
 */
@Composable
fun MewSheetTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    readOnly: Boolean = false,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    var isFocused by remember { mutableStateOf(false) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val errorColor = MewBoxTheme.colors.errorText
    val borderColor by animateColorAsState(
        targetValue = when {
            isError -> errorColor
            isFocused && !readOnly -> primaryColor.copy(alpha = 0.55f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 160),
        label = "sheetInputBorder",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = OverlayTokens.TextPrimary,
            )
            Spacer(Modifier.height(7.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .clip(RoundedCornerShape(OverlayTokens.ButtonCorner))
                .background(OverlayTokens.SheetItemBg)
                .border(1.dp, borderColor, RoundedCornerShape(OverlayTokens.ButtonCorner))
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        color = OverlayTokens.TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    readOnly = readOnly,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = OverlayTokens.TextPrimary,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(primaryColor),
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused },
                )
            }

            if (trailingContent != null) {
                trailingContent()
            } else if (!readOnly && value.isNotEmpty()) {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除",
                        tint = OverlayTokens.TextSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}
