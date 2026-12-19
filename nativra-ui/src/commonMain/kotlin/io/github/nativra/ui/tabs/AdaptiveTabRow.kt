package io.github.nativra.ui.tabs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Indication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nativra.ui.ExperimentalNativraUiApi
import kotlin.math.roundToInt

/**
 * Describes a single tab item rendered inside [AdaptiveTabRow] or [AdaptiveScrollableTabRow].
 *
 * Supports text-only, icon + text, and icon-only layouts.
 */
@Immutable
data class AdaptiveTabItem(
    val label: String? = null,
    val icon: ImageVector? = null,
    val contentDescription: String? = label,
    val enabled: Boolean = true,
) {
    init {
        require(label != null || icon != null) {
            "AdaptiveTabItem requires at least a label or an icon."
        }
    }
}

/**
 * An adaptive segmented pill tab row with a smooth spring-animated active pill indicator.
 *
 * On iOS it uses Cupertino / Liquid Glass track and capsule styling with zero Material ripple.
 * On Android, Desktop, and Web it uses Material 3 color tokens and subtle touch feedback.
 *
 * Set [scrollable] to `true` (or use [AdaptiveScrollableTabRow]) for horizontally scrollable tabs
 * with zero text truncation and automatic smooth centering of the selected tab.
 */
@ExperimentalNativraUiApi
@Composable
expect fun AdaptiveTabRow(
    selectedTabIndex: Int,
    tabs: List<AdaptiveTabItem>,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    equalWidth: Boolean = false,
    containerColor: Color = Color.Unspecified,
    indicatorColor: Color = Color.Unspecified,
    selectedContentColor: Color = Color.Unspecified,
    unselectedContentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = PaddingValues(4.dp),
)

/**
 * Convenience composable for horizontally scrollable [AdaptiveTabRow] with automatic centering
 * of the selected tab when tapped.
 */
@ExperimentalNativraUiApi
@Composable
fun AdaptiveScrollableTabRow(
    selectedTabIndex: Int,
    tabs: List<AdaptiveTabItem>,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    indicatorColor: Color = Color.Unspecified,
    selectedContentColor: Color = Color.Unspecified,
    unselectedContentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = PaddingValues(4.dp),
) {
    AdaptiveTabRow(
        selectedTabIndex = selectedTabIndex,
        tabs = tabs,
        onTabSelected = onTabSelected,
        modifier = modifier,
        scrollable = true,
        equalWidth = false,
        containerColor = containerColor,
        indicatorColor = indicatorColor,
        selectedContentColor = selectedContentColor,
        unselectedContentColor = unselectedContentColor,
        contentPadding = contentPadding,
    )
}

@Immutable
internal data class SegmentedTabMetrics(
    val xPx: Float,
    val widthPx: Float,
    val heightPx: Float,
)

