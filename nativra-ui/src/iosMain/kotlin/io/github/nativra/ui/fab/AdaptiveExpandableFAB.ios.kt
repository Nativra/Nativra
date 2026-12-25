// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.fab

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.isIOS26OrAbove
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * iOS implementation of [AdaptiveExpandableFAB].
 *
 * On iOS 26+, uses native UIButton instances with Liquid Glass effects inside a container view.
 * On older iOS versions, falls back to Material-style Compose implementation.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalForeignApi::class)
@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveExpandableFAB(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    mainIcon: ImageVector,
    modifier: Modifier,
    containerColor: Color,
    contentColor: Color,
    iosMainImage: UIKitExpandableFABItem,
    iosItems: List<UIKitExpandableFABItem>,
    iosOnItemSelected: (Int) -> Unit,
    items: @Composable () -> Unit,
) {
    val isLiquidGlassAvailable = remember { isIOS26OrAbove() }

    if (isLiquidGlassAvailable && iosItems.isNotEmpty()) {
        LiquidGlassExpandableFAB(
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            mainImage = iosMainImage,
            iosItems = iosItems,
            iosOnItemSelected = iosOnItemSelected,
            modifier = modifier,
        )
    } else {
        // Fallback to Material-style implementation for older iOS versions
        MaterialStyleExpandableFAB(
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            mainIcon = mainIcon,
            modifier = modifier,
            containerColor = containerColor,
            contentColor = contentColor,
            items = items,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalForeignApi::class)
@Composable
internal fun LiquidGlassExpandableFAB(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    mainImage: UIKitExpandableFABItem,
    iosItems: List<UIKitExpandableFABItem>,
    iosOnItemSelected: (Int) -> Unit,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)
    val onExpandedChangeState by rememberUpdatedState(onExpandedChange)
    val onItemSelectedState by rememberUpdatedState(iosOnItemSelected)

    val fabManager = remember {
        ExpandableFABManager(
            onExpandedChange = { onExpandedChangeState(it) },
            onItemSelected = { onItemSelectedState(it) },
        )
    }

    DisposableEffect(fabManager) {
        onDispose { fabManager.detach() }
    }

    val preferredHeight = (EXPANDABLE_FAB_SIZE +
        if (expanded) iosItems.size * EXPANDABLE_FAB_ITEM_STRIDE else 0.0).toFloat().dp
    var anchorBottom by remember { mutableFloatStateOf(Float.NaN) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val topInset = WindowInsets.safeDrawing.getTop(density)
    // A scaffold places the FAB above its bottom bar. Size upwards from the actual
    // anchor so the native scroll viewport also fits when the scaffold offsets it.
    val viewportHeight = if (windowHeight > 0) {
        val bottom = if (anchorBottom.isFinite()) minOf(anchorBottom, windowHeight.toFloat()) else windowHeight.toFloat()
        val available = with(density) { (bottom - topInset).toDp() }
        minOf(preferredHeight, available.coerceAtLeast(EXPANDABLE_FAB_SIZE.toFloat().dp))
    } else {
        preferredHeight
    }
    UIKitView(
        factory = fabManager::createView,
        modifier = modifier.width(EXPANDABLE_FAB_SIZE.toFloat().dp).height(viewportHeight)
            .onGloballyPositioned { coordinates ->
                val bottom = coordinates.localToWindow(Offset(0f, coordinates.size.height.toFloat())).y
                if (bottom.isFinite()) anchorBottom = bottom
            },
        update = { view ->
            view.applyTheme(darkTheme)
            fabManager.applyLayoutDirection(layoutDirection)
            fabManager.updateItems(mainImage, iosItems, density.density)
            fabManager.setExpanded(expanded)
        },
        onRelease = { fabManager.detach(it) },
        onReset = null,
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
            placedAsOverlay = true,
        ),
    )
}

@Composable
private fun MaterialStyleExpandableFAB(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    mainIcon: ImageVector,
    modifier: Modifier,
    containerColor: Color,
    contentColor: Color,
    items: @Composable () -> Unit,
) {
    val resolvedContainerColor =
        if (containerColor == Color.Unspecified) FloatingActionButtonDefaults.containerColor
        else containerColor
    val resolvedContentColor =
        if (contentColor == Color.Unspecified)
            MaterialTheme.colorScheme.contentColorFor(resolvedContainerColor)
        else contentColor

    val rotation by animateFloatAsState(
        targetValue = if (expanded) 45f else 0f,
        label = "fab_rotation",
    )

    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(bottom = 4.dp),
            ) {
                items()
            }
        }

        FloatingActionButton(
            onClick = { onExpandedChange(!expanded) },
            containerColor = resolvedContainerColor,
            contentColor = resolvedContentColor,
        ) {
            Icon(
                imageVector = mainIcon,
                contentDescription = if (expanded) "Collapse" else "Expand",
                modifier = Modifier.rotate(rotation),
            )
        }
    }
}
