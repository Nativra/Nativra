package io.github.nativra.ui.datepicker

import androidx.compose.foundation.layout.size
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import io.github.nativra.core.InternalNativraApi

@OptIn(ExperimentalMaterial3Api::class, InternalNativraApi::class, ExperimentalComposeUiApi::class)
@Composable
actual fun AdaptiveCompactDatePicker(
    state: AdaptiveDatePickerState,
    modifier: Modifier,
    enabled: Boolean,
    dateFormatter: DatePickerFormatter,
    colors: DatePickerColors,
    materialPlaceholder: String,
    materialConfirmText: String,
    materialDismissText: String,
    materialTitle: (@Composable () -> Unit)?,
    materialHeadline: (@Composable () -> Unit)?,
) {
    val datePickerManager = rememberDatePickerManager(
        state = state,
        presentation = IosDatePickerPresentation.Compact,
    )

    DisposableEffect(datePickerManager) {
        onDispose { datePickerManager.dispose() }
    }

    // Default Material 3 DatePickerDefaults.colors().containerColor is opaque surfaceContainerHigh,
    // which paints a sharp-cornered gray rectangle behind the rounded native UIDatePicker pill.
    // Use Color.Transparent by default while preserving any explicit caller containerColor override.
    val defaultContainerColor = DatePickerDefaults.colors().containerColor
    val effectiveContainerColor = if (colors.containerColor == defaultContainerColor) {
        Color.Transparent
    } else {
        colors.containerColor
    }

    SyncNativeDatePicker(
        state = state,
        manager = datePickerManager,
        colors = colors,
        enabled = enabled,
        overrideContainerColor = effectiveContainerColor,
    )

    key(datePickerManager) {
        UIKitView(
            factory = {
                datePickerManager.view
            },
            onRelease = { datePickerManager.dispose() },
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                placedAsOverlay = true,
            ),
            modifier = modifier.size(datePickerManager.viewSize),
        )
    }
}
