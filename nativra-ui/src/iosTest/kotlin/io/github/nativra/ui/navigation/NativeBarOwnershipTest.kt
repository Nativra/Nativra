@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.github.nativra.ui.internal.visibleNativeAccessibilityElements
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.internal.requireOwnedApplicationWindow
import io.github.nativra.ui.internal.runApplicationUiTest
import io.github.nativra.ui.internal.runNativeUiTest
import io.github.nativra.ui.internal.sameNativeObject
import io.github.nativra.ui.internal.waitForNative
import io.github.nativra.ui.uikit.UIKitImage
import io.github.nativra.ui.utils.toUIColor
import io.github.nativra.ui.utils.isIOS26OrAbove
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGPointMake
import platform.UIKit.*
import kotlin.test.*

class NativeBarOwnershipTest {
    @OptIn(ExperimentalNativraUiApi::class, ExperimentalMaterial3Api::class)
    @Test fun interactiveTransitionsCancelAndCompleteWithoutLeavingAccessibleBars() = runApplicationUiTest {
        lateinit var state: SeekableTransitionState<Int>
        lateinit var scope: CoroutineScope
        var completedCommands = 0
        val insets = WindowInsets(0, 0, 0, 0)
        val root = runOnIdle { checkNotNull(requireOwnedApplicationWindow().rootViewController).view }
        setContent {
            MaterialTheme {
                state = remember { SeekableTransitionState(0) }
                scope = rememberCoroutineScope()
                val transition = rememberTransition(state)
                transition.AnimatedContent(
                    modifier = Modifier.width(280.dp).clipToBounds(),
                    transitionSpec = {
                        slideInHorizontally(tween(1_000)) { it } togetherWith
                            slideOutHorizontally(tween(1_000)) { -it }
                    },
                ) { screen ->
                    AdaptiveScaffold(
                        contentWindowInsets = insets,
                        topBar = {
                            AdaptiveTopBar(title = {}, windowInsets = insets, iosTitle = "Interactive $screen",
                                iosTrailingItems = listOf(UIKitUIBarButtonItem(
                                    image = UIKitImage.SystemName("house"),
                                    accessibilityLabel = "Interactive action $screen",
                                )))
                        },
                        bottomBar = {
                            if (screen == 0) AdaptiveNavigationBar(windowInsets = insets,
                                iosItems = listOf(UIKitUITabBarItem("Interactive tab 0")), content = {})
                        },
                    ) { padding -> Box(Modifier.padding(padding)) }
                }
            }
        }
        fun labels() = visibleNativeAccessibilityElements(root).mapNotNull { it.accessibilityLabel }
        // generation=2 in the failed receipt is BEFORE the first seek command:
        // it was the initial hierarchy/title-label predicate, not interactive cancellation.
        // UIKit owns title accessibility (including grouping); use the explicitly
        // labeled native action as the stable ownership witness on iOS 26 too.
        fun awaitBars(phase: String, predicate: () -> Boolean) {
            try { awaitMain("bar ownership: $phase", predicate) } catch (failure: Throwable) {
                val detail = io.github.nativra.ui.internal.onApplicationMain {
                    "bars=${root.descendantBars().size} labels=${labels()} commands=$completedCommands " +
                        "state=${state.currentState}->${state.targetState} fraction=${state.fraction}"
                }
                throw IllegalStateException("$phase: $detail", failure)
            }
        }
        awaitBars("initial attached hierarchy") { root.descendantBars().size == 2 }
        awaitBars("initial exported action") { "Interactive action 0" in labels() }
        val original = runOnIdle { root.descendantBars() }
        fun seek(progress: Float) {
            val expected = completedCommands + 1
            runOnIdle { scope.launch { state.seekTo(progress, 1); completedCommands++ } }
            awaitBars("seek $progress") {
                completedCommands == expected && root.descendantBars().filterIsInstance<UINavigationBar>().size == 2 &&
                    root.descendantBars().filterIsInstance<UINavigationBar>().all { bar ->
                        val x = bar.convertRect(bar.bounds, toView = root).useContents { origin.x }
                        if (bar.topItem?.title == "Interactive 0") x < -1.0 else x in 1.0..279.0
                    }
            }
            runOnIdle { assertEquals(progress, state.fraction, .001f) }
        }
        // Drive production AnimatedContent with interactive progress, including a reversal.
        // This is controlled transition progress, not a synthesized OS edge-swipe gesture.
        seek(.25f)
        seek(.7f)
        seek(.35f)
        val abandoned = runOnIdle {
            root.descendantBars().filterIsInstance<UINavigationBar>().single { it.topItem?.title == "Interactive 1" }
        }
        runOnIdle { scope.launch { state.snapTo(0); completedCommands++ } }
        awaitBars("cancel to original") {
            abandoned.window == null && root.descendantBars().size == 2 &&
                "Interactive action 0" in labels() && "Interactive action 1" !in labels()
        }
        runOnIdle {
            assertTrue(original.all { old -> root.descendantBars().any { sameNativeObject(it, old) } })
            assertFalse(abandoned.isDescendantOfView(root))
            assertTrue("Interactive tab 0" in labels())
        }
        seek(.4f)
        seek(.8f)
        runOnIdle { scope.launch { state.animateTo(1, animationSpec = tween(200)); completedCommands++ } }
        awaitBars("complete to destination") {
            state.currentState == 1 && root.descendantBars().size == 1 && original.all { it.window == null } &&
                "Interactive action 1" in labels() && "Interactive action 0" !in labels() && "Interactive tab 0" !in labels()
        }
        runOnIdle {
            assertTrue(original.none { it.isDescendantOfView(root) })
            assertEquals("Interactive 1", (root.descendantBars().single() as UINavigationBar).topItem?.title)
        }
        println("NATIVRA_BAR_INTERACTIVE cancelProgress=0.25,0.7,0.35 completeProgress=0.4,0.8,1.0 " +
            "cancelledAndDepartingBarsDetached=true nativeAccessibilityTreeChecked=true")
    }

