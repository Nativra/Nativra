// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.slider

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.isIOS26OrAbove

@Composable
actual fun AdaptiveSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChangeFinished: (() -> Unit)?,
    colors: SliderColors,
    interactionSource: MutableInteractionSource,
) {
    require(steps >= 0) { "steps should be >= 0" }
    // Diff each slot against Material 3's default SliderColors so default callers get a
    // crisp white iOS thumb and translucent neutral track, while explicit overrides (such
    // as activeTrackColor or custom thumbColor) are honored verbatim.
    val materialDefaults = SliderDefaults.colors()
    val surfaceColor = MaterialTheme.colorScheme.surface
    val dark = isDark(surfaceColor)
    val iosActiveTrack = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val iosInactiveTrack = if (dark) Color(0x52787880) else Color(0x33787878)
    val iosDisabledThumb = Color.White.copy(alpha = 0.65f)
        .compositeOver(if (dark) surfaceColor else Color(0xFFE5E5EA))

    fun resolve(actual: Color, materialDefault: Color, iosDefault: Color): Color =
        if (actual == materialDefault) iosDefault else actual

    val thumbColor = resolve(colors.thumbColor, materialDefaults.thumbColor, Color.White)
    val activeTrackColor = resolve(colors.activeTrackColor, materialDefaults.activeTrackColor, iosActiveTrack)
    val inactiveTrackColor = resolve(colors.inactiveTrackColor, materialDefaults.inactiveTrackColor, iosInactiveTrack)
    val disabledThumbColor = resolve(
        colors.disabledThumbColor,
        materialDefaults.disabledThumbColor,
        if (thumbColor == Color.White) iosDisabledThumb else thumbColor.copy(alpha = thumbColor.alpha * 0.55f),
    )
    val disabledActiveTrackColor = resolve(
        colors.disabledActiveTrackColor,
        materialDefaults.disabledActiveTrackColor,
        activeTrackColor.copy(alpha = activeTrackColor.alpha * 0.40f),
    )
    val disabledInactiveTrackColor = resolve(
        colors.disabledInactiveTrackColor,
        materialDefaults.disabledInactiveTrackColor,
        inactiveTrackColor.copy(alpha = inactiveTrackColor.alpha * 0.50f),
    )
    val activeTickColor = resolve(colors.activeTickColor, materialDefaults.activeTickColor, Color.White.copy(alpha = 0.75f))
    val inactiveTickColor = resolve(colors.inactiveTickColor, materialDefaults.inactiveTickColor, iosActiveTrack.copy(alpha = 0.45f))
    val disabledActiveTickColor = resolve(
        colors.disabledActiveTickColor,
        materialDefaults.disabledActiveTickColor,
        activeTickColor.copy(alpha = activeTickColor.alpha * 0.40f),
    )
    val disabledInactiveTickColor = resolve(
        colors.disabledInactiveTickColor,
        materialDefaults.disabledInactiveTickColor,
        inactiveTickColor.copy(alpha = inactiveTickColor.alpha * 0.40f),
    )

    if (isIOS26OrAbove()) {
        LiquidGlassSliderImpl(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            colors = LiquidGlassSliderDefaults.colors(
                thumbColor = if (enabled) thumbColor else disabledThumbColor,
                activeTrackColor = if (enabled) activeTrackColor else disabledActiveTrackColor,
                trackColor = if (enabled) inactiveTrackColor else disabledInactiveTrackColor,
            ),
            interactionSource = interactionSource,
            disabledAlpha = 1f, // The resolved disabled colors already encode their desired opacity.
            activeTickColor = if (enabled) activeTickColor else disabledActiveTickColor,
            inactiveTickColor = if (enabled) inactiveTickColor else disabledInactiveTickColor,
        )
    } else {
        CupertinoSlider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            colors = CupertinoSliderDefaults.colors(
                thumbColor = thumbColor,
                activeTrackColor = activeTrackColor,
                activeTickColor = activeTickColor,
                inactiveTrackColor = inactiveTrackColor,
                inactiveTickColor = inactiveTickColor,
                disabledThumbColor = disabledThumbColor,
                disabledActiveTrackColor = disabledActiveTrackColor,
                disabledActiveTickColor = disabledActiveTickColor,
                disabledInactiveTrackColor = disabledInactiveTrackColor,
                disabledInactiveTickColor = disabledInactiveTickColor,
            ),
            interactionSource = interactionSource,
        )
    }
}
