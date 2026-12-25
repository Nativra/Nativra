// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.datepicker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import io.github.nativra.core.InternalNativraApi
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.surfaceColorAtElevation
import kotlinx.cinterop.ExperimentalForeignApi

@OptIn(
    ExperimentalForeignApi::class, ExperimentalMaterial3Api::class, InternalNativraApi::class,
    ExperimentalComposeUiApi::class,
)
@Composable
actual fun AdaptiveDatePicker(
    state: AdaptiveDatePickerState,
    modifier: Modifier,
    dateFormatter: DatePickerFormatter,
    title: @Composable (() -> Unit)?,
    headline: @Composable (() -> Unit)?,
    showModeToggle: Boolean,
    colors: DatePickerColors
) {
    val presentation = when (state.initialUIKitDisplayMode) {
        UIKitDisplayMode.Picker -> IosDatePickerPresentation.Inline
        else -> IosDatePickerPresentation.Wheels
    }
    val datePickerManager = rememberDatePickerManager(
        state = state,
        presentation = presentation,
    )

    DisposableEffect(datePickerManager) {
        onDispose { datePickerManager.dispose() }
    }

    SyncNativeDatePicker(
        state = state,
        manager = datePickerManager,
        colors = colors,
        enabled = true,
    )

    Box(
        modifier = modifier
    ) {
        key(datePickerManager) {
            UIKitView(
                factory = {
                    datePickerManager.view
                },
                onRelease = { datePickerManager.dispose() },
                properties = UIKitInteropProperties(
                    // Inline calendar uses taps/horizontal month paging; Cooperative lets enclosing
                    // Compose verticalScroll containers scroll smoothly past the calendar instead of
                    // trapping vertical drags. Keep NonCooperative for Wheels drum dragging.
                    interactionMode = if (presentation == IosDatePickerPresentation.Inline) {
                        UIKitInteropInteractionMode.Cooperative()
                    } else {
                        UIKitInteropInteractionMode.NonCooperative
                    },
                    placedAsOverlay = true,
                ),
                modifier = Modifier
                    .then(if (colors.containerColor.alpha > 0f) Modifier.background(colors.containerColor) else Modifier)
                    .fillMaxWidth()
                    .then(
                        if (datePickerManager.aspectRatio.isFinite() && datePickerManager.aspectRatio > 0f)
                            Modifier
                                .aspectRatio(datePickerManager.aspectRatio)
                        else
                            Modifier
                    )
            )
        }
    }
}

/** Creates the native picker for [state] and recreates it if a different state is passed. */
@OptIn(ExperimentalMaterial3Api::class, InternalNativraApi::class)
@Composable
internal fun rememberDatePickerManager(
    state: AdaptiveDatePickerState,
    presentation: IosDatePickerPresentation,
): DatePickerManager = remember(state, presentation) {
    DatePickerManager(
        initialSelectedDateMillis = state.selectedDateMillis,
        initialDisplayedMonthMillis = state.displayedMonthMillis,
        onDisplayedMonthChanged = { state.displayedMonthMillis = it },
        presentation = presentation,
        onSelectionChanged = { dateMillis ->
            state.selectedDateMillis = dateMillis
        },
        isDaySelectable = { dateMillis ->
            state.isDaySelectable(dateMillis)
        },
        resolveSelection = { pickedMillis ->
            resolvePickedDay(pickedMillis, state.dateBounds, state.selectableDates)
                .takeIf { state.isDaySelectable(it) } ?: state.selectedDateMillis
        },
    )
}

/** Pushes [state], colors, layout direction and the enabled flag into the native picker. */
@OptIn(ExperimentalMaterial3Api::class, InternalNativraApi::class)
@Composable
internal fun SyncNativeDatePicker(
    state: AdaptiveDatePickerState,
    manager: DatePickerManager,
    colors: DatePickerColors,
    enabled: Boolean,
    overrideContainerColor: Color? = null,
) {
    val layoutDirection = LocalLayoutDirection.current
    val absoluteElevation = LocalAbsoluteTonalElevation.current
    val isDarkTheme = isDark(MaterialTheme.colorScheme.surface)
    val baseContainerColor = overrideContainerColor ?: colors.containerColor
    val containerColorAtElevation = if (baseContainerColor.alpha <= 0.01f) {
        baseContainerColor
    } else {
        surfaceColorAtElevation(
            color = baseContainerColor,
            elevation = absoluteElevation,
        )
    }

    LaunchedEffect(manager, layoutDirection) {
        manager.applyLayoutDirection(layoutDirection)
    }

    LaunchedEffect(manager, state.selectableDates) {
        val bounds = state.dateBounds
        manager.applyDateBounds(
            minDateMillis = bounds.minDateMillis,
            maxDateMillis = bounds.maxDateMillis,
        )
    }

    LaunchedEffect(manager, state.selectedDateMillis) {
        manager.setSelectedDate(state.selectedDateMillis)
    }

    LaunchedEffect(manager, state.displayedMonthMillis) {
        manager.setDisplayedMonth(state.displayedMonthMillis)
    }

    LaunchedEffect(manager, enabled) {
        manager.setEnabled(enabled)
    }

    LaunchedEffect(manager, colors, containerColorAtElevation, isDarkTheme) {
        manager.applyColors(
            containerColor = containerColorAtElevation,
            dayContentColor = colors.dayContentColor,
            selectedDayContainerColor = colors.selectedDayContainerColor,
            isDarkTheme = isDarkTheme,
        )
    }
}