    @Test fun emptyTabsAndOutOfRangeIndicesClearSelection() = runNativeUiTest {
        val bar = UITabBar()
        val selections = mutableListOf<Int>()
        val manager = TabBarManager(bar) { selections += it }
        val items = listOf(UIKitUITabBarItem("One"), UIKitUITabBarItem("Two"))
        manager.setItems(items, 99, 1f)
        assertNull(bar.selectedItem)
        manager.setItems(items, 1, 1f)
        assertEquals(1L, bar.selectedItem?.tag)
        manager.setItems(items, -1, 1f)
        assertNull(bar.selectedItem)
        val originalItems = bar.items.orEmpty().filterIsInstance<UITabBarItem>()
        assertEquals(listOf("One", "Two"), originalItems.map { it.title })
        val delegate = assertIs<UITabBarDelegate>(bar.delegate)
        delegate.tabBar(bar, originalItems[0]) // Real production native entrypoint, not a touch injection.
        assertEquals(listOf(0), selections)
        assertEquals(0L, bar.selectedItem?.tag)
        manager.setItems(emptyList(), 0, 1f)
        assertTrue(bar.items.isNullOrEmpty())
        assertNull(bar.selectedItem)
        delegate.tabBar(bar, originalItems[1]) // Late callback cannot resurrect a cleared selection.
        assertNull(bar.selectedItem)
        assertEquals(listOf(0), selections)
        manager.setItems(items, -1, 1f)
        assertNull(bar.selectedItem)
        val repopulated = bar.items.orEmpty().filterIsInstance<UITabBarItem>()
        assertEquals(listOf("One", "Two"), repopulated.map { it.title })
        assertEquals(listOf(0), selections) // Programmatic setup never fabricates a callback.
        delegate.tabBar(bar, repopulated[1])
        assertEquals(listOf(0, 1), selections)
        assertEquals(1L, bar.selectedItem?.tag)
    }

