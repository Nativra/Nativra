// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(BetaInteropApi::class)

package io.github.nativra.ui.toolbar

import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.navigation.BarButtonActionHandler
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem
import io.github.nativra.ui.navigation.toUIBarButtonItem
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.isIOS26OrAbove
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIColor
import platform.UIKit.UIToolbar
import platform.UIKit.UIToolbarAppearance

/**
 * Owns items and action targets on the UI thread. UIKitView alone owns the view's
 * parent, frame and removal; this manager never installs root-view constraints.
 */
@OptIn(ExperimentalForeignApi::class)
internal class ToolbarManager {
    val toolbar = UIToolbar()
    private var currentItems: List<UIKitUIBarButtonItem> = emptyList()
    private var currentDensity: Float? = null
    private var currentDirection: LayoutDirection? = null
    private var nativeItems: List<UIBarButtonItem> = emptyList()
    private var actionHandlers: List<BarButtonActionHandler> = emptyList()
    private var actionScope: ToolbarActionScope? = null
    private var deactivated = false
    private var released = false

    init {
        toolbar.opaque = false
        toolbar.backgroundColor = UIColor.clearColor
        toolbar.translucent = true
        if (isIOS26OrAbove()) {
            val appearance = UIToolbarAppearance().apply {
                configureWithTransparentBackground()
            }
            toolbar.standardAppearance = appearance
            toolbar.compactAppearance = appearance
            toolbar.scrollEdgeAppearance = appearance
            toolbar.compactScrollEdgeAppearance = appearance
        }
    }

    fun deactivate() {
        deactivated = true
        actionScope?.release()
        currentItems = emptyList()
    }

    fun release() {
        if (released) return
        deactivate()
        clearItems()
        toolbar.setItems(emptyList<UIBarButtonItem>(), animated = false)
        released = true
    }

    fun applyLayoutDirection(layoutDirection: LayoutDirection) {
        if (!deactivated) toolbar.applyLayoutDirection(layoutDirection)
    }

    fun update(items: List<UIKitUIBarButtonItem>, density: Float, direction: LayoutDirection = LayoutDirection.Ltr) {
        if (deactivated || (items == currentItems && density == currentDensity && direction == currentDirection)) return
        val animated = nativeItems.isNotEmpty()
        val nextScope = ToolbarActionScope()

        try {
            val guardedItems = nextScope.wrap(items)
            val nextHandlers = guardedItems.map { BarButtonActionHandler(it.onClick) }
            val nextItems = guardedItems.mapIndexed { index, item ->
                item.toUIBarButtonItem(nextHandlers[index], density, direction)
            }
            clearItems()
            actionScope = nextScope
            actionHandlers = nextHandlers
            nativeItems = nextItems
            toolbar.setItems(nextItems, animated = animated)
            currentItems = items.toList()
            currentDensity = density
            currentDirection = direction
        } catch (failure: Throwable) {
            nextScope.release()
            clearItems()
            toolbar.setItems(emptyList<UIBarButtonItem>(), animated = false)
            throw failure
        }
    }

    private fun clearItems() {
        actionScope?.release()
        actionScope = null
        nativeItems.forEach { item ->
            item.enabled = false
            item.target = null
            item.action = null
            item.menu = null
        }
        nativeItems = emptyList()
        actionHandlers = emptyList()
        currentItems = emptyList()
        currentDensity = null
        currentDirection = null
    }
}
