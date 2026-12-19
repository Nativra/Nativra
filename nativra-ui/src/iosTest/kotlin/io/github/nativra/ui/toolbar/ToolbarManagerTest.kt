@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.toolbar

import io.github.nativra.ui.dropdown.AdaptiveDropDownItem
import io.github.nativra.ui.internal.onApplicationMain
import io.github.nativra.ui.internal.sameNativeObject
import io.github.nativra.ui.navigation.BarButtonActionHandler
import io.github.nativra.ui.navigation.UIKitUIBarButtonItem
import io.github.nativra.ui.utils.isIOS26OrAbove
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIColor
import platform.UIKit.UIToolbar
import platform.UIKit.UIView
import platform.UIKit.frame
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalNativeApi::class, NativeRuntimeApi::class)
class ToolbarManagerTest {
    @Test
    fun factoryDoesNotAttachToAnUnrelatedParent() = withManager { manager, view ->
        manager.update(listOf(UIKitUIBarButtonItem.title("Action")), density = 1f)

        assertNull(view.superview)
        assertEquals("Action", view.onlyItem().title)
    }

    @Test
    fun updatesLeaveTheOwningHostsFrameAndSiblingAlone() = withManager { manager, view ->
        val host = UIView(frame = CGRectMake(0.0, 0.0, 400.0, 800.0))
        val bottomBar = UIView(frame = CGRectMake(0.0, 740.0, 400.0, 60.0))
        host.addSubview(bottomBar)
        host.addSubview(view)
        try {
            view.setFrame(CGRectMake(16.0, 680.0, 368.0, 44.0))
            manager.update(listOf(UIKitUIBarButtonItem.title("First")), density = 1f)
            host.layoutIfNeeded()
            assertEquals(listOf(16.0, 680.0, 368.0, 44.0), view.frameValues())

            view.setFrame(CGRectMake(24.0, 220.0, 280.0, 52.0))
            manager.update(listOf(UIKitUIBarButtonItem.title("Second")), density = 2f)
            host.layoutIfNeeded()
            assertEquals(listOf(24.0, 220.0, 280.0, 52.0), view.frameValues())
            assertEquals(listOf(0.0, 740.0, 400.0, 60.0), bottomBar.frameValues())
            assertEquals(host, view.superview)
            assertTrue(host.constraints.isEmpty())

            manager.release()
            assertEquals(host, view.superview)
            assertEquals(host, bottomBar.superview)
        } finally {
            view.removeFromSuperview()
            bottomBar.removeFromSuperview()
        }
    }

    @Test
    fun targetsSurviveCollectionAndReplacedCallbacksAreRevoked() = withManager { manager, view ->
        val calls = mutableListOf<String>()
        manager.update(listOf(UIKitUIBarButtonItem.title("Action") { calls.add("old") }), density = 1f)
        GC.collect()
        val oldItem = view.onlyItem()
        val oldTarget = assertIs<BarButtonActionHandler>(oldItem.target)
        oldTarget.handleAction()

        manager.update(listOf(UIKitUIBarButtonItem.title("Action") { calls.add("new") }), density = 1f)
        oldTarget.handleAction()
        assertIs<BarButtonActionHandler>(view.onlyItem().target).handleAction()

        assertEquals(listOf("old", "new"), calls)
        assertNull(oldItem.target)
        assertNull(oldItem.action)
        assertFalse(oldItem.enabled)
    }

    @Test
    fun densityChangesRebuildItemsButEqualInputsReuseThem() = withManager { manager, view ->
        val items = listOf(UIKitUIBarButtonItem.title("Action"))
        manager.update(items, density = 1f)
        val first = view.onlyItem()
        manager.update(items.toList(), density = 1f)
        assertTrue(sameNativeObject(first, view.onlyItem()), "Equal inputs must retain the native item")

        manager.update(items, density = 2f)
        assertFalse(sameNativeObject(first, view.onlyItem()), "A density change must rebuild the native item")
        assertNull(first.target)
    }

    @Test
    fun deactivationRevokesSavedTargetsBeforeTheInteropRelease() = withManager { manager, view ->
        var calls = 0
        manager.update(listOf(UIKitUIBarButtonItem.title("Action") { calls++ }), density = 1f)
        val item = view.onlyItem()
        val target = assertIs<BarButtonActionHandler>(item.target)

        manager.deactivate()
        manager.deactivate()
        target.handleAction()
        manager.update(listOf(UIKitUIBarButtonItem.title("Late") { calls++ }), density = 2f)
        assertTrue(sameNativeObject(item, view.onlyItem()), "Only interop release may remove the deactivated item")
        assertEquals(0, calls)

        manager.release()
        target.handleAction()
        assertTrue(view.items.orEmpty().isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun releaseDisconnectsTargetsAndMenusIdempotently() = withManager { manager, view ->
        manager.update(
            listOf(
                UIKitUIBarButtonItem.title("Action"),
                UIKitUIBarButtonItem.withMenu(
                    title = "Menu",
                    menuItems = listOf(AdaptiveDropDownItem("Child", onClick = {})),
                ),
            ),
            density = 1f,
        )
        val retainedItems = view.items.orEmpty().map { assertIs<UIBarButtonItem>(it) }
        assertNotNull(retainedItems[1].menu)

        manager.release()
        manager.release()
        manager.deactivate()

        assertTrue(view.items.orEmpty().isEmpty())
        retainedItems.forEach { item ->
            assertNull(item.target)
            assertNull(item.action)
            assertNull(item.menu)
            assertFalse(item.enabled)
        }
    }

    @Test
    fun releasingOneManagerDoesNotDisableAnother() = withManager { firstManager, firstView ->
        withManager { secondManager, secondView ->
            var calls = 0
            val items = listOf(UIKitUIBarButtonItem.title("Action") { calls++ })
            firstManager.update(items, density = 1f)
            secondManager.update(items, density = 1f)
            val firstTarget = assertIs<BarButtonActionHandler>(firstView.onlyItem().target)

            firstManager.release()
            firstTarget.handleAction()
            assertIs<BarButtonActionHandler>(secondView.onlyItem().target).handleAction()
            assertEquals(1, calls)
        }
    }

    @Test
    fun releaseBeforeFirstUpdateIsTerminal() = withManager { manager, view ->
        manager.release()
        manager.update(listOf(UIKitUIBarButtonItem.title("Late")), density = 1f)
        assertTrue(view.items.orEmpty().isEmpty())
        assertNull(view.superview)
    }

    @Test
    fun toolbarConfiguresTransparentBackdropForLiquidGlass() = withManager { _, view ->
        assertFalse(view.opaque)
        assertEquals(UIColor.clearColor, view.backgroundColor)
        assertTrue(view.translucent)
        if (isIOS26OrAbove()) {
            assertNull(view.standardAppearance.backgroundEffect)
            assertNull(view.standardAppearance.backgroundColor)
            assertNull(view.scrollEdgeAppearance?.backgroundEffect)
            assertNull(view.scrollEdgeAppearance?.backgroundColor)
        }
    }

    private fun withManager(block: (ToolbarManager, UIToolbar) -> Unit) = onApplicationMain {
        val manager = ToolbarManager()
        val view = manager.toolbar
        try {
            block(manager, view)
        } finally {
            manager.release()
            view.removeFromSuperview()
        }
    }

    private fun UIToolbar.onlyItem(): UIBarButtonItem = assertIs<UIBarButtonItem>(items.orEmpty().single())

    private fun UIView.frameValues(): List<Double> = frame.useContents {
        listOf(origin.x, origin.y, size.width, size.height)
    }
}
