// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(BetaInteropApi::class)

package io.github.nativra.ui.navigation

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.dropdown.AdaptiveDropDownItem
import io.github.nativra.ui.dropdown.AdaptiveDropDownSection
import io.github.nativra.ui.utils.toUIColor
import io.github.nativra.ui.utils.toUIImage
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.UIAction
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIBarButtonItemStyle
import platform.UIKit.UIBarButtonSystemItem
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontWeightBlack
import platform.UIKit.UIFontWeightBold
import platform.UIKit.UIFontWeightHeavy
import platform.UIKit.UIFontWeightLight
import platform.UIKit.UIFontWeightMedium
import platform.UIKit.UIFontWeightRegular
import platform.UIKit.UIFontWeightSemibold
import platform.UIKit.UIFontWeightThin
import platform.UIKit.UIFontWeightUltraLight
import platform.UIKit.UIMenu
import platform.UIKit.UIMenuElement
import platform.UIKit.UIMenuElementAttributesDestructive
import platform.UIKit.UIMenuElementAttributesDisabled
import platform.UIKit.UIMenuOptionsDisplayInline
import platform.UIKit.UINavigationBar
import platform.UIKit.UINavigationBarAppearance
import platform.UIKit.UINavigationBarDelegateProtocol
import platform.UIKit.UINavigationItem
import platform.UIKit.UIBarPositionTop
import platform.UIKit.UIBarPositioningProtocol
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.setAccessibilityLabel
import platform.darwin.NSObject
import platform.objc.sel_registerName

/**
 * A helper class that manages a native iOS UINavigationBar, handling item setup and actions.
 *
 * @param navBar The native UINavigationBar instance to manage.
 */