    @Test fun selectionUsesCurrentNativeMembershipInsteadOfStaleOrMutableTags() = runNativeUiTest {
        val bar = UITabBar()
        val selections = mutableListOf<Int>()
        val manager = TabBarManager(bar) { selections += it }
        val items = listOf(UIKitUITabBarItem("One"), UIKitUITabBarItem("Two"))
        manager.setItems(items, 0, 1f)
        val oldItems = bar.items.orEmpty().filterIsInstance<UITabBarItem>()
        val delegate = assertIs<UITabBarDelegate>(bar.delegate)

        manager.setItems(items.reversed(), 1, 1f)
        val current = bar.items.orEmpty().filterIsInstance<UITabBarItem>()
        assertEquals(listOf("Two", "One"), current.map { it.title })
        assertEquals(1L, bar.selectedItem?.tag)
        delegate.tabBar(bar, oldItems[0])
        delegate.tabBar(bar, UITabBarItem("Foreign", null, 0))
        assertTrue(selections.isEmpty())
        assertEquals(1L, bar.selectedItem?.tag)

        current[0].tag = Long.MAX_VALUE
        delegate.tabBar(bar, current[0])
        assertEquals(listOf(0), selections) // Index derives from current native items, not a narrowing Long tag.
        assertEquals("Two", bar.selectedItem?.title)

        val foreignBar = UITabBar()
        delegate.tabBar(foreignBar, current[1])
        assertNull(foreignBar.selectedItem)
        assertEquals(listOf(0), selections)
        bar.delegate = UITabBarDelegate { selections += 99 }
        delegate.tabBar(bar, current[1]) // Replaced delegate cannot deliver an obsolete callback.
        assertEquals(listOf(0), selections)
        assertEquals("Two", bar.selectedItem?.title)
    }

    @Test fun mainNavigationBarCarriesCustomTintAndImageOnlyVoiceOverLabel() = runNativeUiTest {
        val bar = UINavigationBar()
        val manager = TopBarManager(bar)
        val item = UIKitUIBarButtonItem(image = UIKitImage.SystemName("house"), accessibilityLabel = "Open home")
        val tint = Color(0xFF1976D2)
        manager.update("Home", emptyList(), listOf(item), UIKitNavigationBarConfiguration(tintColor = tint), false, 1f)
        assertEquals(tint.toUIColor(), bar.tintColor)
        val rendered = bar.topItem?.rightBarButtonItems?.filterIsInstance<UIBarButtonItem>()?.single()
            ?: error("The native navigation bar must expose its image-only item")
        assertNotNull(rendered.image)
        assertEquals("Open home", rendered.accessibilityLabel)
    }

    @Test fun tabBarConfigurationAppliesExplicitTintsAndRestoresNativeDefaults() = runNativeUiTest {
        val bar = UITabBar().apply {
            tintColor = UIColor.blueColor
            unselectedItemTintColor = UIColor.grayColor
        }
        val manager = TabBarManager(bar) {}
        manager.updateConfiguration(UIKitTabBarConfiguration(Color.Red, Color.Green, isTranslucent = false))
        assertEquals(Color.Red.toUIColor(), bar.tintColor)
        assertEquals(Color.Green.toUIColor(), bar.unselectedItemTintColor)
        assertFalse(bar.translucent)

        manager.updateConfiguration(UIKitTabBarConfiguration())
        assertEquals(UIColor.blueColor, bar.tintColor)
        assertEquals(UIColor.grayColor, bar.unselectedItemTintColor)
        assertTrue(bar.translucent)
    }

