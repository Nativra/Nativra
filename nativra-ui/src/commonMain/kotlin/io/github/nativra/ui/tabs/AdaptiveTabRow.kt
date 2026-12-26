package io.github.nativra.ui.tabs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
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
    trackShape: Shape = RoundedCornerShape(14.dp),
    pillShape: Shape = RoundedCornerShape(10.dp),
) {
    if (tabs.isEmpty()) return
    val clampedIndex = selectedTabIndex.coerceIn(0, tabs.lastIndex)
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tabMetrics = remember { mutableStateMapOf<Int, SegmentedTabMetrics>() }
    SideEffect {
        val staleKeys = tabMetrics.keys.filter { it >= tabs.size }
        staleKeys.forEach { tabMetrics.remove(it) }
    }
    val scrollState = rememberScrollState()
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var hasPlacedIndicator by remember { mutableStateOf(false) }

    LaunchedEffect(clampedIndex, tabMetrics[clampedIndex], viewportWidthPx, scrollable, isRtl) {
        if (!scrollable || viewportWidthPx <= 0) return@LaunchedEffect
        val metrics = tabMetrics[clampedIndex] ?: return@LaunchedEffect
        val tabCenter = metrics.xPx + (metrics.widthPx / 2f)
        val rawTarget = tabCenter - (viewportWidthPx / 2f)
        val target = if (isRtl) {
            (scrollState.maxValue - rawTarget).roundToInt().coerceIn(0, scrollState.maxValue)
        } else {
            rawTarget.roundToInt().coerceIn(0, scrollState.maxValue)
        }
        scrollState.animateScrollTo(target)
    }

    val activeMetrics = tabMetrics[clampedIndex]
    val targetOffsetDp = with(density) { (activeMetrics?.xPx ?: 0f).toDp() }
    val targetWidthDp = with(density) { (activeMetrics?.widthPx ?: 0f).toDp() }
    val offsetAnimatable = remember { Animatable(0.dp, Dp.VectorConverter) }
    val widthAnimatable = remember { Animatable(0.dp, Dp.VectorConverter) }
    val indicatorSpec = remember {
        spring<Dp>(
            dampingRatio = 0.84f,
            stiffness = Spring.StiffnessMediumLow,
        )
    }
    // Snap directly on the first measurement so initial composition with selectedTabIndex > 0
    // never flashes or jumps back toward 0.dp before sliding into place.
    LaunchedEffect(activeMetrics, targetOffsetDp, targetWidthDp) {
        if (activeMetrics == null) return@LaunchedEffect
        if (!hasPlacedIndicator) {
            offsetAnimatable.snapTo(targetOffsetDp)
            widthAnimatable.snapTo(targetWidthDp)
            hasPlacedIndicator = true
        } else {
            launch { offsetAnimatable.animateTo(targetOffsetDp, animationSpec = indicatorSpec) }
            launch { widthAnimatable.animateTo(targetWidthDp, animationSpec = indicatorSpec) }
        }
    }
    val indicatorOffsetX = if (hasPlacedIndicator) offsetAnimatable.value else targetOffsetDp
    val indicatorWidth = if (hasPlacedIndicator) widthAnimatable.value else targetWidthDp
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
                val canScrollLeft = if (isRtl) scrollState.canScrollForward else scrollState.canScrollBackward
                val canScrollRight = if (isRtl) scrollState.canScrollBackward else scrollState.canScrollForward
                if (canScrollLeft && size.width > fadeStartPx) {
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
                if (canScrollRight && size.width > fadeEndPx) {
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
                    // positionInParent().x is physical left-to-right; absoluteOffset avoids
                    // double-mirroring the pill indicator in RTL layouts.
                    .absoluteOffset { IntOffset(x = indicatorOffsetX.roundToPx(), y = 0) }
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
            modifier = (if (equalWidth && !scrollable) Modifier.fillMaxWidth() else Modifier)
                .selectableGroup(),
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
                val horizontalPadding = when {
                    item.label == null -> 12.dp
                    equalWidth && !scrollable -> if (item.icon != null) 6.dp else 10.dp
                    scrollable -> 12.dp
                    else -> 14.dp
                }
                val tabModifier = (if (equalWidth && !scrollable) Modifier.weight(1f) else Modifier)
                    .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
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
                    .selectable(
                        selected = isSelected,
                        enabled = item.enabled,
                        role = Role.Tab,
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
                        Spacer(modifier = Modifier.width(if (equalWidth && !scrollable) 5.dp else 7.dp))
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
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
