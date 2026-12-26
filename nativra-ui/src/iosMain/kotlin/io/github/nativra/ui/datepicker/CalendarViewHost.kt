// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(ExperimentalForeignApi::class)

package io.github.nativra.ui.datepicker

import androidx.compose.ui.graphics.Color
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.isDark
import io.github.nativra.ui.utils.toUIColor
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toNSTimeZone
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateInterval
import platform.Foundation.NSDateComponentUndefined
import platform.Foundation.NSLocale
import platform.Foundation.distantFuture
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.distantPast
import platform.UIKit.UICalendarView
import platform.UIKit.UICalendarViewDecoration
import platform.UIKit.UICalendarViewDelegateProtocol
import platform.darwin.NSObject

private const val MAX_SUPPORTED_YEAR = 9999L
private const val MAX_MONTH = 12L

/** A Gregorian `UICalendarView` (iOS 16+) using the device locale and time zone. */
internal class CalendarViewHost(
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    pickerLocale: NSLocale = getCalendarLocalDefault(),
    private val onDayWindowAllocated: ((Int) -> Unit)? = null,
) {
    private val nativeTimeZone = timeZone.toNSTimeZone()

    fun dateComponents(utcTimeMillis: Long): NSDateComponents =
        utcDayToDateComponents(utcTimeMillis, nativeTimeZone)

    var onVisibleMonthChanged: (Long) -> Unit = {}
    private var lastVisibleMonth: Long? = null
    private var requestedEnabled = true
    private var emptyBounds = false
    private var suppressVisibleMonthReporting = false

    // The delegate notification was added in iOS 16.2. Layout observation covers 16.0/16.1
    // without a permanent frame loop, and also updates range highlights while scrolling.
    private val observingCalendarView = ObservingCalendarView().apply {
        locale = pickerLocale
        calendar = gregorianCalendar(nativeTimeZone)
        timeZone = nativeTimeZone
        opaque = false
    }
    val calendarView: UICalendarView
        get() = observingCalendarView

    /** Draws no decorations, but lets [refresh] ask the calendar to rebuild its day cells. */
    private var decorationDelegate: CalendarDecorationDelegate? = CalendarDecorationDelegate {
        reportVisibleMonth()
    }

    init {
        observingCalendarView.onLayout = { reportVisibleMonth() }
        calendarView.delegate = decorationDelegate
    }

    fun showMonth(utcTimeMillis: Long, animated: Boolean) {
        val month = utcMonthStartMillis(utcTimeMillis)
        if (lastVisibleMonth == month) return
        calendarView.setVisibleDateComponents(dateComponents(month), animated = animated)
    }

    private fun reportVisibleMonth() {
        if (suppressVisibleMonthReporting) return
        val visible = calendarView.visibleDateComponents
        if (visible.era != NSDateComponentUndefined && visible.era != 1L) return
        if (visible.year !in 1..MAX_SUPPORTED_YEAR || visible.month !in 1..MAX_MONTH) return
        val components = dateComponents(utcYearStartMillis(visible.year)).apply { month = visible.month }
        val value = components.toUtcDayMillis()
        if (lastVisibleMonth == value) return
        lastVisibleMonth = value
        onVisibleMonthChanged(value)
    }

    /** UIKit may scroll to a programmatic selection; that is not owner month navigation. */
    fun preservingVisibleMonth(change: () -> Unit) {
        val visible = calendarView.visibleDateComponents
        val wasSuppressed = suppressVisibleMonthReporting
        suppressVisibleMonthReporting = true
        try {
            change()
        } finally {
            // Restore the actual month, not lastVisibleMonth, which is only an
            // observer deduplication value and can precede a UIKit layout pass.
            calendarView.setVisibleDateComponents(visible, animated = false)
            suppressVisibleMonthReporting = wasSuppressed
        }
    }

    fun applyDateBounds(minDateMillis: Long?, maxDateMillis: Long?) {
        val bounds = DateBounds(minDateMillis, maxDateMillis).localBounds(timeZone)
        val start = bounds?.start ?: NSDate.distantPast
        val end = bounds?.end ?: NSDate.distantFuture
        emptyBounds = bounds == null || end.timeIntervalSince1970 < start.timeIntervalSince1970
        calendarView.userInteractionEnabled = requestedEnabled && !emptyBounds
        if (emptyBounds) return // Preserve the last valid native interval.
        calendarView.availableDateRange = NSDateInterval(startDate = start, endDate = end)
    }

    /**
     * Rebuilds the days around the visible month, so bounds and rule changes show right away
     * instead of on the next scroll or tap.
     */
    fun refresh() {
        val days = daysAroundVisibleMonth()
        if (days.isNotEmpty()) {
            calendarView.reloadDecorationsForDateComponents(days, animated = false)
        }
        calendarView.setNeedsLayout()
        calendarView.layoutIfNeeded()
    }

    fun applyColors(containerColor: Color, dayContentColor: Color, selectedDayContainerColor: Color) {
        calendarView.opaque = false
        calendarView.applyTheme(dark = !isDark(dayContentColor))
        calendarView.tintColor = selectedDayContainerColor.toUIColor()
        calendarView.backgroundColor = containerColor.toUIColor()
    }

    fun setEnabled(enabled: Boolean) {
        requestedEnabled = enabled
        calendarView.userInteractionEnabled = enabled && !emptyBounds
    }

    fun dispose() {
        onVisibleMonthChanged = {}
        observingCalendarView.onLayout = null
        calendarView.delegate = null
        decorationDelegate?.release()
        decorationDelegate = null
    }

    /** Every day of the visible month and its two neighbours, which may be partly on screen. */
    fun daysAroundVisibleMonth(): List<NSDateComponents> =
        gregorianDecorationDays(calendarView.visibleDateComponents, nativeTimeZone).also {
            // One NSDateComponents is constructed per returned day. Optional diagnostics
            // count actual generated windows (including decoration refresh), not range length.
            onDayWindowAllocated?.invoke(it.size)
        }
}

private class ObservingCalendarView : UICalendarView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    var onLayout: (() -> Unit)? = null

    override fun layoutSubviews() {
        super.layoutSubviews()
        onLayout?.invoke()
    }
}

private class CalendarDecorationDelegate(
    private var onVisibleDateChanged: (() -> Unit)?,
) : NSObject(), UICalendarViewDelegateProtocol {
    @ObjCSignatureOverride
    override fun calendarView(
        calendarView: UICalendarView,
        decorationForDateComponents: NSDateComponents,
    ): UICalendarViewDecoration? = null

    @ObjCSignatureOverride
    override fun calendarView(
        calendarView: UICalendarView,
        didChangeVisibleDateComponentsFrom: NSDateComponents,
    ) {
        onVisibleDateChanged?.invoke()
    }

    fun release() {
        onVisibleDateChanged = null
    }
}
