// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.navigation

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.utils.isIOS26OrAbove
import io.github.nativra.ui.utils.toUIColor
import io.github.nativra.ui.utils.toUIImage
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import platform.UIKit.UIColor
import platform.UIKit.UITabBar
import platform.UIKit.UITabBarAppearance
import platform.UIKit.UITabBarDelegateProtocol
import platform.UIKit.UITabBarItem
import platform.UIKit.setAccessibilityLabel
import platform.darwin.NSObject

/**
 * A helper class that manages a native iOS UITabBar, handling item setup and selection.
 *
 * @param tabBar The native UITabBar instance to manage.
 * @param onItemSelected Callback invoked when a tab bar item is selected, with the item index.
 */
@OptIn(ExperimentalForeignApi::class)
internal class TabBarManager(
    private val tabBar: UITabBar,
    onItemSelected: (Int) -> Unit,
) {
    private val uiTabBarDelegate = UITabBarDelegate(
        onItemSelected = onItemSelected,
    )

    // Capture the original tint colors so we can restore iOS defaults when the user
    // switches back to Color.Unspecified.
    private val defaultTintColor: UIColor = tabBar.tintColor
    private val defaultUnselectedItemTintColor: UIColor? = tabBar.unselectedItemTintColor

    private val defaultStandardAppearance: UITabBarAppearance =
        if (isIOS26OrAbove()) {
            UITabBarAppearance().apply { configureWithTransparentBackground() }
        } else {
            tabBar.standardAppearance.copy()
        }
    private val defaultScrollEdgeAppearance: UITabBarAppearance? =
        if (isIOS26OrAbove()) {
            defaultStandardAppearance.copy()
        } else {
            tabBar.scrollEdgeAppearance?.copy()
        }

    private var currentItems = emptyList<UIKitUITabBarItem>()
    private var currentConfiguration: UIKitTabBarConfiguration? = null
    private var currentDensity = Float.NaN
    private var currentLayoutDirection = LayoutDirection.Ltr

    init {
        tabBar.opaque = false
        tabBar.backgroundColor = UIColor.clearColor
        if (isIOS26OrAbove()) {
            tabBar.standardAppearance = defaultStandardAppearance
            tabBar.scrollEdgeAppearance = defaultScrollEdgeAppearance
        }
        tabBar.delegate = uiTabBarDelegate
    }

    fun release() {
        tabBar.delegate = null
        tabBar.selectedItem = null
        tabBar.setItems(emptyList<UITabBarItem>())
        uiTabBarDelegate.release()
        currentItems = emptyList()
        currentConfiguration = null
    }

    fun setItems(
        items: List<UIKitUITabBarItem>,
        selectedIndex: Int,
        density: Float,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        if (items.isEmpty()) {
            tabBar.selectedItem = null
            tabBar.setItems(emptyList<UITabBarItem>())
            currentItems = emptyList()
            return
        }

        if (items != currentItems || density != currentDensity || layoutDirection != currentLayoutDirection) {
            val uiKitItems = items.mapIndexed { index, item ->
                item.toUITabBarItem(index.toLong(), density, layoutDirection)
            }
            tabBar.setItems(uiKitItems)
            currentItems = items
            currentDensity = density
            currentLayoutDirection = layoutDirection
            tabBar.selectedItem = uiKitItems.getOrNull(selectedIndex)
        } else {
            val uiKitItems = tabBar.items?.filterIsInstance<UITabBarItem>() ?: return
            tabBar.selectedItem = uiKitItems.getOrNull(selectedIndex)
        }
    }

    fun updateConfiguration(
        configuration: UIKitTabBarConfiguration,
    ) {
        if (configuration == currentConfiguration) return

        tabBar.translucent = configuration.isTranslucent

        val selectedColor = configuration.selectedItemColor.takeIf { it.isSpecified }?.toUIColor()
        val unselectedColor = configuration.unselectedItemColor.takeIf { it.isSpecified }?.toUIColor()
        tabBar.tintColor = selectedColor ?: defaultTintColor
        tabBar.unselectedItemTintColor = unselectedColor ?: defaultUnselectedItemTintColor

        val font = configuration.titleTypography?.toUIFont()
        // Supply both public appearance channels on every supported OS. iOS 26
        // glass may ignore normal-state tint when rendering, but that is not a
        // reason to discard the caller's requested item appearance in advance.
        val hasOverrides = font != null || selectedColor != null || unselectedColor != null
        fun style(appearance: UITabBarAppearance) = appearance.copy().apply {
            for (layout in listOf(stackedLayoutAppearance, inlineLayoutAppearance, compactInlineLayoutAppearance)) {
                val normalColor = unselectedColor
                val activeColor = selectedColor
                layout.normal.titleTextAttributes = layout.normal.titleTextAttributes.withOverrides(normalColor, font)
                layout.selected.titleTextAttributes = layout.selected.titleTextAttributes.withOverrides(activeColor, font)
                if (normalColor != null) layout.normal.iconColor = normalColor
                if (activeColor != null) layout.selected.iconColor = activeColor
            }
        }

        tabBar.standardAppearance = if (hasOverrides) style(defaultStandardAppearance) else defaultStandardAppearance
        // A nil scroll edge derives its item style from the standard appearance.
        tabBar.scrollEdgeAppearance = defaultScrollEdgeAppearance?.let { if (hasOverrides) style(it) else it }

        currentConfiguration = configuration
    }
}

private fun UIKitUITabBarItem.toUITabBarItem(tag: Long, density: Float, layoutDirection: LayoutDirection): UITabBarItem {
    val item = UITabBarItem(
        title = title,
        image = image?.toUIImage(density, layoutDirection),
        tag = tag,
    )
    title.takeIf { it.isNotBlank() }?.let { item.setAccessibilityLabel(it) }
    selectedImage?.toUIImage(density, layoutDirection)?.let { item.selectedImage = it }
    return item
}

@OptIn(ExperimentalForeignApi::class)
internal class UITabBarDelegate(
    private var onItemSelected: ((Int) -> Unit)?,
) : NSObject(), UITabBarDelegateProtocol {
    fun release() {
        onItemSelected = null
    }

    override fun tabBar(tabBar: UITabBar, didSelectItem: UITabBarItem) {
        // UIKit callbacks may arrive after a caller cleared/reordered the items
        // or replaced the manager. A tag is mutable metadata, not ownership or
        // a safe current index. Compare the real native identities, not Kotlin
        // wrapper identity, and never resurrect a detached/foreign selection.
        if (tabBar.delegate?.objcPtr() != objcPtr()) return
        val index = tabBar.items.orEmpty().indexOfFirst { item ->
            item is UITabBarItem && item.objcPtr() == didSelectItem.objcPtr()
        }
        if (index < 0) return
        tabBar.selectedItem = didSelectItem
        onItemSelected?.invoke(index)
    }
}
