// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.rememberLiquidGlassEffectsPolicy

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveScaffold(
    modifier: Modifier,
    topBar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    snackbarHost: @Composable () -> Unit,
    floatingActionButton: @Composable () -> Unit,
    floatingActionButtonPosition: FabPosition,
    containerColor: Color,
    contentColor: Color,
    contentWindowInsets: WindowInsets,
    content: @Composable (PaddingValues) -> Unit,
) {
    val existingBackdrop = LocalBackdrop.current
    val policy = rememberLiquidGlassEffectsPolicy()
    val scrollEdgeState = remember { AdaptiveScrollEdgeState() }
    val manageBackdrop = existingBackdrop == null && policy.usesBackdrop

    if (!manageBackdrop) {
        CompositionLocalProvider(
            LocalBackdrop provides existingBackdrop,
            LocalAdaptiveScrollEdgeState provides scrollEdgeState,
        ) {
            // Native bars now participate in this layout. No root overlays, global caches, or
            // second padding channel can outlive a nested/transitioning scaffold.
            Scaffold(
                modifier = modifier.nestedScroll(scrollEdgeState.nestedScrollConnection),
                topBar = topBar,
                bottomBar = bottomBar,
                snackbarHost = snackbarHost,
                floatingActionButton = floatingActionButton,
                floatingActionButtonPosition = floatingActionButtonPosition,
                containerColor = containerColor,
                contentColor = contentColor,
                contentWindowInsets = contentWindowInsets,
                content = content,
            )
        }
        return
    }

    // Two-tier, zero-recursion LayerBackdrop wiring:
    // 1. `surfaceBackdrop` captures a zero-child background sibling drawn behind the Scaffold
    //    so Liquid Glass controls inside `content` refract an attached live layer without ever
    //    recursively sampling their own recording GraphicsLayer.
    // 2. `contentBackdrop` captures the live `content(padding)` subtree (prefilled with the
    //    updated containerColor) and is supplied via LocalBackdrop to Scaffold overlay slots
    //    (`topBar`, `bottomBar`, `snackbarHost`, `floatingActionButton`) so overlay Liquid
    //    Glass controls refract live scrolling body content cleanly.
    val currentContainerColor by rememberUpdatedState(containerColor)
    val surfaceBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop {
        drawRect(currentContainerColor)
        drawContent()
    }

    Box(
        modifier = modifier.nestedScroll(scrollEdgeState.nestedScrollConnection),
        propagateMinConstraints = true,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(containerColor)
                .layerBackdrop(surfaceBackdrop),
        )
        CompositionLocalProvider(
            LocalBackdrop provides contentBackdrop,
            LocalAdaptiveScrollEdgeState provides scrollEdgeState,
        ) {
            Scaffold(
                topBar = topBar,
                bottomBar = bottomBar,
                snackbarHost = snackbarHost,
                floatingActionButton = floatingActionButton,
                floatingActionButtonPosition = floatingActionButtonPosition,
                containerColor = Color.Transparent,
                contentColor = contentColor,
                contentWindowInsets = contentWindowInsets,
            ) { padding ->
                Box(
                    modifier = Modifier.layerBackdrop(contentBackdrop),
                    propagateMinConstraints = true,
                ) {
                    CompositionLocalProvider(LocalBackdrop provides surfaceBackdrop) {
                        content(padding)
                    }
                }
            }
        }
    }
}