@OptIn(ExperimentalForeignApi::class)
internal class TopBarManager(
    private val navBar: UINavigationBar,
) {
    private val delegate = NavigationBarDelegate()
    private val defaultTintColor = navBar.tintColor
    private val defaultStandardTitles = NavigationBarTitleAttributes(navBar.standardAppearance)
    private val defaultScrollEdgeTitles = navBar.scrollEdgeAppearance?.let(::NavigationBarTitleAttributes)
    private val defaultCompactTitles = navBar.compactAppearance?.let(::NavigationBarTitleAttributes)

    private var currentTitle: String? = null
    private var currentLeadingItems: List<UIKitUIBarButtonItem> = emptyList()
    private var currentTrailingItems: List<UIKitUIBarButtonItem> = emptyList()
    private var currentConfiguration: UIKitNavigationBarConfiguration? = null
    private var currentLiquidGlassEnabled: Boolean? = null
    private var standardAppearance: UINavigationBarAppearance? = null
    private var managedScrollEdgeAppearance: UINavigationBarAppearance? = null
    private var scrollEdgeAppearance: UINavigationBarAppearance? = null
    private var currentAtScrollEdge: Boolean? = null
    private var currentDensity = Float.NaN
    private var currentLayoutDirection = LayoutDirection.Ltr

    // Hold strong references to action handlers to prevent GC
    private var leadingActionHandlers: List<BarButtonActionHandler> = emptyList()
    private var trailingActionHandlers: List<BarButtonActionHandler> = emptyList()

    init {
        navBar.opaque = false
        navBar.backgroundColor = UIColor.clearColor
        // Standalone UINavigationBar defaults to 8pt horizontal layoutMargins,
        // which shifts Large Titles too close to the screen edge. Align to Apple's
        // standard 16pt horizontal margin.
        navBar.layoutMargins = UIEdgeInsetsMake(0.0, 16.0, 0.0, 16.0)
        navBar.delegate = delegate
    }

    fun release() {
        navBar.delegate = null
        navBar.setItems(emptyList<UINavigationItem>(), animated = false)
        leadingActionHandlers = emptyList()
        trailingActionHandlers = emptyList()
        currentLeadingItems = emptyList()
        currentTrailingItems = emptyList()
        currentTitle = null
        currentConfiguration = null
    }

    fun update(
        title: String,
        leadingItems: List<UIKitUIBarButtonItem>,
        trailingItems: List<UIKitUIBarButtonItem>,
        configuration: UIKitNavigationBarConfiguration,
        isLiquidGlassEnabled: Boolean,
        density: Float,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        atScrollEdge: Boolean? = null,
    ) {
        val needsItemUpdate = title != currentTitle ||
            leadingItems != currentLeadingItems ||
            trailingItems != currentTrailingItems || density != currentDensity || layoutDirection != currentLayoutDirection

        if (needsItemUpdate) {
            val navItem = UINavigationItem(title = title)

            // Create leading (left) bar button items (onClick is ignored when a menu is present)
            leadingActionHandlers = leadingItems.map { item ->
                BarButtonActionHandler(if (item.hasMenu) ({}) else item.onClick)
            }
            navItem.leftBarButtonItems = leadingItems.mapIndexed { index, item ->
                item.toUIBarButtonItem(leadingActionHandlers[index], density, layoutDirection)
            }

            // Create trailing (right) bar button items (onClick is ignored when a menu is present)
            trailingActionHandlers = trailingItems.map { item ->
                BarButtonActionHandler(if (item.hasMenu) ({}) else item.onClick)
            }
            navItem.rightBarButtonItems = trailingItems.mapIndexed { index, item ->
                item.toUIBarButtonItem(trailingActionHandlers[index], density, layoutDirection)
            }

            navBar.setItems(listOf(navItem), animated = false)

            currentTitle = title
            currentLeadingItems = leadingItems
            currentTrailingItems = trailingItems
            currentDensity = density
            currentLayoutDirection = layoutDirection
        }

        val needsAppearanceUpdate =
            configuration != currentConfiguration || isLiquidGlassEnabled != currentLiquidGlassEnabled
        if (needsAppearanceUpdate) {
            navBar.prefersLargeTitles = configuration.prefersLargeTitles
            navBar.translucent = configuration.isTranslucent
            if (configuration.tintColor.isSpecified) {
                navBar.tintColor = configuration.tintColor.toUIColor()
            } else if (currentConfiguration?.tintColor?.isSpecified == true) {
                navBar.tintColor = defaultTintColor
            }

            val titleColor = configuration.titleColor.takeIf { it.isSpecified }?.toUIColor()
            val titleFont = configuration.titleTypography?.toUIFont()
            val largeTitleFont = configuration.largeTitleTypography?.toUIFont()
            fun appearance(defaults: NavigationBarTitleAttributes, transparentEdge: Boolean = false) =
                UINavigationBarAppearance().apply {
                    if (transparentEdge || isLiquidGlassEnabled) configureWithTransparentBackground()
                    else configureWithDefaultBackground()
                    titleTextAttributes = defaults.regular.withOverrides(titleColor, titleFont)
                    largeTitleTextAttributes = defaults.large.withOverrides(titleColor, largeTitleFont)
                }

            val standard = appearance(defaultStandardTitles)
            standardAppearance = standard
            scrollEdgeAppearance = defaultScrollEdgeTitles?.let { appearance(it) } ?: standard
            managedScrollEdgeAppearance = if (isLiquidGlassEnabled) scrollEdgeAppearance
                else appearance(defaultScrollEdgeTitles ?: defaultStandardTitles, transparentEdge = true)
            navBar.compactAppearance = defaultCompactTitles?.let { appearance(it) } ?: standard

            currentConfiguration = configuration
            currentLiquidGlassEnabled = isLiquidGlassEnabled
        }

        if (needsAppearanceUpdate || atScrollEdge != currentAtScrollEdge) {
            val standard = checkNotNull(standardAppearance)
            val scrollEdge = checkNotNull(if (atScrollEdge == true) managedScrollEdgeAppearance else scrollEdgeAppearance)
            // A standalone bar cannot infer the edge of a Compose scroll container.
            navBar.standardAppearance = if (atScrollEdge == true) scrollEdge else standard
            navBar.scrollEdgeAppearance = if (atScrollEdge == false) standard else scrollEdge
            currentAtScrollEdge = atScrollEdge
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private class NavigationBarTitleAttributes(appearance: UINavigationBarAppearance) {
    val regular: Map<Any?, *> = appearance.titleTextAttributes.toMap()
    val large: Map<Any?, *> = appearance.largeTitleTextAttributes.toMap()
}

internal fun Map<Any?, *>.withOverrides(color: UIColor?, font: UIFont?): Map<Any?, *> {
    if (color == null && font == null) return this
    return toMutableMap<Any?, Any?>().apply {
        if (color != null) put(NSForegroundColorAttributeName, color)
        if (font != null) put(NSFontAttributeName, font)
    }
}

internal fun UIKitNavigationBarTitleTypography.toUIFont(): UIFont {
    fontName?.takeUnless { it.isBlank() }?.let { name ->
        UIFont.fontWithName(name, fontSizePoints)?.let { return it }
    }
    val nativeWeight = when (fontWeight.weight) {
        in 1..149 -> UIFontWeightUltraLight
        in 150..249 -> UIFontWeightThin
        in 250..349 -> UIFontWeightLight
        in 350..449 -> UIFontWeightRegular
        in 450..549 -> UIFontWeightMedium
        in 550..649 -> UIFontWeightSemibold
        in 650..749 -> UIFontWeightBold
        in 750..849 -> UIFontWeightHeavy
        else -> UIFontWeightBlack
    }
    return UIFont.systemFontOfSize(fontSizePoints, weight = nativeWeight)
}

/**
 * Action handler for UIBarButtonItem that invokes a callback when the item is clicked.
 */
@OptIn(ExperimentalForeignApi::class)
internal class BarButtonActionHandler(
    private val onClick: () -> Unit,
) : NSObject() {
    @Suppress("unused")
    @ObjCAction
    fun handleAction() {
        onClick()
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun UIKitUIBarButtonItem.toUIBarButtonItem(
    actionHandler: BarButtonActionHandler,
    density: Float,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
): UIBarButtonItem = createUIBarButtonItem(actionHandler, density, layoutDirection).also { item ->
    (accessibilityLabel ?: title)?.takeIf { it.isNotEmpty() }?.let { item.setAccessibilityLabel(it) }
}

@OptIn(ExperimentalForeignApi::class)
private fun UIKitUIBarButtonItem.createUIBarButtonItem(
    actionHandler: BarButtonActionHandler,
    density: Float,
    layoutDirection: LayoutDirection,
): UIBarButtonItem {
    val selector = sel_registerName("handleAction")

    // Handle spacing items — no target/action needed
    if (systemItem == UIKitUIBarButtonSystemItem.FlexibleSpace) {
        return UIBarButtonItem(
            barButtonSystemItem = UIBarButtonSystemItem.UIBarButtonSystemItemFlexibleSpace,
            target = null,
            action = null,
        )
    }
    if (systemItem == UIKitUIBarButtonSystemItem.FixedSpace) {
        return UIBarButtonItem(
            barButtonSystemItem = UIBarButtonSystemItem.UIBarButtonSystemItemFixedSpace,
            target = null,
            action = null,
        ).also {
            it.width = width ?: 16.0
        }
    }

    // When a menu is provided, ignore onClick — the menu handles interaction
    val target = if (hasMenu) null else actionHandler
    val action = if (hasMenu) null else selector

    // If systemItem is specified, use system item constructor
    if (systemItem != null) {
        return UIBarButtonItem(
            barButtonSystemItem = systemItem.toUIBarButtonSystemItem(),
            target = target,
            action = action,
        ).also {
            it.enabled = enabled
            it.selected = selected
            if (hasMenu) it.menu = buildUIMenu(menuItems, menuSections, density, layoutDirection)
        }
    }

    // If image is specified, use image constructor
    val uiImage = image?.toUIImage(density, layoutDirection)
    if (uiImage != null) {
        return UIBarButtonItem(
            image = uiImage,
            style = UIBarButtonItemStyle.UIBarButtonItemStylePlain,
            target = target,
            action = action,
        ).also {
            it.enabled = enabled
            it.selected = selected
            if (hasMenu) it.menu = buildUIMenu(menuItems, menuSections, density, layoutDirection)
        }
    }

    // Otherwise, use title constructor
    return UIBarButtonItem(
        title = title ?: "",
        style = UIBarButtonItemStyle.UIBarButtonItemStylePlain,
        target = target,
        action = action,
    ).also {
        it.enabled = enabled
        it.selected = selected
        if (hasMenu) it.menu = buildUIMenu(menuItems, menuSections, density, layoutDirection)
    }
}

private fun buildUIMenu(
    items: List<AdaptiveDropDownItem>,
    sections: List<AdaptiveDropDownSection>,
    density: Float,
    layoutDirection: LayoutDirection,
): UIMenu {
    val allActions: List<UIMenuElement> = items.map { it.toUIAction(density, layoutDirection) }
    val sectionMenus: List<UIMenuElement> = sections.map { section ->
        UIMenu.menuWithTitle(
            title = section.title,
            image = null,
            identifier = null,
            options = UIMenuOptionsDisplayInline,
            children = section.items.map { it.toUIAction(density, layoutDirection) },
        )
    }
    return UIMenu.menuWithTitle(
        title = "",
        children = allActions + sectionMenus,
    )
}

private fun AdaptiveDropDownItem.toUIAction(density: Float, layoutDirection: LayoutDirection): UIAction {
    val image = iosIcon?.toUIImage(density, layoutDirection)
    val action = UIAction.actionWithTitle(
        title = title,
        image = image,
        identifier = null,
    ) { _ ->
        onClick()
    }
    var attributes: ULong = 0u
    if (isDestructive) attributes = attributes or UIMenuElementAttributesDestructive
    if (isDisabled) attributes = attributes or UIMenuElementAttributesDisabled
    action.attributes = attributes
    return action
}

internal fun UIKitUIBarButtonSystemItem.toUIBarButtonSystemItem(): UIBarButtonSystemItem =
    when (this) {
        UIKitUIBarButtonSystemItem.Done -> UIBarButtonSystemItem.UIBarButtonSystemItemDone
        UIKitUIBarButtonSystemItem.Cancel -> UIBarButtonSystemItem.UIBarButtonSystemItemCancel
        UIKitUIBarButtonSystemItem.Edit -> UIBarButtonSystemItem.UIBarButtonSystemItemEdit
        UIKitUIBarButtonSystemItem.Save -> UIBarButtonSystemItem.UIBarButtonSystemItemSave
        UIKitUIBarButtonSystemItem.Add -> UIBarButtonSystemItem.UIBarButtonSystemItemAdd
        UIKitUIBarButtonSystemItem.Compose -> UIBarButtonSystemItem.UIBarButtonSystemItemCompose
        UIKitUIBarButtonSystemItem.Reply -> UIBarButtonSystemItem.UIBarButtonSystemItemReply
        UIKitUIBarButtonSystemItem.Action -> UIBarButtonSystemItem.UIBarButtonSystemItemAction
        UIKitUIBarButtonSystemItem.Organize -> UIBarButtonSystemItem.UIBarButtonSystemItemOrganize
        UIKitUIBarButtonSystemItem.Trash -> UIBarButtonSystemItem.UIBarButtonSystemItemTrash
        UIKitUIBarButtonSystemItem.Search -> UIBarButtonSystemItem.UIBarButtonSystemItemSearch
        UIKitUIBarButtonSystemItem.Close -> UIBarButtonSystemItem.UIBarButtonSystemItemClose
        UIKitUIBarButtonSystemItem.FlexibleSpace -> UIBarButtonSystemItem.UIBarButtonSystemItemFlexibleSpace
        UIKitUIBarButtonSystemItem.FixedSpace -> UIBarButtonSystemItem.UIBarButtonSystemItemFixedSpace
    }

/**
 * Delegate for UINavigationBar that positions the bar at the top without extending
 * behind the status bar, because Compose applies top safe-area insets to the host.
 */
internal class NavigationBarDelegate : NSObject(), UINavigationBarDelegateProtocol {
    override fun positionForBar(bar: UIBarPositioningProtocol): Long {
        return UIBarPositionTop
    }
}
