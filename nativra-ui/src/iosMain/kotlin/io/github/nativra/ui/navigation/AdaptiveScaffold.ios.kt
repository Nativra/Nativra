// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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

    // Keep ONE stable Scaffold composition tree across runtime Reduce Transparency toggles so
    // `content`'s remembered state is never discarded when `manageBackdrop` flips.
    // Two-tier, zero-recursion LayerBackdrop wiring when `manageBackdrop` is true:
    // 1. `surfaceBackdrop` captures a zero-child background sibling behind the Scaffold so
    //    Liquid Glass controls inside `content` refract an attached live layer without
    //    recursively sampling their own recording GraphicsLayer.
    // 2. `contentBackdrop` captures `content(padding)` (prefilled with `containerColor`) and
    //    is supplied via LocalBackdrop to Scaffold overlay slots (`topBar`, `bottomBar`,
    //    `snackbarHost`, `floatingActionButton`) so overlay Liquid Glass controls refract live
    //    scrolling body content cleanly.
    val currentContainerColor by rememberUpdatedState(containerColor)
    val surfaceBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop {
        drawRect(currentContainerColor)
        drawContent()
    }
    val overlayBackdrop = if (manageBackdrop) contentBackdrop else existingBackdrop
    val bodyBackdrop = if (manageBackdrop) surfaceBackdrop else existingBackdrop

    Box(
        modifier = modifier.nestedScroll(scrollEdgeState.nestedScrollConnection),
        propagateMinConstraints = true,
    ) {
        if (manageBackdrop) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(containerColor)
                    .layerBackdrop(surfaceBackdrop),
            )
        }
        CompositionLocalProvider(
            LocalBackdrop provides overlayBackdrop,
            LocalAdaptiveScrollEdgeState provides scrollEdgeState,
        ) {
            // Native bars now participate in this layout. No root overlays, global caches, or
            // second padding channel can outlive a nested/transitioning scaffold.
            Scaffold(
                topBar = topBar,
                bottomBar = bottomBar,
                snackbarHost = snackbarHost,
                floatingActionButton = floatingActionButton,
                floatingActionButtonPosition = floatingActionButtonPosition,
                containerColor = if (manageBackdrop) Color.Transparent else containerColor,
                contentColor = contentColor,
                contentWindowInsets = contentWindowInsets,
            ) { padding ->
                Box(
                    modifier = if (manageBackdrop) Modifier.fillMaxSize().layerBackdrop(contentBackdrop) else Modifier,
                ) {
                    CompositionLocalProvider(LocalBackdrop provides bodyBackdrop) {
                        content(padding)
                    }
                }
            }
        }
    }
}
