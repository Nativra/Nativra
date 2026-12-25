// SPDX-License-Identifier: Apache-2.0
@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)

package io.github.nativra.cupertino.icons

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.ExportObjCClass
import kotlinx.cinterop.ObjCObjectBase.OverrideInit
import kotlinx.cinterop.autoreleasepool
import kotlin.native.concurrent.Future
import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.internal.test.GeneratedSuites
import kotlin.native.internal.test.testLauncherEntryPoint
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.Foundation.NSClassFromString
import platform.Foundation.NSNotFound
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSStringFromClass
import platform.Foundation.NSThread
import platform.Foundation.NSTimer
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDelegateProtocol
import platform.UIKit.UIApplicationMain
import platform.UIKit.UIApplicationState.UIApplicationStateActive
import platform.UIKit.UIResponder
import platform.UIKit.UIScreen
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.accessibilityElementAtIndex
import platform.UIKit.accessibilityElementCount
import platform.UIKit.accessibilityElements
import platform.UIKit.accessibilityElementsHidden
import platform.UIKit.accessibilityLabel
import platform.UIKit.accessibilityTraits
import platform.UIKit.accessibilityValue
import platform.UIKit.isAccessibilityElement
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync
import platform.posix.usleep

@kotlin.native.concurrent.ThreadLocal
private var iconsAppArguments: Array<String> = emptyArray()

@kotlin.native.concurrent.ThreadLocal
private var iconsAppWindow: UIWindow? = null

