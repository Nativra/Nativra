package io.github.nativra.sample.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.nativra.sample.isLiquidGlassAvailable
import io.github.nativra.ui.ExperimentalNativraUiApi
import io.github.nativra.ui.button.LiquidGlassButton
import io.github.nativra.ui.button.LiquidGlassButtonDefaults
import io.github.nativra.ui.slider.LiquidGlassSlider
import io.github.nativra.ui.toggle.LiquidGlassSwitch
import io.github.nativra.ui.utils.LocalBackdrop
import io.github.nativra.ui.utils.rememberLiquidGlassEffectsPolicy

@OptIn(ExperimentalNativraUiApi::class)
@Composable
actual fun LiquidGlassShowcaseContent() {
    if (!isLiquidGlassAvailable) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().testTag("liquidglass.fallback"),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Liquid Glass requires iOS 26 or newer", style = MaterialTheme.typography.titleSmall)
                Text(
                    "AdaptiveButton, AdaptiveSwitch and AdaptiveSlider provide the Cupertino fallback on this runtime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    var clicks by remember { mutableIntStateOf(0) }
    var lastButtonAction by remember { mutableStateOf("Tap any glass button") }
    var checked by remember { mutableStateOf(true) }
    var slider by remember { mutableFloatStateOf(0.45f) }
    val policy = rememberLiquidGlassEffectsPolicy()
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cardBackdrop = if (!policy.reducedTransparency) rememberLayerBackdrop() else null
    val cardGradient = if (isDarkSurface) {
        Brush.linearGradient(listOf(Color(0xFF1F2B4D), Color(0xFF2B2246), Color(0xFF183642)))
    } else {
        Brush.linearGradient(listOf(Color(0xFFDCEBFF), Color(0xFFEDE2FF), Color(0xFFD9F4F0)))
    }

    Column(Modifier.fillMaxWidth().testTag("liquidglass.content")) {
        Text("LiquidGlassButton", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            text = lastButtonAction,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        // Live backdrop sibling behind the glass buttons so optical vibrancy/blur/lens
        // refraction renders over real colorful content without self-recursion.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp)),
        ) {
            val bgModifier = Modifier
                .matchParentSize()
                .background(cardGradient)
                .let { base -> if (cardBackdrop != null) base.layerBackdrop(cardBackdrop) else base }
            Box(modifier = bgModifier)
            CompositionLocalProvider(LocalBackdrop provides (cardBackdrop ?: LocalBackdrop.current)) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LiquidGlassButton(onClick = {
                        clicks++
                        lastButtonAction = "Glass click ($clicks)"
                    }) { Text("Glass click $clicks") }
                    LiquidGlassButton(
                        onClick = { lastButtonAction = "Glass bordered tapped" },
                        colors = LiquidGlassButtonDefaults.borderedButtonColors(),
                    ) { Text("Glass bordered") }
                    LiquidGlassButton(
                        onClick = { lastButtonAction = "Glass plain tapped" },
                        colors = LiquidGlassButtonDefaults.plainButtonColors(),
                    ) { Text("Glass plain") }
                    LiquidGlassButton(onClick = {}, enabled = false) { Text("Glass disabled") }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text("LiquidGlassSwitch", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LiquidGlassSwitch(checked = checked, onCheckedChange = { checked = it })
            LiquidGlassSwitch(checked = true, onCheckedChange = {}, enabled = false)
            LiquidGlassSwitch(checked = false, onCheckedChange = {}, enabled = false)
        }
        Text("Glass switch: $checked (enabled + disabled on/off)", style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(20.dp))
        Text("LiquidGlassSlider", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        LiquidGlassSlider(value = slider, onValueChange = { slider = it }, modifier = Modifier.fillMaxWidth())
        Text("Glass slider: ${(slider * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        LiquidGlassSlider(value = 0.3f, onValueChange = {}, enabled = false, modifier = Modifier.fillMaxWidth())
    }
}