    @OptIn(ExperimentalNativraUiApi::class, ExperimentalMaterial3Api::class)
    @Test fun nestedScaffoldSwitchesBetweenDifferentBarsAndNoBars() = runApplicationUiTest {
        val route = mutableIntStateOf(0)
        val zeroInsets = WindowInsets(0, 0, 0, 0)
        val root = runOnIdle { requireNotNull(requireOwnedApplicationWindow().rootViewController).view }
        setContent {
            MaterialTheme {
                AdaptiveScaffold(contentWindowInsets = zeroInsets) { outerPadding ->
                    AnimatedContent(
                        targetState = route.intValue,
                        modifier = Modifier.padding(outerPadding).width(220.dp).clipToBounds().alpha(0.6f),
                        transitionSpec = {
                            val direction = if (targetState > initialState) 1 else -1
                            slideInHorizontally(tween(1_000)) { direction * it } togetherWith
                                slideOutHorizontally(tween(1_000)) { -direction * it }
                        },
                    ) { screen ->
                        val scrollState = rememberTopAppBarState(initialContentOffset = if (screen == 0) 0f else -100f)
                        val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(scrollState)
                        AdaptiveScaffold(
                            // Keep the animated viewport at 220 dp while allowing a narrower route.
                            modifier = Modifier.wrapContentWidth(Alignment.Start)
                                .width(if (screen == 0) 180.dp else 220.dp),
                            contentWindowInsets = zeroInsets,
                            topBar = {
                                if (screen != 2) AdaptiveTopBar(
                                    title = {}, windowInsets = zeroInsets, iosTitle = "Screen $screen",
                                    scrollBehavior = scrollBehavior,
                                )
                            },
                            bottomBar = {
                                if (screen == 0) AdaptiveNavigationBar(
                                    windowInsets = zeroInsets,
                                    iosItems = listOf(UIKitUITabBarItem("Tab")),
                                    content = {},
                                )
                            },
                        ) { padding -> Box(Modifier.padding(padding)) }
                    }
                }
            }
        }
        waitForNative {
            root.descendantBars().any { it is UITabBar } &&
                root.descendantBars().filterIsInstance<UINavigationBar>().singleOrNull()?.topItem?.title == "Screen 0"
        }
        val firstBars = runOnIdle {
            val bars = root.descendantBars()
            assertEquals(2, bars.size)
            assertTrue(bars.all { it.superview is NativeBarHost && sameNativeObject(it.window, root.window) })
            val top = bars.filterIsInstance<UINavigationBar>().single()
            assertEquals(180.0, top.bounds.useContents { size.width }, 1.0)
            if (!isIOS26OrAbove()) assertNull(top.standardAppearance.backgroundEffect)
            route.intValue = 1
            bars
        }
        waitForNative {
            val bars = root.descendantBars().filterIsInstance<UINavigationBar>()
            val outgoing = bars.singleOrNull { it.topItem?.title == "Screen 0" }
            val incoming = bars.singleOrNull { it.topItem?.title == "Screen 1" }
            if (outgoing == null || incoming == null) false else {
                assertTrue(outgoing.superview is NativeBarHost && incoming.superview is NativeBarHost)
                val outgoingX = outgoing.convertRect(outgoing.bounds, toView = root).useContents { origin.x }
                val incomingX = incoming.convertRect(incoming.bounds, toView = root).useContents { origin.x }
                if (outgoingX < -10.0 && incomingX in 35.0..180.0) {
                    assertClippedAtTrailingEdge(root, incoming)
                    if (!isIOS26OrAbove()) {
                        assertNull(outgoing.standardAppearance.backgroundEffect)
                        assertNotNull(incoming.standardAppearance.backgroundEffect)
                    }
                    true
                } else false
            }
        }
        waitForNative {
            val bar = root.descendantBars().singleOrNull() as? UINavigationBar
            bar?.topItem?.title == "Screen 1" && firstBars.all { it.window == null }
        }
        val secondBar = runOnIdle {
            val bar = root.descendantBars().single()
            assertTrue(bar.superview is NativeBarHost)
            assertEquals(220.0, bar.bounds.useContents { size.width }, 1.0)
            route.intValue = 0
            bar
        }
        waitForNative {
            val incoming = root.descendantBars().filterIsInstance<UINavigationBar>().singleOrNull { it.topItem?.title == "Screen 0" }
            val outgoing = secondBar as UINavigationBar
            if (incoming == null || outgoing.window == null) false else {
                val incomingX = incoming.convertRect(incoming.bounds, toView = root).useContents { origin.x }
                val outgoingX = outgoing.convertRect(outgoing.bounds, toView = root).useContents { origin.x }
                if (incomingX < -10.0 && outgoingX in 35.0..180.0) {
                    assertClippedAtTrailingEdge(root, outgoing)
                    if (!isIOS26OrAbove()) {
                        assertNull(incoming.standardAppearance.backgroundEffect)
                        assertNotNull(outgoing.standardAppearance.backgroundEffect)
                    }
                    true
                } else false
            }
        }
        waitForNative { secondBar.window == null && root.descendantBars().size == 2 }
        val poppedBars = runOnIdle {
            root.descendantBars().also { route.intValue = 2 }
        }
        waitForNative { root.descendantBars().isEmpty() && poppedBars.all { it.window == null } }
    }

