@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    io.github.nativra.ui.ExperimentalNativraUiApi::class,
    androidx.compose.ui.test.ExperimentalTestApi::class,
)

package io.github.nativra.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.nativra.ui.button.LiquidGlassButton
import io.github.nativra.ui.internal.runApplicationUiTest
import io.github.nativra.ui.internal.waitForNative
import io.github.nativra.ui.slider.LiquidGlassSlider
import io.github.nativra.ui.toggle.LiquidGlassSwitch
import io.github.nativra.ui.utils.LiquidGlassEffectsPolicy
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.LocalLiquidGlassEffectsPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class AdaptiveScaffoldBackdropTest {
    @Test
    fun normalModeProvidesAttachedTwoTierBackdropsAcrossLightAndDark() = runApplicationUiTest {
        val dark = mutableStateOf(false)
        val reducedTransparency = mutableStateOf(false)
        var bodyBackdrop: Backdrop? = null
        var fabBackdrop: Backdrop? = null
        var contentToken: Any? = null
        val zeroInsets = WindowInsets(0, 0, 0, 0)

        setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(
                    LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(
                        reducedMotion = false,
                        reducedTransparency = reducedTransparency.value,
                    ),
                ) {
                    AdaptiveScaffold(
                        modifier = Modifier.fillMaxSize(),
                        contentWindowInsets = zeroInsets,
                        floatingActionButton = {
                            val current = LocalBackdrop.current
                            SideEffect { fabBackdrop = current }
                            LiquidGlassButton(onClick = {}) { Text("FAB") }
                        },
                    ) { padding ->
                        val token = remember { Any() }
                        val current = LocalBackdrop.current
                        SideEffect {
                            contentToken = token
                            bodyBackdrop = current
                        }
                        Column(Modifier.padding(padding)) {
                            LiquidGlassButton(onClick = {}) { Text("Body") }
                            LiquidGlassSwitch(checked = true, onCheckedChange = {})
                            LiquidGlassSlider(value = 0.5f, onValueChange = {})
                        }
                    }
                }
            }
        }

        waitForNative {
            bodyBackdrop is LayerBackdrop && fabBackdrop is LayerBackdrop && contentToken != null
        }

        val initialToken = runOnIdle {
            val body = assertIs<LayerBackdrop>(bodyBackdrop)
            val fab = assertIs<LayerBackdrop>(fabBackdrop)
            assertNotSame(body, fab, "Body and overlay slots must use distinct non-recursive LayerBackdrops")
            dark.value = true
            assertNotNull(contentToken)
        }
        waitForIdle()
        waitForNative {
            bodyBackdrop is LayerBackdrop && fabBackdrop is LayerBackdrop
        }
        runOnIdle {
            val body = assertIs<LayerBackdrop>(bodyBackdrop)
            val fab = assertIs<LayerBackdrop>(fabBackdrop)
            assertNotSame(body, fab)
            assertSame(initialToken, contentToken, "Theme toggle must preserve content remembered state")
            reducedTransparency.value = true
        }
        waitForIdle()
        runOnIdle {
            assertNull(bodyBackdrop, "Reduced transparency must suspend scaffold LayerBackdrop")
            assertNull(fabBackdrop, "Reduced transparency must suspend overlay LayerBackdrop")
            assertSame(initialToken, contentToken, "Reduce Transparency toggle must preserve content remembered state")
        }
    }

    @Test
    fun reducedTransparencyAndCallerBackdropPassThroughWithoutSampling() = runApplicationUiTest {
        var samplerCalls = 0
        var observedBody: Backdrop? = null
        var observedFab: Backdrop? = null
        lateinit var supplied: Backdrop
        val zeroInsets = WindowInsets(0, 0, 0, 0)

        setContent {
            val layer = rememberLayerBackdrop()
            val forbidden = rememberBackdrop(layer) { _ ->
                samplerCalls++
                error("Reduced transparency must never sample backdrop")
            }
            supplied = forbidden
            MaterialTheme(colorScheme = lightColorScheme(surface = Color.White)) {
                CompositionLocalProvider(
                    LocalLiquidGlassEffectsPolicy provides LiquidGlassEffectsPolicy(reducedTransparency = true),
                    LocalBackdrop provides forbidden,
                ) {
                    AdaptiveScaffold(
                        modifier = Modifier.fillMaxSize(),
                        contentWindowInsets = zeroInsets,
                        floatingActionButton = {
                            val current = LocalBackdrop.current
                            SideEffect { observedFab = current }
                            LiquidGlassButton(onClick = {}) { Text("FAB") }
                        },
                    ) { padding ->
                        val current = LocalBackdrop.current
                        SideEffect { observedBody = current }
                        Column(Modifier.padding(padding)) {
                            LiquidGlassButton(onClick = {}) { Text("Body") }
                        }
                    }
                }
            }
        }

        waitForIdle()
        runOnIdle {
            assertSame(supplied, observedBody)
            assertSame(supplied, observedFab)
            assertEquals(0, samplerCalls)
        }
    }
}