private fun <T> onIconsMain(action: () -> T): T {
    if (NSThread.isMainThread) return action()
    return autoreleasepool {
        var result: Result<T>? = null
        dispatch_sync(dispatch_get_main_queue()) { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}

private fun requireIconsWindow(): UIWindow {
    check(NSThread.isMainThread)
    check(UIApplication.sharedApplication.applicationState == UIApplicationStateActive) {
        "CupertinoIconNativeAccessibilityTest requires an active foreground UIApplication"
    }
    return checkNotNull(iconsAppWindow) { "Missing owned CupertinoIcons test UIWindow" }
}

private fun collectNativeAccessibilityElements(root: UIView): List<NSObject> {
    check(root.window != null) { "Accessibility inspection requires an attached UIView" }
    val visited = mutableListOf<NSObject>()
    val elements = mutableListOf<NSObject>()
    fun visit(node: NSObject) {
        if (visited.any { it == node }) return
        check(visited.size < 2_048) { "Accessibility tree exceeded inspection bound" }
        visited += node
        if (node.accessibilityElementsHidden) return
        if (node is UIView && (node.hidden || node.alpha <= 0.01 || node.window == null)) return
        if (node.isAccessibilityElement) {
            elements += node
            return
        }
        val explicitChildren = node.accessibilityElements
        if (!explicitChildren.isNullOrEmpty()) {
            explicitChildren.forEach { visit(checkNotNull(it as? NSObject)) }
            return
        }
        val count = node.accessibilityElementCount()
        if (count in 1L..512L) {
            for (index in 0L until count) {
                visit(checkNotNull(node.accessibilityElementAtIndex(index) as? NSObject))
            }
        } else if (node is UIView) {
            node.subviews.filterIsInstance<UIView>().forEach(::visit)
        }
    }
    visit(root)
    return elements
}

private fun String?.containsPrivateUseGlyph(): Boolean =
    this?.any { it in '\uE000'..'\uF8FF' || it in '\uF900'..'\uF921' } == true

private class IconsApplicationUiTest {
    private lateinit var window: UIWindow
    private lateinit var previous: UIViewController
    private lateinit var controller: UIViewController
    private lateinit var content: MutableState<@Composable () -> Unit>
    private lateinit var generation: MutableIntState
    private var committedGeneration = -1

    init {
        check(!NSThread.isMainThread) { "Icons application tests must execute on the owned worker" }
        onIconsMain {
            window = requireIconsWindow()
            previous = checkNotNull(window.rootViewController)
            content = mutableStateOf({})
            generation = mutableIntStateOf(0)
            controller = ComposeUIViewController {
                val currentGen = generation.intValue
                content.value()
                SideEffect { committedGeneration = currentGen }
            }
            window.rootViewController = controller
            window.makeKeyAndVisible()
            window.layoutIfNeeded()
        }
    }

    val rootView: UIView get() = onIconsMain { controller.view }

    fun setContent(composable: @Composable () -> Unit) {
        val target = onIconsMain {
            val next = generation.intValue + 1
            content.value = composable
            generation.intValue = next
            next
        }
        waitUntil("composition generation $target") { committedGeneration >= target && controller.view.window != null }
    }

    fun waitUntil(description: String, timeoutSeconds: Double = 15.0, predicate: () -> Boolean) {
        val deadline = NSProcessInfo.processInfo.systemUptime + timeoutSeconds
        while (NSProcessInfo.processInfo.systemUptime < deadline) {
            if (onIconsMain { controller.view.layoutIfNeeded(); predicate() }) return
            usleep(10_000u)
        }
        error("Timed out waiting for $description")
    }

    fun close() {
        onIconsMain {
            window.rootViewController = previous
            window.layoutIfNeeded()
        }
    }
}

private fun runIconsApplicationTest(block: IconsApplicationUiTest.() -> Unit) {
    val host = IconsApplicationUiTest()
    try {
        host.block()
    } finally {
        host.close()
    }
}

/**
 * Verifies #97 directly against UIKit's real exported accessibility tree in a
 * foreground UIApplication + ComposeUIViewController on iOS Simulator (x86sim).
 */
class CupertinoIconNativeAccessibilityTest {
    @Test
    fun decorativeAndLabeledCupertinoIconsExposeCleanNativeAccessibilityTreeAtDefaultAndLargeFontScales() =
        runIconsApplicationTest {
            val fontScaleState = mutableStateOf(1.0f)
            setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScaleState.value)) {
                    Column {
                        CupertinoIcon(CupertinoIcons.house, contentDescription = null)
                        CupertinoIcon(CupertinoIcons.heartFill, contentDescription = "Favorite")
                        IconButton(
                            onClick = {},
                            modifier = Modifier.semantics { contentDescription = "Open home" },
                        ) {
                            CupertinoIcon(CupertinoIcons.house, contentDescription = null)
                        }
                        Button(onClick = {}) {
                            CupertinoIcon(CupertinoIcons.starFill, contentDescription = "Bookmark action")
                        }
                    }
                }
            }

            for (fontScale in listOf(1.0f, 2.0f)) {
                onIconsMain { fontScaleState.value = fontScale }
                waitUntil("UIKit accessibility tree at fontScale=$fontScale") {
                    val labels = collectNativeAccessibilityElements(rootView).mapNotNull { it.accessibilityLabel }
                    "Favorite" in labels && "Open home" in labels && "Bookmark action" in labels
                }
                val elements = onIconsMain { collectNativeAccessibilityElements(rootView) }
                val labels = onIconsMain { elements.mapNotNull { it.accessibilityLabel } }
                val values = onIconsMain { elements.mapNotNull { it.accessibilityValue } }

                assertTrue(labels.none { it.containsPrivateUseGlyph() }, "Private-use glyph leaked into UIKit accessibilityLabel: $labels")
                assertTrue(values.none { it.containsPrivateUseGlyph() }, "Private-use glyph leaked into UIKit accessibilityValue: $values")
                assertEquals(1, labels.count { it == "Favorite" }, "Expected exactly one Favorite label, got $labels")
                assertEquals(1, labels.count { it == "Open home" }, "Expected exactly one Open home label, got $labels")
                assertEquals(1, labels.count { it == "Bookmark action" }, "Expected exactly one Bookmark action label, got $labels")

                onIconsMain {
                    val openHome = elements.single { it.accessibilityLabel == "Open home" }
                    assertTrue(
                        openHome.accessibilityTraits and UIAccessibilityTraitButton != 0UL,
                        "Open home IconButton must keep UIAccessibilityTraitButton",
                    )
                    val bookmark = elements.single { it.accessibilityLabel == "Bookmark action" }
                    assertTrue(
                        bookmark.accessibilityTraits and UIAccessibilityTraitButton != 0UL,
                        "Bookmark Button must keep UIAccessibilityTraitButton",
                    )
                }
                println(
                    "NATIVRA_ICON_A11Y fontScale=$fontScale elementCount=${elements.size} " +
                        "labels=$labels privateUseGlyphs=0",
                )
            }
        }

    @Test
    fun decorativeOnlyCupertinoIconProducesZeroNativeAccessibilityElements() = runIconsApplicationTest {
        setContent {
            CupertinoIcon(CupertinoIcons.gear, contentDescription = null)
        }
        waitUntil("initial frame settle") { rootView.window != null }
        usleep(100_000u)
        val elements = onIconsMain { collectNativeAccessibilityElements(rootView) }
        val labels = onIconsMain { elements.mapNotNull { it.accessibilityLabel } }
        assertTrue(labels.none { it.containsPrivateUseGlyph() }, "Decorative glyph leaked into accessibilityLabel: $labels")
        assertFalse(labels.any { it.isNotBlank() }, "Decorative CupertinoIcon must not expose any accessible label, got $labels")
        println("NATIVRA_ICON_A11Y_DECORATIVE elementCount=${elements.size} labels=$labels")
    }
}