    private fun assertClippedAtTrailingEdge(root: UIView, bar: UINavigationBar) {
        val y = bar.convertRect(bar.bounds, toView = root).useContents { origin.y + size.height / 2 }
        val outside = root.hitTest(CGPointMake(232.0, y), withEvent = null)
        assertTrue(outside == null || !outside.isDescendantOfView(bar), "Translated bar leaked hit testing past the clip")
        val ancestors = generateSequence<UIView>(bar) { it.superview }.toList()
        assertTrue(ancestors.any { view ->
            view.clipsToBounds && view.convertRect(view.bounds, toView = root).useContents {
                origin.x + size.width <= 221.0
            }
        }, buildString {
            append("UIKit must clip the translated bar's rendered bounds: ")
            append(ancestors.joinToString(" -> ") { view ->
                val rect = view.convertRect(view.bounds, toView = root).useContents {
                    "x=${origin.x},w=${size.width},r=${origin.x + size.width}"
                }
                val name = view.description?.substringBefore(';') ?: "UIView"
                "$name(clip=${view.clipsToBounds},$rect)"
            })
        })
        val opacity = ancestors.fold(1.0) { alpha, view -> alpha * view.alpha }
        // Compose 1.12 clips the UIKit interop wrapper to layout bounds but keeps it
        // in the native hierarchy, outside the Compose graphics layer applying alpha.
        assertEquals(1.0, opacity, absoluteTolerance = 0.02)
    }

    private fun UIView.descendantBars(): List<UIView> =
        if (this is UINavigationBar || this is UITabBar) listOf(this)
        else subviews.filterIsInstance<UIView>().flatMap { it.descendantBars() }

    @Test fun barLivesInsideItsHostAndContinuesMeasuringAfterLayoutChanges() = runNativeUiTest {
        val bar = UINavigationBar()
        val host = NativeBarHost(bar)
        val parent = UIView(frame = CGRectMake(0.0, 0.0, 640.0, 44.0))
        parent.addSubview(host)
        var callbacks = 0
        host.onMeasuredHeight = { callbacks++ }
        host.setFrame(CGRectMake(0.0, 0.0, 320.0, 44.0))
        host.layoutIfNeeded()
        assertEquals(host, bar.superview)
        assertTrue(callbacks > 0)
        host.setFrame(CGRectMake(0.0, 0.0, 640.0, 44.0))
        host.invalidateMeasurement()
        host.layoutIfNeeded()
        assertEquals(host, bar.superview)
        // This asserts persistent ownership/layout only, not a physical orientation/trait change.
    }

