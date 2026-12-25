// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.toolbar

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.navigation.NativeBar
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.isIOS26OrAbove

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveToolbar(
    expanded: Boolean,
    modifier: Modifier,
    leadingContent: @Composable (RowScope.() -> Unit)?,
    trailingContent: @Composable (RowScope.() -> Unit)?,
    content: @Composable RowScope.() -> Unit,
    iosItems: List<UIKitUIBarButtonItem>,
) {
    AdaptiveToolbarContent(
        isIOS26OrAbove = isIOS26OrAbove(),
        expanded = expanded,
        modifier = modifier,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        content = content,
        iosItems = iosItems,
        nativeToolbar = { nativeModifier, items -> NativeToolbar(nativeModifier, items) },
    )
}

@Composable
private fun NativeToolbar(modifier: Modifier, items: List<UIKitUIBarButtonItem>) {
    val density = LocalDensity.current.density
    val direction = LocalLayoutDirection.current
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)
    val manager = remember { ToolbarManager() }
    DisposableEffect(manager) { onDispose { manager.release() } }
    SideEffect {
        manager.applyLayoutDirection(direction)
        manager.toolbar.applyTheme(darkTheme)
        manager.update(items, density, direction)
    }
    NativeBar(manager.toolbar, 44.dp, modifier, onRelease = { manager.release() })
}
