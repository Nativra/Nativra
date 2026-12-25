// SPDX-License-Identifier: Apache-2.0
@file:OptIn(
    androidx.compose.ui.test.ExperimentalTestApi::class,
    io.github.nativra.ui.ExperimentalNativraUiApi::class,
)

package io.github.nativra.ui.utils

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlinx.coroutines.launch
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import kotlin.time.TimeSource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.asSkikoRuntimeShader
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.nativra.ui.button.LiquidGlassButton
import io.github.nativra.ui.button.LiquidGlassButtonDefaults
import io.github.nativra.ui.slider.LiquidGlassSlider
import io.github.nativra.ui.toggle.AdaptiveSwitch
import io.github.nativra.ui.toggle.LiquidGlassSwitch
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiquidGlassAccessibilityPolicyTest {
    @Test
    fun scrollingBackdropCannotChangeReducedTransparencySurfaces() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            val dark = mutableStateOf(false)
            lateinit var scroll: androidx.compose.foundation.ScrollState
            lateinit var scope: kotlinx.coroutines.CoroutineScope
            var samplerCalls = 0
            setContent {
                scroll = rememberScrollState()
                scope = rememberCoroutineScope()
                val layer = rememberLayerBackdrop()
                val forbiddenBackdrop = rememberBackdrop(layer) { _ ->
                    samplerCalls++
                    error("Reduced transparency sampled a scrolling backdrop")
                }
                MaterialTheme(colorScheme = if (dark.value) darkColorScheme(surface = Color.Black)
                    else lightColorScheme(surface = Color.White)) {
                    CompositionLocalProvider(
                        LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(reducedTransparency = true),
                        LocalBackdrop provides forbiddenBackdrop,
                    ) {
                        Box(Modifier.size(240.dp, 96.dp)) {
                            Column(Modifier.size(240.dp, 96.dp).testTag("scroll-backdrop")
                                .verticalScroll(scroll).layerBackdrop(layer)) {
                                Box(Modifier.fillMaxWidth().height(96.dp).background(Color.Cyan))
                                Box(Modifier.fillMaxWidth().height(96.dp).background(Color.Magenta))
                            }
                            LiquidGlassButton({}, Modifier.align(Alignment.CenterEnd).size(64.dp, 48.dp)
                                .testTag("opaque-over-scroll")) {}
                        }
                    }
                }
            }
            for (isDark in listOf(false, true)) {
                runOnIdle { dark.value = isDark; scope.launch { scroll.scrollTo(0) } }
                waitForIdle()
                val beforeBackdrop = captureOwnedCenterColor("scroll-backdrop")
                val beforeSurface = captureOwnedCenterColor("opaque-over-scroll")
                assertEquals(if (isDark) Color.Black else Color.White, beforeSurface)
                runOnIdle { scope.launch { scroll.scrollTo(scroll.maxValue) } }
                waitForIdle()
                assertTrue(scroll.value > 0)
                assertTrue(beforeBackdrop != captureOwnedCenterColor("scroll-backdrop"), "The actual backdrop must move")
                assertEquals(beforeSurface, captureOwnedCenterColor("opaque-over-scroll"))
                assertEquals(0, samplerCalls)
            }
        }
    }

    @Test
    fun observersAreSharedUntilTheLastConsumerReleasesThem() {
        val removed = mutableListOf<Int>()
        var registrations = 0
        var currentPolicy = LiquidGlassEffectsPolicy()
        lateinit var update: () -> Unit
        val observers = LiquidGlassEffectsObservers(
            readPolicy = { currentPolicy },
            register = {
                update = it
                listOf(++registrations, ++registrations)
            },
            remove = { removed += it },
        )

        observers.acquire()
        observers.acquire()
        assertEquals(2, registrations)
        assertEquals(currentPolicy, observers.observedPolicy)
        observers.release()
        assertTrue(removed.isEmpty())

        currentPolicy = LiquidGlassEffectsPolicy(reducedMotion = true)
        update()
        assertEquals(currentPolicy, observers.observedPolicy)
        observers.release()
        assertEquals(listOf(1, 2), removed)
        update()
        assertNull(observers.observedPolicy)

        currentPolicy = LiquidGlassEffectsPolicy(reducedTransparency = true)
        observers.acquire()
        assertEquals(4, registrations)
        assertEquals(currentPolicy, observers.observedPolicy)
        observers.release()
        assertEquals(listOf(1, 2, 3, 4), removed)
    }

    @Test
    fun hundredNormalButtonsKeepOptionalShaderAllocationAtZero() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            val helpers = mutableListOf<InteractiveHighlight>()
            val showButtons = mutableStateOf(true)
            var clicks = 0
            setContent {
                CompositionLocalProvider(
                    LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(),
                    LocalInteractiveHighlightConstructionObserver provides { helpers.add(it) },
                ) {
                    if (showButtons.value) {
                        Column {
                            repeat(100) { index ->
                                LiquidGlassButton({ clicks++ }, Modifier.testTag("button-$index")) {}
                            }
                        }
                    }
                }
            }
            waitForIdle()
            assertEquals(100, helpers.toSet().size)
            assertTrue(helpers.all { !it.hasAttemptedShader && it.ownedDrawingShader == null })
            onNodeWithTag("button-0").performTouchInput { click() }
            waitForIdle()
            assertEquals(1, clicks)
            val started = TimeSource.Monotonic.markNow()
            mainClock.autoAdvance = false
            try {
                repeat(60) {
                    mainClock.advanceTimeBy(16)
                    runOnUiThread {
                        assertEquals(100, helpers.size, "A frame recreated highlight helpers")
                        assertTrue(helpers.all { !it.hasAttemptedShader && it.ownedDrawingShader == null })
                    }
                }
                assertTrue(started.elapsedNow().inWholeMilliseconds < 5_000, "Optional-effects budget stalled")
            } finally { mainClock.autoAdvance = true }
            runOnIdle { showButtons.value = false }
            waitForIdle()
            assertEquals(100, helpers.size)
            assertTrue(helpers.all { it.isDisposed && !it.hasAttemptedShader && it.ownedDrawingShader == null })
        }
    }

    @Test
    fun reducedTransparencyUsesOpaqueThemedSurfacesAndNeverSamplesTheBackdrop() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            val textColors = mutableMapOf<String, Color>()
            setContent {
                val forbiddenBackdrop = rememberBackdrop(rememberLayerBackdrop()) { _ ->
                    error("Opaque controls must not sample the supplied backdrop")
                }
                Column {
                    for (dark in listOf(false, true)) {
                        val surface = if (dark) Color.Black else Color.White
                        val scheme = if (dark) darkColorScheme(surface = surface) else lightColorScheme(surface = surface)
                        MaterialTheme(colorScheme = scheme) {
                            CompositionLocalProvider(
                                LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(
                                    reducedMotion = dark,
                                    reducedTransparency = true,
                                ),
                                LocalBackdrop provides forbiddenBackdrop,
                            ) {
                                Row(Modifier.background(if (dark) Color.Cyan else Color.Magenta)) {
                                    // Deliberately supply unreadable text to exercise contrast correction.
                                    LiquidGlassButton(
                                        {},
                                        Modifier.size(64.dp, 48.dp).testTag("solid-$dark"),
                                        colors = LiquidGlassButtonDefaults.filledButtonColors(contentColor = surface),
                                    ) {
                                        val textColor = LocalContentColor.current
                                        SideEffect { textColors["solid-$dark"] = textColor }
                                    }
                                    LiquidGlassSlider(0.5f, {}, Modifier.size(120.dp, 48.dp))
                                    LiquidGlassSwitch(dark, {})
                                }
                            }
                        }
                    }
                }
            }
            assertEquals(Color.White, captureOwnedCenterColor("solid-false"))
            assertEquals(Color.Black, captureOwnedCenterColor("solid-true"))
            assertEquals(Color.Black, textColors["solid-false"])
            assertEquals(Color.White, textColors["solid-true"])
            for ((tag, surface) in listOf("solid-false" to Color.White, "solid-true" to Color.Black)) {
                val foreground = assertNotNull(textColors[tag])
                val a = foreground.luminance(); val b = surface.luminance()
                assertEquals(1f, foreground.alpha)
                assertTrue((maxOf(a, b) + .05f) / (minOf(a, b) + .05f) >= 4.5f)
            }
        }
    }

    @Test
    fun realHighlightUsesShaderOnlyInNormalModeAndSnapsWithoutMotion() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            val currentPolicy = mutableStateOf(LiquidGlassEffectsPolicy())
            lateinit var highlight: InteractiveHighlight
            setContent {
                CompositionLocalProvider(LocalLiquidGlassEffectsPolicy provides currentPolicy.value) {
                    val policy = LocalLiquidGlassEffectsPolicy.current
                    val scope = rememberCoroutineScope()
                    val current = remember(scope, policy) { InteractiveHighlight(scope, { _, offset -> offset }, policy) }
                    SideEffect { highlight = current }
                    DisposableEffect(current) { onDispose { current.dispose() } }
                    Box(
                        Modifier.size(80.dp).background(Color.Red)
                            .then(current.gestureModifier).then(current.modifier).testTag("highlight"),
                    )
                }
            }

            val policies = listOf(
                LiquidGlassEffectsPolicy(),
                LiquidGlassEffectsPolicy(reducedMotion = true),
                LiquidGlassEffectsPolicy(reducedTransparency = true),
                LiquidGlassEffectsPolicy(reducedMotion = true, reducedTransparency = true),
            )
            var previous: InteractiveHighlight? = null
            var verifyPreviousShaderClosed: (() -> Unit)? = null
            for (policy in policies) {
                runOnIdle { currentPolicy.value = policy }
                waitForIdle()
                previous?.let {
                    assertNotSame(it, highlight)
                    assertTrue(it.isDisposed)
                    assertNull(it.ownedDrawingShader)
                }
                verifyPreviousShaderClosed?.invoke()
                val current = highlight
                assertFalse(current.hasAttemptedShader)
                onNodeWithTag("highlight").performTouchInput { down(center); moveBy(Offset(10f, 0f)) }
                val pressedColor = captureOwnedCenterColor("highlight")
                runOnIdle {
                    assertTrue(current.pressProgress > .9f)
                    if (policy.reducedMotion) {
                        assertEquals(1f, current.pressProgress)
                        assertEquals(Offset.Zero, current.offset)
                        assertTrue(current.animationScope.coroutineContext[Job]!!.children.none { it.isActive })
                    } else {
                        assertTrue(current.offset.x > 0f)
                    }
                }
                assertTrue(pressedColor.green > .05f)
                val builder = current.ownedDrawingShader?.asSkikoRuntimeShader()
                if (policy == LiquidGlassEffectsPolicy()) {
                    assertFalse(assertNotNull(builder).isClosed)
                    assertTrue(current.hasAttemptedShader)
                } else {
                    assertNull(builder)
                    assertFalse(current.hasAttemptedShader)
                }
                onNodeWithTag("highlight").performTouchInput { up() }
                waitForIdle()
                assertEquals(0f, current.pressProgress, .001f)
                verifyPreviousShaderClosed = builder?.let { { assertTrue(it.isClosed) } }
                previous = current
            }
            runOnIdle { currentPolicy.value = policies.first() }
            waitForIdle()
            assertTrue(assertNotNull(previous).isDisposed)
        }
    }

    @Test
    fun reducedMotionButtonKeepsGeometryStillAndRespondsToPress() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            lateinit var helper: InteractiveHighlight
            var clicks = 0
            setContent {
                CompositionLocalProvider(
                    LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(reducedMotion = true),
                    LocalInteractiveHighlightConstructionObserver provides { helper = it },
                ) {
                    LiquidGlassButton(
                        { clicks++ },
                        Modifier.size(100.dp, 48.dp).testTag("button"),
                        colors = LiquidGlassButtonDefaults.filledButtonColors(surfaceColor = Color.Red),
                    ) {}
                }
            }
            val button = onNodeWithTag("button")
            val idle = captureOwnedCenterColor("button")
            button.performTouchInput { down(center) }
            val pressed = captureOwnedCenterColor("button")
            runOnIdle {
                assertEquals(0f, helper.pressProgress)
                assertEquals(Offset.Zero, helper.offset)
                assertFalse(helper.hasAttemptedShader)
            }
            assertTrue(pressed.green > idle.green)
            button.performTouchInput { up() }
            waitForIdle()
            assertEquals(1, clicks)
            assertEquals(idle, captureOwnedCenterColor("button"))
        }
    }

    @Test
    fun reducedTransparencySwitchAndSliderThumbsAvoidStarkBlackOutlines() {
        requireUiDragShaderApplication()
        runUiDragShaderTest {
            val cardColor = Color(0xFFF0F0F6)
            val pageColor = Color(0xFFFBFBFF)
            setContent {
                MaterialTheme(colorScheme = lightColorScheme(surface = pageColor)) {
                    CompositionLocalProvider(
                        LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(reducedTransparency = true),
                    ) {
                        Column(Modifier.background(cardColor)) {
                            AdaptiveSwitch(
                                checked = false,
                                onCheckedChange = {},
                                enabled = true,
                                modifier = Modifier.testTag("switch-enabled"),
                            )
                            AdaptiveSwitch(
                                checked = false,
                                onCheckedChange = {},
                                enabled = false,
                                modifier = Modifier.testTag("switch-disabled-off"),
                            )
                            AdaptiveSwitch(
                                checked = true,
                                onCheckedChange = {},
                                enabled = false,
                                modifier = Modifier.testTag("switch-disabled-on"),
                            )
                            LiquidGlassSlider(
                                value = 0.5f,
                                onValueChange = {},
                                enabled = false,
                                modifier = Modifier.size(140.dp, 48.dp).testTag("slider-disabled"),
                            )
                            Box(Modifier.background(pageColor).size(140.dp, 64.dp), contentAlignment = Alignment.Center) {
                                LiquidGlassButton(
                                    onClick = {},
                                    modifier = Modifier.size(100.dp, 44.dp).testTag("glass-button-enabled"),
                                ) {}
                            }
                        }
                    }
                }
            }
            waitForIdle()
            for (tag in listOf("switch-enabled", "switch-disabled-off", "switch-disabled-on", "slider-disabled")) {
                val screenshot = onNodeWithTag(tag).captureToImage()
                val darkestLuminance = try {
                    val pixels = screenshot.toPixelMap()
                    var minLum = 1f
                    for (y in 0 until pixels.height) {
                        for (x in 0 until pixels.width) {
                            val l = pixels[x, y].luminance()
                            if (l < minLum) minLum = l
                        }
                    }
                    minLum
                } finally {
                    screenshot.asSkiaBitmap().close()
                }
                assertTrue(
                    darkestLuminance > 0.25f,
                    "Reduced-transparency $tag must not paint a stark black thumb border (min luminance=$darkestLuminance)",
                )
            }
            // Right-side track pixel on a Light surfaceContainer card (#F0F0F6) must remain
            // clearly visible when disabled-off yet strictly softer than enabled-off.
            fun sampleRightTrackLuminance(tag: String): Float {
                val image = onNodeWithTag(tag).captureToImage()
                return try {
                    val map = image.toPixelMap()
                    map[(map.width * 0.80f).toInt(), map.height / 2].luminance()
                } finally {
                    image.asSkiaBitmap().close()
                }
            }
            val cardLum = cardColor.luminance()
            val enabledTrackLum = sampleRightTrackLuminance("switch-enabled")
            val disabledTrackLum = sampleRightTrackLuminance("switch-disabled-off")
            assertTrue(
                disabledTrackLum < cardLum - 0.08f,
                "Disabled-off switch track must stay visibly darker than Light surfaceContainer card " +
                    "(trackLum=$disabledTrackLum, cardLum=$cardLum)",
            )
            assertTrue(
                disabledTrackLum > enabledTrackLum + 0.02f,
                "Disabled-off switch track must stay softer/lighter than enabled-off track " +
                    "(disabledLum=$disabledTrackLum, enabledLum=$enabledTrackLum)",
            )
            // Default enabled LiquidGlassButton on Light surface must keep its center surface
            // fill while rendering a visible subtle hairline edge so it never vanishes.
            val buttonImage = onNodeWithTag("glass-button-enabled").captureToImage()
            try {
                val map = buttonImage.toPixelMap()
                val centerLum = map[map.width / 2, map.height / 2].luminance()
                var minBorderLum = 1f
                for (y in 0 until map.height) {
                    val lum = map[map.width / 2, y].luminance()
                    if (lum < minBorderLum) minBorderLum = lum
                }
                assertTrue(
                    minBorderLum < centerLum - 0.05f,
                    "Reduced-transparency default LiquidGlassButton must render a visible capsule edge " +
                        "(centerLum=$centerLum, minBorderLum=$minBorderLum)",
                )
            } finally {
                buttonImage.asSkiaBitmap().close()
            }
        }
    }
}
