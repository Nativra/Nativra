// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.utils.LocalBackdrop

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
    val backdrop = LocalBackdrop.current ?: rememberLayerBackdrop()
    val scrollEdgeState = remember { AdaptiveScrollEdgeState() }
    CompositionLocalProvider(
        LocalBackdrop provides backdrop,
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
}
