// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.toggle

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.isIOS26OrAbove

@Composable
actual fun AdaptiveSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier,
    thumbContent: (@Composable () -> Unit)?,
    enabled: Boolean,
    colors: SwitchColors,
    interactionSource: MutableInteractionSource,
) {
    // Diff each slot against Material 3's default SwitchColors so callers using the default
    // parameter get authentic iOS white thumbs and translucent neutral borderless tracks,
    // while any explicit custom color override (e.g. checkedTrackColor) is still honored.
    val materialDefaults = SwitchDefaults.colors()
    val surfaceColor = MaterialTheme.colorScheme.surface
    val dark = isDark(surfaceColor)
    val ios26 = isIOS26OrAbove()
    val iosCheckedTrack = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
    val iosUncheckedTrack = if (dark) Color(0x52787880) else Color(0x29787880)
    // Opaque dimmed capsule for disabled switches: avoids track bleed-through while clearly
    // conveying non-interactivity in both Light and Dark Mode.
    val iosDisabledThumb = Color.White.copy(alpha = 0.65f)
        .compositeOver(if (dark) surfaceColor else Color(0xFFE5E5EA))

    fun resolve(actual: Color, materialDefault: Color, iosDefault: Color): Color =
        if (actual == materialDefault) iosDefault else actual

    val checkedTrack = resolve(colors.checkedTrackColor, materialDefaults.checkedTrackColor, iosCheckedTrack)
    val uncheckedTrack = resolve(colors.uncheckedTrackColor, materialDefaults.uncheckedTrackColor, iosUncheckedTrack)
    val checkedThumb = resolve(colors.checkedThumbColor, materialDefaults.checkedThumbColor, Color.White)
    val uncheckedThumb = resolve(colors.uncheckedThumbColor, materialDefaults.uncheckedThumbColor, Color.White)
    val checkedBorder = resolve(colors.checkedBorderColor, materialDefaults.checkedBorderColor, Color.Transparent)
    val uncheckedBorder = resolve(
        colors.uncheckedBorderColor,
        materialDefaults.uncheckedBorderColor,
        if (ios26) Color(0x33FFFFFF) else Color.Transparent,
    )
    val disabledCheckedTrack = resolve(
        colors.disabledCheckedTrackColor,
        materialDefaults.disabledCheckedTrackColor,
        checkedTrack.copy(alpha = checkedTrack.alpha * 0.42f),
    )
    val disabledUncheckedTrack = resolve(
        colors.disabledUncheckedTrackColor,
        materialDefaults.disabledUncheckedTrackColor,
        uncheckedTrack.copy(alpha = uncheckedTrack.alpha * 0.62f),
    )
    val disabledCheckedThumb = resolve(
        colors.disabledCheckedThumbColor,
        materialDefaults.disabledCheckedThumbColor,
        if (checkedThumb == Color.White) iosDisabledThumb else checkedThumb.copy(alpha = checkedThumb.alpha * 0.55f),
    )
    val disabledUncheckedThumb = resolve(
        colors.disabledUncheckedThumbColor,
        materialDefaults.disabledUncheckedThumbColor,
        if (uncheckedThumb == Color.White) iosDisabledThumb else uncheckedThumb.copy(alpha = uncheckedThumb.alpha * 0.55f),
    )
    val disabledCheckedBorder = resolve(
        colors.disabledCheckedBorderColor,
        materialDefaults.disabledCheckedBorderColor,
        Color.Transparent,
    )
    val disabledUncheckedBorder = resolve(
        colors.disabledUncheckedBorderColor,
        materialDefaults.disabledUncheckedBorderColor,
        Color.Transparent,
    )
    // Resolve icon colors against Material 3 defaults so default thumbContent glyphs remain
    // legible on iOS white/dimmed thumbs while still honoring explicit caller icon overrides.
    val iosCheckedIcon = if (dark) Color(0xFF1C1C1E) else iosCheckedTrack
    val iosUncheckedIcon = Color(0xFF636366)
    val checkedIcon = resolve(colors.checkedIconColor, materialDefaults.checkedIconColor, iosCheckedIcon)
    val uncheckedIcon = resolve(colors.uncheckedIconColor, materialDefaults.uncheckedIconColor, iosUncheckedIcon)
    val disabledCheckedIcon = resolve(
        colors.disabledCheckedIconColor,
        materialDefaults.disabledCheckedIconColor,
        iosCheckedIcon.copy(alpha = 0.45f),
    )
    val disabledUncheckedIcon = resolve(
        colors.disabledUncheckedIconColor,
        materialDefaults.disabledUncheckedIconColor,
        iosUncheckedIcon.copy(alpha = 0.45f),
    )

    if (ios26) {
        LiquidGlassSwitchImpl(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            thumbContent = thumbContent?.let { content ->
                {
                    val iconColor = if (enabled) {
                        if (checked) checkedIcon else uncheckedIcon
                    } else {
                        if (checked) disabledCheckedIcon else disabledUncheckedIcon
                    }
                    CompositionLocalProvider(LocalContentColor provides iconColor) { content() }
                }
            },
            enabled = enabled,
            colors = LiquidGlassSwitchDefaults.colors(
                checkedTrackColor = checkedTrack,
                uncheckedTrackColor = uncheckedTrack,
                checkedThumbColor = checkedThumb,
                uncheckedThumbColor = uncheckedThumb,
                checkedTrackBorderColor = checkedBorder,
                uncheckedTrackBorderColor = uncheckedBorder,
                disabledCheckedTrackColor = disabledCheckedTrack,
                disabledUncheckedTrackColor = disabledUncheckedTrack,
                disabledCheckedThumbColor = disabledCheckedThumb,
                disabledUncheckedThumbColor = disabledUncheckedThumb,
            ),
            interactionSource = interactionSource,
            disabledCheckedTrackBorderColor = disabledCheckedBorder,
            disabledUncheckedTrackBorderColor = disabledUncheckedBorder,
        )
    } else {
        CupertinoSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            thumbContent = thumbContent,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = checkedThumb,
                checkedTrackColor = checkedTrack,
                checkedBorderColor = checkedBorder,
                checkedIconColor = checkedIcon,
                uncheckedThumbColor = uncheckedThumb,
                uncheckedTrackColor = uncheckedTrack,
                uncheckedBorderColor = uncheckedBorder,
                uncheckedIconColor = uncheckedIcon,
                disabledCheckedThumbColor = disabledCheckedThumb,
                disabledCheckedTrackColor = disabledCheckedTrack,
                disabledCheckedBorderColor = disabledCheckedBorder,
                disabledCheckedIconColor = disabledCheckedIcon,
                disabledUncheckedThumbColor = disabledUncheckedThumb,
                disabledUncheckedTrackColor = disabledUncheckedTrack,
                disabledUncheckedBorderColor = disabledUncheckedBorder,
                disabledUncheckedIconColor = disabledUncheckedIcon,
            ),
            interactionSource = interactionSource,
        )
    }
}