@Composable
internal fun SegmentedPillTabRow(
    selectedTabIndex: Int,
    tabs: List<AdaptiveTabItem>,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier,
    scrollable: Boolean,
    equalWidth: Boolean,
    trackColor: Color,
    trackBorder: BorderStroke?,
    indicatorColor: Color,
    indicatorBorder: BorderStroke?,
    indicatorShadowElevation: Dp,
    indicatorAmbientColor: Color,
    indicatorSpotColor: Color,
    selectedContentColor: Color,
    unselectedContentColor: Color,
    contentPadding: PaddingValues,
    tabIndication: Indication?,
) {
    if (tabs.isEmpty()) return
    val clampedIndex = selectedTabIndex.coerceIn(0, tabs.lastIndex)
    val density = LocalDensity.current
    val trackShape = RoundedCornerShape(14.dp)
    val pillShape = RoundedCornerShape(10.dp)
    val tabMetrics = remember(tabs.size) { mutableStateMapOf<Int, SegmentedTabMetrics>() }
    val scrollState = rememberScrollState()
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(clampedIndex, tabMetrics[clampedIndex], viewportWidthPx, scrollable) {
        if (!scrollable || viewportWidthPx <= 0) return@LaunchedEffect
        val metrics = tabMetrics[clampedIndex] ?: return@LaunchedEffect
        val tabCenter = metrics.xPx + (metrics.widthPx / 2f)
        val target = (tabCenter - (viewportWidthPx / 2f))
            .roundToInt()
            .coerceIn(0, scrollState.maxValue)
        scrollState.animateScrollTo(target)
    }

    val activeMetrics = tabMetrics[clampedIndex]
    val indicatorOffsetX by animateDpAsState(
        targetValue = with(density) { (activeMetrics?.xPx ?: 0f).toDp() },
        animationSpec = spring(
            dampingRatio = 0.84f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "adaptiveTabIndicatorOffset",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = with(density) { (activeMetrics?.widthPx ?: 0f).toDp() },
        animationSpec = spring(
            dampingRatio = 0.84f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "adaptiveTabIndicatorWidth",
    )
    val indicatorHeight = with(density) { (activeMetrics?.heightPx ?: 0f).toDp() }

    val trackModifier = modifier
        .clip(trackShape)
        .background(trackColor, trackShape)
        .let { base -> if (trackBorder != null) base.border(trackBorder, trackShape) else base }
        .onSizeChanged { viewportWidthPx = it.width }
        .drawWithContent {
            drawContent()
            if (scrollable) {
                val fadeStartPx = 18.dp.toPx()
                val fadeEndPx = 26.dp.toPx()
                if (scrollState.canScrollBackward && size.width > fadeStartPx) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.0f to trackColor,
                            1.0f to Color.Transparent,
                            startX = 0f,
                            endX = fadeStartPx,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(fadeStartPx, size.height),
                    )
                }
                if (scrollState.canScrollForward && size.width > fadeEndPx) {
                    val startX = size.width - fadeEndPx
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            1.0f to trackColor,
                            startX = startX,
                            endX = size.width,
                        ),
                        topLeft = Offset(startX, 0f),
                        size = Size(fadeEndPx, size.height),
                    )
                }
            }
        }
        .let { base -> if (scrollable) base.horizontalScroll(scrollState) else base }
        .padding(contentPadding)

    Box(modifier = trackModifier) {
        if (activeMetrics != null && indicatorWidth > 0.dp && indicatorHeight > 0.dp) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(x = indicatorOffsetX.roundToPx(), y = 0) }
                    .width(indicatorWidth)
                    .height(indicatorHeight)
                    .shadow(
                        elevation = indicatorShadowElevation,
                        shape = pillShape,
                        clip = false,
                        ambientColor = indicatorAmbientColor,
                        spotColor = indicatorSpotColor,
                    )
                    .clip(pillShape)
                    .background(indicatorColor, pillShape)
                    .let { base ->
                        if (indicatorBorder != null) base.border(indicatorBorder, pillShape) else base
                    },
            )
        }

        Row(
            modifier = if (equalWidth && !scrollable) Modifier.fillMaxWidth() else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEachIndexed { index, item ->
                val isSelected = index == clampedIndex
                val contentColor by animateColorAsState(
                    targetValue = when {
                        !item.enabled -> unselectedContentColor.copy(alpha = 0.42f)
                        isSelected -> selectedContentColor
                        else -> unselectedContentColor
                    },
                    animationSpec = tween(durationMillis = 160),
                    label = "adaptiveTabContentColor",
                )
                val interactionSource = remember(index) { MutableInteractionSource() }
                val horizontalPadding = if (item.label != null) 16.dp else 12.dp
                val tabModifier = (if (equalWidth && !scrollable) Modifier.weight(1f) else Modifier)
                    .defaultMinSize(minWidth = 38.dp, minHeight = 36.dp)
                    .onGloballyPositioned { coords ->
                        val next = SegmentedTabMetrics(
                            xPx = coords.positionInParent().x,
                            widthPx = coords.size.width.toFloat(),
                            heightPx = coords.size.height.toFloat(),
                        )
                        val prev = tabMetrics[index]
                        if (prev == null ||
                            kotlin.math.abs(prev.xPx - next.xPx) > 0.5f ||
                            kotlin.math.abs(prev.widthPx - next.widthPx) > 0.5f ||
                            kotlin.math.abs(prev.heightPx - next.heightPx) > 0.5f
                        ) {
                            tabMetrics[index] = next
                        }
                    }
                    .clip(pillShape)
                    .semantics {
                        role = Role.Tab
                        selected = isSelected
                    }
                    .clickable(
                        enabled = item.enabled,
                        interactionSource = interactionSource,
                        indication = tabIndication,
                        onClick = { onTabSelected(index) },
                    )
                    .padding(horizontal = horizontalPadding, vertical = 9.dp)

                Row(
                    modifier = tabModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (item.icon != null) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = if (item.label == null) item.contentDescription else null,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (item.icon != null && item.label != null) {
                        Spacer(modifier = Modifier.width(7.dp))
                    }
                    if (item.label != null) {
                        Text(
                            text = item.label,
                            color = contentColor,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }
        }
    }
}
