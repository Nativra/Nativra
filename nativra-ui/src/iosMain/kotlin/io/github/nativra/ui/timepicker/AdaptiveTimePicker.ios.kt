// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.timepicker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.platform.LocalLayoutDirection
import io.github.nativra.core.InternalNativraApi
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.surfaceColorAtElevation
import io.github.nativra.ui.utils.toUIColor
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIDatePicker

@OptIn(ExperimentalMaterial3Api::class, ExperimentalForeignApi::class, InternalNativraApi::class,
    ExperimentalComposeUiApi::class
)
@Composable
actual fun AdaptiveTimePicker(
    state: AdaptiveTimePickerState,
    modifier: Modifier,
    colors: TimePickerColors,
    layoutType: TimePickerLayoutType,
) {
    val datePicker = remember(state, state.is24hour) {
        UIDatePicker()
    }
    val datePickerManager = remember(state, datePicker) {
        TimePickerManager(
            datePicker = datePicker,
            initialMinute = state.minute,
            initialHour = state.hour,
            is24Hour = state.is24hour,
            onHourChanged = { hour ->
                state.hourState = hour
            },
            onMinuteChanged = { minute ->
                state.minuteState = minute
            }
        )
    }

    val layoutDirection = LocalLayoutDirection.current

    DisposableEffect(datePickerManager) {
        onDispose { datePickerManager.dispose() }
    }

    val absoluteElevation = LocalAbsoluteTonalElevation.current
    val isDarkTheme = isDark(MaterialTheme.colorScheme.surface)
    val defaultContainerColor = TimePickerDefaults.colors().containerColor
    val effectiveContainerColor = if (colors.containerColor == defaultContainerColor) {
        androidx.compose.ui.graphics.Color.Transparent
    } else {
        colors.containerColor
    }

    val containerColorAtElevation = if (effectiveContainerColor.alpha <= 0.01f) {
        effectiveContainerColor
    } else {
        surfaceColorAtElevation(
            color = effectiveContainerColor,
            elevation = absoluteElevation,
        )
    }

    LaunchedEffect(datePicker, layoutDirection) {
        datePicker.applyLayoutDirection(layoutDirection)
    }

    LaunchedEffect(datePickerManager, state.hour, state.minute) {
        datePickerManager.setTime(state.hour, state.minute)
    }

    LaunchedEffect(datePicker, colors, containerColorAtElevation, isDarkTheme) {
        val dark = if (containerColorAtElevation.alpha > 0.01f) {
            !isDark(colors.timeSelectorUnselectedContentColor)
        } else {
            isDarkTheme
        }
        datePicker.opaque = false
        datePicker.applyTheme(dark = dark)
        datePicker.tintColor = colors.timeSelectorSelectedContainerColor.toUIColor()
        datePicker.backgroundColor = containerColorAtElevation.toUIColor()
    }

    key(datePickerManager) {
        UIKitView(
            factory = {
                datePicker
            },
            onRelease = { datePickerManager.dispose() },
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                placedAsOverlay = true,
            ),
            modifier = modifier
                .then(
                    if (containerColorAtElevation.alpha > 0.01f) Modifier.background(containerColorAtElevation)
                    else Modifier
                )
                .then(
                    if (datePickerManager.datePickerWidth.value > 0f)
                        Modifier.width(datePickerManager.datePickerWidth.value.dp)
                    else
                        Modifier
                )
                .then(
                    if (datePickerManager.datePickerHeight.value > 0f)
                        Modifier.height(datePickerManager.datePickerHeight.value.dp)
                    else
                        Modifier
                )
        )
    }
}
