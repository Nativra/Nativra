// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import platform.UIKit.UITabBar

@ExperimentalNativraUiApi
@Composable
actual fun AdaptiveNavigationBar(
    modifier: Modifier,
    containerColor: Color,
    contentColor: Color,
    tonalElevation: Dp,
    windowInsets: WindowInsets,
    iosItems: List<UIKitUITabBarItem>,
    iosSelectedIndex: Int,
    iosOnItemSelected: (Int) -> Unit,
    iosConfiguration: UIKitTabBarConfiguration,
    content: @Composable RowScope.() -> Unit,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val backgroundColor = MaterialTheme.colorScheme.background
    val darkTheme = isDark(MaterialTheme.colorScheme.surface)
    val liquidGlass = isIOS26OrAbove()
    val onSelected by rememberUpdatedState(iosOnItemSelected)
    val bar = remember { UITabBar() }
    val manager = remember(bar) { TabBarManager(bar) { onSelected(it) } }
    DisposableEffect(manager) { onDispose { manager.release() } }
    SideEffect {
        bar.applyLayoutDirection(direction)
        bar.applyTheme(darkTheme)
        manager.setItems(iosItems, iosSelectedIndex, density.density, direction)
        manager.updateConfiguration(iosConfiguration)
    }
    // On iOS 26+, UITabBar is a floating Liquid Glass capsule that already accounts for
    // bottom safe-area clearance inside its frame. Applying Compose's bottom windowInsets
    // on top of it pushes the floating pill ~59pt into mid-air instead of Apple's ~21pt float.
    val effectiveInsets = if (liquidGlass) {
        windowInsets.only(WindowInsetsSides.Horizontal)
    } else {
        windowInsets
    }
    val bottomScrim = if (liquidGlass) {
        NativeBarScrimSpec(
            color = backgroundColor,
            alpha = 0.92f,
            isTopBar = false,
            extraOutsetDp = 0.dp,
            featherDp = 18.dp,
        )
    } else {
        null
    }
    NativeBar(
        bar = bar,
        initialHeight = 49.dp,
        modifier = modifier.windowInsetsPadding(effectiveInsets),
        scrim = bottomScrim,
        onRelease = { manager.release() },
    )
}
