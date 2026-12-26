// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package io.github.nativra.ui.datepicker

import androidx.compose.ui.unit.LayoutDirection
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toNSTimeZone
import platform.Foundation.NSDate
import platform.Foundation.NSLocale
import platform.UIKit.UIColor
import platform.UIKit.UIControlContentHorizontalAlignmentLeading
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIDatePicker
import platform.UIKit.UIDatePickerMode
import platform.UIKit.UIDatePickerStyle
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.objc.sel_registerName

/**
 * Picker backed by `UIDatePicker`: the wheels and compact styles, and the inline fallback below
 * iOS 16. `UIDatePicker` can only enforce a minimum and a maximum date, so a picked day the
 * rule rejects is replaced by [resolveSelection] and the control moves to that day.
 */
internal class UIDatePickerBackend(
    initialSelectedDateMillis: Long?,
    style: UIDatePickerStyle,
    private val onSelectionChanged: (utcTimeMillis: Long?) -> Unit,
    private val resolveSelection: (pickedUtcTimeMillis: Long) -> Long?,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    pickerLocale: NSLocale = getCalendarLocalDefault(),
    private val onCompactSizeChanged: () -> Unit = {},
) : IosDatePickerBackend {

    private val nativeTimeZone = timeZone.toNSTimeZone()
    private val dayCalendar = gregorianCalendar(nativeTimeZone)
    private val datePicker = UIDatePicker()
    private val compactContainer: CompactDatePickerContainer?
    private var requestedEnabled = true
    private var emptyBounds = false
    private var disposed = false
    private val changeSelector = sel_registerName("onDateChanged:")

    private var valueChangedTarget: DatePickerValueChangedTarget? = DatePickerValueChangedTarget { sender ->
        if (disposed) return@DatePickerValueChangedTarget
        val picked = sender.date.toUtcDayMillisOrNull(dayCalendar) ?: return@DatePickerValueChangedTarget
        val resolved = resolveSelection(picked)
        if (resolved != null && resolved != picked) {
            sender.setDate(localStartOfDay(resolved, timeZone), animated = true)
        }
        onSelectionChanged(resolved)
    }

    override val view: UIView
        get() = compactContainer ?: datePicker

    init {
        datePicker.locale = pickerLocale
        datePicker.calendar = dayCalendar
        datePicker.timeZone = nativeTimeZone
        datePicker.datePickerMode = UIDatePickerMode.UIDatePickerModeDate
        datePicker.preferredDatePickerStyle = style
        datePicker.opaque = false
        datePicker.backgroundColor = UIColor.clearColor
        if (style == UIDatePickerStyle.UIDatePickerStyleCompact) {
            datePicker.contentHorizontalAlignment = UIControlContentHorizontalAlignmentLeading
        }
        datePicker.setDate(initialSelectedDateMillis?.let { localStartOfDay(it, timeZone) } ?: NSDate(), animated = false)
        datePicker.sizeToFit()
        datePicker.addTarget(
            target = valueChangedTarget!!,
            action = changeSelector,
            forControlEvents = UIControlEventValueChanged,
        )
        compactContainer = if (style == UIDatePickerStyle.UIDatePickerStyleCompact) {
            CompactDatePickerContainer(datePicker, onCompactSizeChanged)
        } else null
    }

    override fun setSelectedDate(utcTimeMillis: Long?) {
        if (disposed) return
        // The wheels always show a date, so a cleared selection leaves them where they are.
        val target = utcTimeMillis ?: return
        if (datePicker.date.toUtcDayMillisOrNull(dayCalendar) == target) return
        datePicker.setDate(localStartOfDay(target, timeZone), animated = true)
    }

    override fun applyDateBounds(minDateMillis: Long?, maxDateMillis: Long?) {
        if (disposed) return
        val bounds = DateBounds(minDateMillis, maxDateMillis).localBounds(timeZone)
        emptyBounds = bounds == null
        // Clear the old pair first: switching from a disjoint range must not temporarily
        // leave minimumDate greater than maximumDate, even for nonempty new bounds.
        datePicker.minimumDate = null
        datePicker.maximumDate = null
        if (bounds != null) {
            datePicker.maximumDate = bounds.end
            datePicker.minimumDate = bounds.start
        }
        datePicker.enabled = requestedEnabled && !emptyBounds
        compactContainer?.userInteractionEnabled = datePicker.enabled
    }

    override fun updateSelectableDates() {
        // UIDatePicker cannot grey out individual days; rejected picks are resolved on change.
    }

    override fun setEnabled(enabled: Boolean) {
        if (disposed) return
        requestedEnabled = enabled
        datePicker.enabled = enabled && !emptyBounds
        compactContainer?.userInteractionEnabled = datePicker.enabled
    }

    override fun applyColors(containerColor: UIColor, selectedDayContainerColor: UIColor) {
        if (disposed) return
        datePicker.opaque = false
        datePicker.tintColor = selectedDayContainerColor
        datePicker.backgroundColor = containerColor
        compactContainer?.apply {
            opaque = false
            tintColor = selectedDayContainerColor
            backgroundColor = containerColor
        }
    }

    override fun applyLayoutDirection(direction: LayoutDirection) {
        if (disposed) return
        // UIDatePicker does not reliably inherit its effective direction from
        // the compact background container. Configure the real input owner too.
        datePicker.applyLayoutDirection(direction)
        compactContainer?.applyLayoutDirection(direction)
    }

    override fun applyTheme(isDark: Boolean) {
        if (disposed) return
        datePicker.applyTheme(isDark)
        compactContainer?.applyTheme(isDark)
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        compactContainer?.onIntrinsicSizeChanged = null
        valueChangedTarget?.let { target ->
            datePicker.removeTarget(
                target = target,
                action = changeSelector,
                forControlEvents = UIControlEventValueChanged,
            )
            target.release()
        }
        valueChangedTarget = null
    }
}

private class DatePickerValueChangedTarget(
    private var onChanged: ((UIDatePicker) -> Unit)?,
) : NSObject() {
    @Suppress("unused")
    @ObjCAction
    fun onDateChanged(sender: UIDatePicker) {
        onChanged?.invoke(sender)
    }

    fun release() {
        onChanged = null
    }
}
