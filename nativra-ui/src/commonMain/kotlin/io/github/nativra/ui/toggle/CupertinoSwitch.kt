// Modified for Nativra (2026-11-04): current custom-thumb icon color parity.
package io.github.nativra.ui.toggle

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

@Composable
fun CupertinoSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: @Composable() (() -> Unit)? = null,
    colors: SwitchColors = SwitchDefaults.colors(),
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() }
) {
    val isPressed by interactionSource.collectIsPressedAsState()

    val animatedAspectRatio by animateFloatAsState(if (isPressed && enabled && onCheckedChange != null) 1.25f else 1f)
    val animatedBackground by animateColorAsState(colors.trackColor(enabled, checked))
    val animatedAlignment by animateFloatAsState(if (checked) 1f else -1f)
    val borderColor = if (enabled) {
        if (checked) colors.checkedBorderColor else colors.uncheckedBorderColor
    } else {
        if (checked) colors.disabledCheckedBorderColor else colors.disabledUncheckedBorderColor
    }

    val toggleModifier = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            onValueChange = onCheckedChange,
            enabled = enabled,
            role = Role.Switch,
            interactionSource = interactionSource,
            indication = null,
        )
    } else {
        Modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
            if (!enabled) disabled()
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(toggleModifier)
            .sizeIn(minWidth = 51.dp, minHeight = 44.dp),
    ) {
        Column(
            Modifier
                .requiredSize(51.dp, 31.dp)
                .clip(CircleShape)
                .background(animatedBackground)
                .then(
                    if (borderColor.alpha > 0f) Modifier.border(1.dp, borderColor, CircleShape)
                    else Modifier
                )
                .padding(2.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(animatedAspectRatio)
                    .align(BiasAlignment.Horizontal(animatedAlignment))
                    .shadow(elevation = if (enabled) 2.dp else 0.dp, shape = CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(colors.thumbColor(enabled, checked)),
            ) {
                if (thumbContent != null) {
                    val iconColor = if (enabled) {
                        if (checked) colors.checkedIconColor else colors.uncheckedIconColor
                    } else {
                        if (checked) colors.disabledCheckedIconColor else colors.disabledUncheckedIconColor
                    }
                    CompositionLocalProvider(LocalContentColor provides iconColor) { thumbContent() }
                }
            }
        }
    }
}

@Stable
internal fun SwitchColors.trackColor(enabled: Boolean, checked: Boolean): Color =
    if (enabled) {
        if (checked) checkedTrackColor else uncheckedTrackColor
    } else {
        if (checked) disabledCheckedTrackColor else disabledUncheckedTrackColor
    }

@Stable
internal fun SwitchColors.thumbColor(enabled: Boolean, checked: Boolean): Color =
    if (enabled) {
        if (checked) checkedThumbColor else uncheckedThumbColor
    } else {
        if (checked) disabledCheckedThumbColor else disabledUncheckedThumbColor
    }
