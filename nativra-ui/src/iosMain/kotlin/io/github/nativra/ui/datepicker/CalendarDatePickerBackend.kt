// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(ExperimentalForeignApi::class)

package io.github.nativra.ui.datepicker

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.datetime.TimeZone
import platform.Foundation.NSLocale
import platform.Foundation.NSDateComponents
import platform.UIKit.UICalendarSelectionSingleDate
import platform.UIKit.UICalendarSelectionSingleDateDelegateProtocol
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.darwin.NSObject

/**
 * Inline calendar backed by `UICalendarView` (iOS 16+). Days rejected by [isDaySelectable]
 * are greyed out and cannot be tapped, matching the Material picker.
 */
internal class CalendarDatePickerBackend(
    initialSelectedDateMillis: Long?,
    initialDisplayedMonthMillis: Long,
    onDisplayedMonthChanged: (Long) -> Unit,
    private val onSelectionChanged: (utcTimeMillis: Long?) -> Unit,
    private val isDaySelectable: (utcTimeMillis: Long) -> Boolean,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
    pickerLocale: NSLocale = getCalendarLocalDefault(),
) : IosDatePickerBackend {

    private val host = CalendarViewHost(timeZone, pickerLocale)
    private var disposed = false

    private var selectionDelegate: SingleDateSelectionDelegate? = SingleDateSelectionDelegate(
        onDidSelect = { didSelectDate ->
            if (!disposed) {
                if (didSelectDate == null) {
                    onSelectionChanged(null)
                } else {
                    val day = didSelectDate.toUtcDayMillisOrNull(host.calendarView.calendar)
                    if (day != null) onSelectionChanged(day)
                }
            }
        },
        onCanSelect = { canSelectDate ->
            if (disposed) {
                false
            } else if (canSelectDate == null) {
                true
            } else {
                canSelectDate.toUtcDayMillisOrNull(host.calendarView.calendar)?.let(isDaySelectable) == true
            }
        },
    )

    private val selection = UICalendarSelectionSingleDate(delegate = selectionDelegate)

    override val view: UIView
        get() = host.calendarView

    init {
        host.calendarView.selectionBehavior = selection
        initialSelectedDateMillis?.let { millis ->
            selection.setSelectedDate(host.dateComponents(millis), animated = false)
        }
        host.onVisibleMonthChanged = onDisplayedMonthChanged
        host.showMonth(initialDisplayedMonthMillis, animated = false)
        host.calendarView.sizeToFit()
    }

    override fun setSelectedDate(utcTimeMillis: Long?) {
        if (disposed) return
        val current = selection.selectedDate?.toUtcDayMillisOrNull(host.calendarView.calendar)
        if (current == utcTimeMillis) return

        host.preservingVisibleMonth {
            // An animated selection can scroll later, after month restoration.
            // Programmatic owner synchronization must not navigate its month.
            selection.setSelectedDate(utcTimeMillis?.let(host::dateComponents), animated = false)
        }
    }

    override fun setDisplayedMonth(utcTimeMillis: Long) {
        if (disposed) return
        host.showMonth(utcTimeMillis, animated = false)
    }

    override fun applyDateBounds(minDateMillis: Long?, maxDateMillis: Long?) {
        if (disposed) return
        host.applyDateBounds(minDateMillis, maxDateMillis)
    }

    override fun updateSelectableDates() {
        if (disposed) return
        selection.updateSelectableDates()
        host.refresh()
    }

    override fun setEnabled(enabled: Boolean) {
        if (disposed) return
        host.setEnabled(enabled)
    }

    override fun applyColors(containerColor: UIColor, selectedDayContainerColor: UIColor) {
        if (disposed) return
        host.calendarView.tintColor = selectedDayContainerColor
        host.calendarView.backgroundColor = containerColor
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        host.dispose()
        host.calendarView.selectionBehavior = null
        selectionDelegate?.release()
        selectionDelegate = null
    }
}

private class SingleDateSelectionDelegate(
    private var onDidSelect: ((NSDateComponents?) -> Unit)?,
    private var onCanSelect: ((NSDateComponents?) -> Boolean)?,
) : NSObject(), UICalendarSelectionSingleDateDelegateProtocol {
    @ObjCSignatureOverride
    override fun dateSelection(
        selection: UICalendarSelectionSingleDate,
        didSelectDate: NSDateComponents?,
    ) {
        onDidSelect?.invoke(didSelectDate)
    }

    @ObjCSignatureOverride
    override fun dateSelection(
        selection: UICalendarSelectionSingleDate,
        canSelectDate: NSDateComponents?,
    ): Boolean = onCanSelect?.invoke(canSelectDate) ?: false

    fun release() {
        onDidSelect = null
        onCanSelect = null
    }
}
