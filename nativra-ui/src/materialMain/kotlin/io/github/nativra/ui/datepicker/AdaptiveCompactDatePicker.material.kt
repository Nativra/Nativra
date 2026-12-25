// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.datepicker

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

@OptIn(ExperimentalMaterial3Api::class)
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
    // Replacing the owning state cancels an outstanding edit transaction.
    var isDialogOpen by rememberSaveable(state) { mutableStateOf(false) }

    val label = state.selectedDateMillis
        ?.let { dateFormatter.formatDate(it, getCalendarLocalDefault()) }
        ?: materialPlaceholder

    OutlinedButton(
        onClick = { isDialogOpen = true },
        enabled = enabled,
        modifier = modifier,
    ) {
        Text(label)
    }

    if (!isDialogOpen) return

    // The dialog edits a scratch copy so the shared state only changes on confirm.
    // Saving tentative edits preserves user selection across Android configuration changes
    // while leaving composition on close still starts each new opening fresh.
    val dialogState = rememberSaveable(
        state,
        saver = listSaver(
            save = {
                listOf(
                    it.selectedDateMillis,
                    it.displayedMonthMillis,
                    it.displayMode.value,
                )
            },
            restore = { saved ->
                val scratch = DatePickerState(
                    locale = getCalendarLocalDefault(),
                    initialSelectedDateMillis = saved[0] as Long?,
                    initialDisplayedMonthMillis = saved[1] as Long?,
                    yearRange = state.yearRange,
                    initialDisplayMode = displayModeFromValue(saved[2] as Int),
                )
                RuleTrackingDatePickerState(scratch) { state.selectableDates }
            },
        ),
    ) { state.newDialogState() }

    val canCommit = dialogState.selectedDateMillis?.let(state::isDaySelectable) ?: true

    val keepSelection = {
        // Recheck at the event boundary: a rule can change after the last composition.
        val selected = dialogState.selectedDateMillis
        if (selected == null || state.isDaySelectable(selected)) {
            state.selectedDateMillis = selected
            state.displayedMonthMillis = dialogState.displayedMonthMillis
            isDialogOpen = false
        }
    }
    val discardSelection = { isDialogOpen = false }

    DatePickerDialog(
        onDismissRequest = discardSelection,
        confirmButton = {
            TextButton(onClick = keepSelection, enabled = canCommit) {
                Text(materialConfirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = discardSelection) {
                Text(materialDismissText)
            }
        },
        colors = colors,
    ) {
        DatePicker(
            state = dialogState,
            dateFormatter = dateFormatter,
            title = materialTitle ?: {
                DatePickerDefaults.DatePickerTitle(
                    displayMode = dialogState.displayMode,
                    modifier = Modifier.padding(DatePickerTitlePadding),
                )
            },
            headline = materialHeadline ?: {
                DatePickerDefaults.DatePickerHeadline(
                    selectedDateMillis = dialogState.selectedDateMillis,
                    displayMode = dialogState.displayMode,
                    dateFormatter = dateFormatter,
                    modifier = Modifier.padding(DatePickerHeadlinePadding),
                )
            },
            colors = colors,
        )
    }
}

/** A Material3 state seeded from this state that keeps following its rule. */
@OptIn(ExperimentalMaterial3Api::class)
private fun AdaptiveDatePickerState.newDialogState(): DatePickerState {
    val scratch = DatePickerState(
        locale = getCalendarLocalDefault(),
        initialSelectedDateMillis = selectedDateMillis,
        initialDisplayedMonthMillis = displayedMonthMillis,
        yearRange = yearRange,
        initialDisplayMode = displayMode,
    )
    return RuleTrackingDatePickerState(scratch) { selectableDates }
}