    @Test
    fun realNativeBarsRemainChildrenOfTheirHostAcrossLayoutAndReattachment() = runNativeUiTest {
        val navBar = UINavigationBar()
        val navContainer = UIView(frame = CGRectMake(0.0, 0.0, 320.0, 44.0))
        val navHost = NativeBarHost(navBar)
        val navHeights = mutableListOf<Double>()
        navHost.onMeasuredHeight = { navHeights += it }
        navHost.setFrame(CGRectMake(0.0, 0.0, 320.0, 44.0))
        navContainer.addSubview(navHost)
        navHost.layoutIfNeeded()

        assertEquals(navHost, navBar.superview)
        assertTrue(navHeights.isNotEmpty(), "the real navigation bar must report a positive height")
        assertTrue(navHeights.all { it.isFinite() && it > 0.0 })

        repeat(40) { navHost.layoutIfNeeded() }
        navHost.setFrame(CGRectMake(0.0, 0.0, 640.0, 44.0))
        navHost.layoutIfNeeded()
        assertEquals(navHost, navBar.superview)

        navHost.removeFromSuperview()
        assertEquals(navHost, navBar.superview, "detaching the host must not reparent the bar")
        navContainer.addSubview(navHost)
        navHost.layoutIfNeeded()
        assertEquals(navHost, navBar.superview)
        assertTrue(navHeights.all { it.isFinite() && it > 0.0 })

        val tabBar = UITabBar()
        val tabContainer = UIView(frame = CGRectMake(0.0, 0.0, 320.0, 49.0))
        val tabHost = NativeBarHost(tabBar)
        tabHost.setFrame(CGRectMake(0.0, 0.0, 320.0, 49.0))
        tabContainer.addSubview(tabHost)
        tabHost.layoutIfNeeded()
        assertEquals(tabHost, tabBar.superview)
        tabHost.setFrame(CGRectMake(0.0, 0.0, 640.0, 49.0))
        tabHost.layoutIfNeeded()
        assertEquals(tabHost, tabBar.superview)
        tabHost.removeFromSuperview()
        assertEquals(tabHost, tabBar.superview)
        tabContainer.addSubview(tabHost)
        tabHost.layoutIfNeeded()
        assertEquals(tabHost, tabBar.superview)
    }

    @Test
    fun stableLayoutsDoNotSpinButLaterGeometryAndTraitInvalidationStillMeasure() = runNativeUiTest {
        val bar = ControlledBarView()
        bar.preferredHeight = 44.0
        val container = UIView(frame = CGRectMake(0.0, 0.0, 320.0, 44.0))
        val host = NativeBarHost(bar)
        val heights = mutableListOf<Double>()
        host.onMeasuredHeight = { heights += it }
        host.setFrame(CGRectMake(0.0, 0.0, 320.0, 44.0))
        container.addSubview(host)
        host.layoutIfNeeded()

        assertEquals(listOf(44.0), heights)

        repeat(64) { host.layoutIfNeeded() }
        assertEquals(1, heights.size, "stable layout must not restart a frame loop")

        bar.preferredHeight = 88.0
        host.invalidateMeasurement()
        host.layoutIfNeeded()
        assertEquals(88.0, heights.last())

        bar.preferredHeight = 66.0
        host.setFrame(CGRectMake(0.0, 0.0, 640.0, 44.0))
        host.layoutIfNeeded()
        assertEquals(66.0, heights.last())

        bar.preferredHeight = 55.0
        host.safeAreaInsetsDidChange()
        host.layoutIfNeeded()
        assertEquals(55.0, heights.last())

        bar.preferredHeight = 77.0
        host.traitCollectionDidChange(host.traitCollection)
        host.layoutIfNeeded()
        assertEquals(77.0, heights.last())

        val beforeDetach = heights.size
        host.removeFromSuperview()
        bar.preferredHeight = 33.0
        host.invalidateMeasurement()
        host.layoutIfNeeded()
        assertEquals(beforeDetach, heights.size, "a detached host must not deliver a late measurement")

        container.addSubview(host)
        host.layoutIfNeeded()
        assertEquals(33.0, heights.last())
        val attachedCount = heights.size

        host.onMeasuredHeight = null
        bar.preferredHeight = 22.0
        host.invalidateMeasurement()
        host.layoutIfNeeded()
        assertEquals(attachedCount, heights.size, "a disposed callback must stay silent")
    }

