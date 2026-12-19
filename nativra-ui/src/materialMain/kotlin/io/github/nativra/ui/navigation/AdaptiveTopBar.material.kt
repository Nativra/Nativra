package io.github.nativra.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.ExperimentalNativraUiApi

/**
 * Material3 implementation of [AdaptiveTopBar] using Material3 TopAppBar.
 *
 * Automatically reflects scrolled depth/tint when content inside [AdaptiveScaffold] scrolls
 * underneath, even if the caller did not manually wire a [TopAppBarScrollBehavior].
 *
 * The `ios*` parameters are ignored on Material platforms.
 */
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
    val scaffoldScrollEdge = LocalAdaptiveScrollEdgeState.current
    val isScrolled by remember(scrollBehavior, scaffoldScrollEdge) {
        derivedStateOf {
            val offset = scrollBehavior?.state?.contentOffset
                ?: scaffoldScrollEdge?.contentOffset
                ?: 0f
            offset < -2f
        }
    }
    val shadowAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "materialTopBarScrollShadow",
    )
    val effectiveColors = if (scrollBehavior != null) {
        colors
    } else {
        val animatedContainer by animateColorAsState(
            targetValue = if (isScrolled) colors.scrolledContainerColor else colors.containerColor,
            animationSpec = tween(durationMillis = 200),
            label = "materialTopBarContainerColor",
        )
        TopAppBarDefaults.topAppBarColors(
            containerColor = animatedContainer,
            scrolledContainerColor = colors.scrolledContainerColor,
            navigationIconContentColor = colors.navigationIconContentColor,
            titleContentColor = colors.titleContentColor,
            actionIconContentColor = colors.actionIconContentColor,
        )
    }

    Box(
        modifier = modifier.drawBehind {
            if (shadowAlpha > 0.005f && size.height > 0f) {
                val shadowHeight = 10.dp.toPx()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.12f * shadowAlpha),
                        1.0f to Color.Transparent,
                        startY = size.height,
                        endY = size.height + shadowHeight,
                    ),
                    topLeft = Offset(0f, size.height),
                    size = Size(size.width, shadowHeight),
                )
            }
        },
    ) {
        TopAppBar(
            title = title,
            navigationIcon = navigationIcon,
            actions = actions,
            expandedHeight = expandedHeight,
            windowInsets = windowInsets,
            colors = effectiveColors,
            scrollBehavior = scrollBehavior,
        )
    }
}
