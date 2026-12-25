// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.isIOS26OrAbove
import platform.UIKit.UINavigationBar

/** Native content uses ios* arguments, but ownership, modifiers and insets belong to Compose. */
@OptIn(ExperimentalMaterial3Api::class)
@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveTopBar(
    modifier: Modifier,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    expandedHeight: Dp,
    windowInsets: WindowInsets,
    colors: TopAppBarColors,
    scrollBehavior: TopAppBarScrollBehavior?,
    iosTitle: String,
    iosLeadingItems: List<UIKitUIBarButtonItem>,
    iosTrailingItems: List<UIKitUIBarButtonItem>,
    iosConfiguration: UIKitNavigationBarConfiguration,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bar = remember { UINavigationBar() }
    val manager = remember(bar) { TopBarManager(bar) }
    val liquidGlass = isIOS26OrAbove()
    val legacyScrollBehavior = scrollBehavior.takeUnless { liquidGlass }
    val atScrollEdge by remember(legacyScrollBehavior) {
        derivedStateOf {
            legacyScrollBehavior?.state?.let { state ->
                state.contentOffset >= 0f && state.heightOffset >= 0f && state.overlappedFraction == 0f
            }
        }
    }
    val scaffoldScrollEdge = LocalAdaptiveScrollEdgeState.current
    val isScrolledUnderTopBar by remember(scrollBehavior, scaffoldScrollEdge) {
        derivedStateOf {
            val offset = scrollBehavior?.state?.contentOffset
                ?: scaffoldScrollEdge?.contentOffset
                ?: 0f
            offset < -2f
        }
    }
    val scrollShadowAlpha by animateFloatAsState(
        targetValue = if (liquidGlass && isScrolledUnderTopBar) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "iosTopBarScrollEdgeShadow",
    )
    val surfaceColor = MaterialTheme.colorScheme.background
    val isDark = isDark(surfaceColor)

    DisposableEffect(manager) { onDispose { manager.release() } }

    SideEffect {
        bar.applyLayoutDirection(direction)
        bar.applyTheme(isDark)
        manager.update(iosTitle, iosLeadingItems, iosTrailingItems, iosConfiguration,
            liquidGlass, density.density, direction, atScrollEdge)
    }

    Box(
        modifier = modifier.drawBehind {
            if (scrollShadowAlpha > 0.005f && size.height > 0f) {
                val featherPx = 22.dp.toPx()
                val totalHeight = size.height + featherPx
                if (isDark) {
                    val shadowTint = Color(0xFF0A0A0E)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to shadowTint.copy(alpha = 0.86f * scrollShadowAlpha),
                            0.58f to shadowTint.copy(alpha = 0.64f * scrollShadowAlpha),
                            0.82f to shadowTint.copy(alpha = 0.26f * scrollShadowAlpha),
                            1.0f to Color.Transparent,
                            startY = 0f,
                            endY = totalHeight,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(size.width, totalHeight),
                    )
                } else {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to surfaceColor.copy(alpha = 0.94f * scrollShadowAlpha),
                            0.62f to surfaceColor.copy(alpha = 0.82f * scrollShadowAlpha),
                            0.84f to surfaceColor.copy(alpha = 0.36f * scrollShadowAlpha),
                            1.0f to Color.Transparent,
                            startY = 0f,
                            endY = totalHeight,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(size.width, totalHeight),
                    )
                    val dropStart = (size.height - 6.dp.toPx()).coerceAtLeast(0f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.09f * scrollShadowAlpha),
                            1.0f to Color.Transparent,
                            startY = dropStart,
                            endY = totalHeight,
                        ),
                        topLeft = Offset(0f, dropStart),
                        size = Size(size.width, totalHeight - dropStart),
                    )
                }
            }
        },
    ) {
        NativeBar(
            bar = bar,
            initialHeight = if (iosConfiguration.prefersLargeTitles) 96.dp else 44.dp,
            modifier = Modifier.windowInsetsPadding(windowInsets),
            onRelease = { manager.release() },
        )
    }
}
