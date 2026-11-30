package com.mewbox.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.mewbox.tv.ui.navbar.FloatingNavBar
import com.mewbox.tv.ui.navbar.FloatingNavSearchButton
import com.mewbox.tv.ui.navbar.GlassTabItem
import com.mewbox.tv.ui.navbar.NavAxis
import com.mewbox.tv.ui.navbar.NavMetrics
import com.mewbox.tv.ui.theme.LiquidGlassDefaults
import com.mewbox.tv.ui.theme.MewBoxTheme

internal enum class MainTab(val label: String, val icon: ImageVector) {
    Home("首页", Icons.Rounded.Home),
    Keep("追剧", Icons.Rounded.VideoLibrary),
    Settings("设置", Icons.Rounded.Settings),
}

/**
 * 自适应悬浮底部导航栏：
 * - Android 12+ 真机：运行底层 :libs:backdrop 真实液态玻璃与折射
 * - Android 9 模拟器 / 低版本：运行方案 A 拟态玻璃（双色菲涅尔渐变描边 + 弹性滑动胶囊指示器）
 */
@Composable
internal fun AdaptiveFloatingNavBar(
    liquidGlassEnabled: Boolean,
    liquidBackdrop: LayerBackdrop?,
    tabs: List<MainTab>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (liquidGlassEnabled && liquidBackdrop != null) {
        val glassTabs = remember(tabs) {
            tabs.map { tab -> GlassTabItem(icon = tab.icon, label = tab.label) }
        }
        Row(
            modifier = modifier
                .widthIn(max = 356.dp)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp)
                .padding(bottom = NavMetrics.MARGIN_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FloatingNavBar(
                modifier = Modifier.weight(1f),
                backdrop = liquidBackdrop,
                axis = NavAxis.Horizontal,
                selectedTabIndex = { selectedTabIndex },
                onTabSelected = onSelectTab,
                tabs = glassTabs,
                config = LiquidGlassDefaults.Config,
                interactive = { true },
            )
            FloatingNavSearchButton(
                backdrop = liquidBackdrop,
                config = LiquidGlassDefaults.Config,
                onClick = onSearchClick,
            )
        }
    } else {
        Row(
            modifier = modifier
                .widthIn(max = 356.dp)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp)
                .padding(bottom = NavMetrics.MARGIN_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MewFloatingBottomBar(
                tabs = tabs,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = onSelectTab,
                modifier = Modifier.weight(1f),
            )
            MewFloatingSearchButton(
                onClick = onSearchClick,
            )
        }
    }
}

/**
 * 方案 A 拟态玻璃悬浮导航胶囊组件（全版本通用，雷神模拟器 Android 9 与低版本专属高质感呈现）
 * - 28dp 圆角半透明亚克力卡片
 * - 双色菲涅尔顶部高光边缘描边 + 微弱白色漫反射
 * - 选中的 Tab 胶囊滑块采用 Spring 阻尼弹性位移，模拟流体质感
 */
@Composable
private fun MewFloatingBottomBar(
    tabs: List<MainTab>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = CircleShape
    val extendedColors = MewBoxTheme.colors
    Surface(
        shape = shape,
        color = extendedColors.navBarFallbackBg,
        shadowElevation = 8.dp,
        border = BorderStroke(
            0.75.dp,
            Brush.verticalGradient(
                listOf(
                    extendedColors.glassBorderTop,
                    extendedColors.glassBorderBottom,
                ),
            ),
        ),
        modifier = modifier
            .height(NavMetrics.BAR_CROSS_DP.dp),
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        0f to extendedColors.glassGlossTop,
                        0.5f to Color.Transparent,
                    ),
                )
                .padding(4.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val tabWidth = maxWidth / tabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = tabWidth * selectedTabIndex,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "TabIndicatorOffset",
                )

                // 拟态流体滑动胶囊指示器
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(extendedColors.navPillIndicator)
                        .border(
                            width = 0.5.dp,
                            color = extendedColors.glassBorderTop,
                            shape = CircleShape,
                        ),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        val isSelected = selectedTabIndex == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelectTab(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                    },
                                    modifier = Modifier.size(22.dp),
                                )
                                if (isSelected) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MewFloatingSearchButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = MewBoxTheme.colors
    Surface(
        shape = CircleShape,
        color = extendedColors.navBarFallbackBg,
        shadowElevation = 8.dp,
        border = BorderStroke(
            0.75.dp,
            Brush.verticalGradient(
                listOf(
                    extendedColors.glassBorderTop,
                    extendedColors.glassBorderBottom,
                ),
            ),
        ),
        modifier = modifier
            .size(NavMetrics.BAR_CROSS_DP.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // clip 必须放在 Surface 内部：挂在外层 modifier 上会裁掉 Surface 的 elevation 投影
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        0f to extendedColors.glassGlossTop,
                        0.5f to Color.Transparent,
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索",
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}