    @Test
    fun callbackInstalledAfterEarlyLayoutReceivesTheCurrentHeight() = runNativeUiTest {
        val bar = ControlledBarView()
        bar.preferredHeight = 44.0
        val container = UIView(frame = CGRectMake(0.0, 0.0, 320.0, 44.0))
        val host = NativeBarHost(bar)
        host.setFrame(CGRectMake(0.0, 0.0, 320.0, 44.0))
        container.addSubview(host)
        host.layoutIfNeeded()

        val heights = mutableListOf<Double>()
        host.onMeasuredHeight = { heights += it }
        host.layoutIfNeeded()
        assertEquals(listOf(44.0), heights)
    }

    @Test
    fun synchronousMeasurementResizeUpdatesChildInTheSameLayoutPass() = runNativeUiTest {
        val bar = ControlledBarView().apply { preferredHeight = 54.0 }
        val parent = UIView(frame = CGRectMake(0.0, 0.0, 280.0, 100.0))
        val host = NativeBarHost(bar)
        var callbacks = 0
        host.setFrame(CGRectMake(0.0, 0.0, 280.0, 1.0))
        host.onMeasuredHeight = { height ->
            callbacks++
            host.setFrame(CGRectMake(0.0, 0.0, 280.0, height))
        }
        parent.addSubview(host)
        host.layoutIfNeeded()
        assertEquals(54.0, bar.bounds.useContents { size.height })
        repeat(64) { host.layoutIfNeeded() }
        assertEquals(1, callbacks)
    }

    @Test
    fun nativeBarHostAndLiquidGlassBarsPreserveTransparentBackgrounds() = runNativeUiTest {
        val navBar = UINavigationBar()
        val navHost = NativeBarHost(navBar)
        assertFalse(navHost.opaque)
        assertEquals(UIColor.clearColor, navHost.backgroundColor)
        assertFalse(navHost.clipsToBounds)
        assertFalse(navBar.opaque)
        assertEquals(UIColor.clearColor, navBar.backgroundColor)

        val topManager = TopBarManager(navBar)
        topManager.update(
            title = "Transparent",
            leadingItems = emptyList(),
            trailingItems = emptyList(),
            configuration = UIKitNavigationBarConfiguration(),
            isLiquidGlassEnabled = true,
            density = 2f,
        )
        assertEquals(UIBarPositionTop, NavigationBarDelegate().positionForBar(navBar))
        assertNull(navBar.standardAppearance.backgroundEffect)
        assertNull(navBar.standardAppearance.backgroundColor)
        assertNull(navBar.scrollEdgeAppearance?.backgroundEffect)
        assertNull(navBar.scrollEdgeAppearance?.backgroundColor)

        val tabBar = UITabBar()
        val tabHost = NativeBarHost(tabBar)
        val tabManager = TabBarManager(tabBar) {}
        tabManager.updateConfiguration(UIKitTabBarConfiguration())
        assertFalse(tabHost.opaque)
        assertEquals(UIColor.clearColor, tabHost.backgroundColor)
        assertFalse(tabBar.opaque)
        assertEquals(UIColor.clearColor, tabBar.backgroundColor)
        if (isIOS26OrAbove()) {
            assertNull(tabBar.standardAppearance.backgroundEffect)
            assertNull(tabBar.standardAppearance.backgroundColor)
            assertNull(tabBar.scrollEdgeAppearance?.backgroundEffect)
            assertNull(tabBar.scrollEdgeAppearance?.backgroundColor)
        }
    }

    /** Deterministic sizing for exercising the host's layout contract; it is a real UIView. */
    private class ControlledBarView : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
        var preferredHeight: Double = 0.0

        override fun sizeThatFits(size: CValue<CGSize>): CValue<CGSize> =
            size.useContents { CGSizeMake(width, preferredHeight) }
    }
}