@ExportObjCClass(name = "NativraCupertinoIconsTestDelegate")
class CupertinoIconsTestApplicationDelegate : UIResponder, UIApplicationDelegateProtocol {
    @OverrideInit
    constructor() : super()

    private var ownedWindow: UIWindow? = null
    private var timer: NSTimer? = null
    private var started = false
    private var startedAt = 0.0
    private var worker: Worker? = null
    private var runner: Future<Int>? = null
    private var termination: Future<Unit>? = null
    private var runnerExit = 1

    override fun application(
        application: UIApplication,
        didFinishLaunchingWithOptions: Map<Any?, *>?,
    ): Boolean {
        val window = UIWindow(frame = UIScreen.mainScreen.bounds)
        window.rootViewController = UIViewController()
        window.makeKeyAndVisible()
        ownedWindow = window
        iconsAppWindow = window
        startedAt = NSProcessInfo.processInfo.systemUptime
        timer = NSTimer.scheduledTimerWithTimeInterval(0.05, repeats = true) {
            pollCompletion()
        }
        return true
    }

    private fun pollCompletion() {
        check(NSThread.isMainThread)
        if (!started) {
            val window = ownedWindow ?: return
            window.layoutIfNeeded()
            val ready = UIApplication.sharedApplication.applicationState == UIApplicationStateActive &&
                window.isKeyWindow() && !window.hidden && window.rootViewController?.view?.window == window
            if (!ready) {
                if (NSProcessInfo.processInfo.systemUptime - startedAt >= 15.0) {
                    exitProcess(2)
                }
                return
            }
            started = true
            startedAt = NSProcessInfo.processInfo.systemUptime
            val owned = Worker.start(name = "nativra-cupertino-icons-a11y-worker")
            worker = owned
            val args = iconsAppArguments
            println("NATIVRA_UIKIT_ACTIVE mainWorker=${Worker.current.id} ownedWorker=${owned.id}")
            runner = owned.execute(TransferMode.SAFE, { args }) { testLauncherEntryPoint(it) }
            return
        }
        val pending = runner
        if (pending != null && pending.state != FutureState.SCHEDULED) {
            runnerExit = try { pending.result } catch (_: Throwable) { 1 }
            runner = null
            termination = checkNotNull(worker).requestTermination()
        }
        val stopping = termination
        if (stopping != null && stopping.state != FutureState.SCHEDULED) {
            try { stopping.result } catch (_: Throwable) { exitProcess(2) }
            timer?.invalidate()
            timer = null
            iconsAppWindow = null
            ownedWindow?.rootViewController = null
            ownedWindow = null
            println("NATIVRA_UIKIT_COMPLETED runnerExit=$runnerExit workerTerminated=true")
            exitProcess(runnerExit)
        }
    }
}

fun cupertinoIconsSimulatorMain(args: Array<String>) {
    val filtered = args + "--ktest_negative_gradle_filter=*.CupertinoIconNativeAccessibilityTest*"
    exitProcess(testLauncherEntryPoint(filtered))
}

fun cupertinoIconsApplicationMain(args: Array<String>) {
    check(NSThread.isMainThread)
    check(GeneratedSuites.suites.isNotEmpty()) { "Empty generated test registry" }
    iconsAppArguments = args
    val delegate = checkNotNull(NSClassFromString("NativraCupertinoIconsTestDelegate"))
    UIApplicationMain(0, null, null, NSStringFromClass(delegate))
}
