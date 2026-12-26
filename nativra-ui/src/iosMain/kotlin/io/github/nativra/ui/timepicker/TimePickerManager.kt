// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.ui.timepicker

import androidx.compose.runtime.mutableStateOf
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.useContents
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject
import platform.objc.sel_registerName

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class TimePickerManager internal constructor(
    private val datePicker: UIDatePicker,
    initialMinute: Int,
    initialHour: Int,
    is24Hour: Boolean,
    private val onHourChanged: (hour: Int) -> Unit,
    private val onMinuteChanged: (minute: Int) -> Unit,
    baseLocale: NSLocale = NSLocale.currentLocale,
) {
    private var disposed = false
    private val changeSelector = sel_registerName("onTimeChanged:")
    private var datePickerDelegate: TimePickerValueChangedTarget? = TimePickerValueChangedTarget { sender ->
        requireMain()
        if (disposed) return@TimePickerValueChangedTarget
        val components = effectiveCalendar(sender).components(
            NSCalendarUnitHour or NSCalendarUnitMinute,
            sender.date
        )

        onHourChanged(components.hour.toInt())
        onMinuteChanged(components.minute.toInt())
    }

    val datePickerWidth = mutableStateOf(0f)
    val datePickerHeight = mutableStateOf(0f)

    init {
        requireMain()
        require(initialHour in 0..23) { "initialHour should be in [0..23] range" }
        require(initialMinute in 0..59) { "initialMinute should be in [0..59] range" }

        // Start a time-only picker on a fixed UTC date, independent of today's DST and calendar.
        val initialZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
        val initialCalendar = NSCalendar(NSCalendarIdentifierGregorian).apply { timeZone = initialZone }
        val initialDate = checkNotNull(initialCalendar.dateFromComponents(NSDateComponents().apply {
            era = 1
            year = 2001
            month = 1
            day = 1
            hour = initialHour.toLong()
            minute = initialMinute.toLong()
        }))

        datePicker.apply {
            this.locale = NSLocale(
                localeIdentifier = timePickerLocaleIdentifier(baseLocale.localeIdentifier, is24Hour)
            )
            datePickerMode = UIDatePickerMode.UIDatePickerModeTime
            preferredDatePickerStyle = UIDatePickerStyle.UIDatePickerStyleWheels
            calendar = initialCalendar
            timeZone = initialZone
            setDate(initialDate, animated = false)

            // Add target using NSObject delegate
            addTarget(
                target = datePickerDelegate!!,
                action = changeSelector,
                forControlEvents = UIControlEventValueChanged
            )
        }

        datePicker.sizeToFit()
        datePicker.frame.useContents {
            datePickerWidth.value = this.size.width.toFloat()
            datePickerHeight.value = this.size.height.toFloat()
        }
    }

    internal fun setTime(hour: Int, minute: Int) {
        requireMain()
        if (disposed) return
        val calendar = effectiveCalendar(datePicker)
        val components = calendar.components(
            NSCalendarUnitEra or NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or
                NSCalendarUnitHour or NSCalendarUnitMinute,
            datePicker.date,
        )
        if (components.hour == hour.toLong() && components.minute == minute.toLong()) return
        components.hour = hour.toLong()
        components.minute = minute.toLong()
        calendar.dateFromComponents(components)?.let { datePicker.setDate(it, animated = false) }
    }

    // Read the live zone for both directions and leave the caller's calendar intact.
    private fun effectiveCalendar(picker: UIDatePicker): NSCalendar =
        ((picker.calendar ?: NSCalendar.currentCalendar).copyWithZone(null) as NSCalendar).apply {
            timeZone = picker.timeZone ?: NSTimeZone.localTimeZone
        }

    internal fun dispose() {
        requireMain()
        if (disposed) return
        disposed = true
        datePickerDelegate?.let { target ->
            datePicker.removeTarget(target, changeSelector, UIControlEventValueChanged)
            target.release()
        }
        datePickerDelegate = null
    }

    private fun requireMain() = check(NSThread.isMainThread) { "UIKit time picker operations must run on Main" }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class TimePickerValueChangedTarget(
    private var onChanged: ((UIDatePicker) -> Unit)?,
) : NSObject() {
    @Suppress("unused")
    @ObjCAction
    fun onTimeChanged(sender: UIDatePicker) {
        onChanged?.invoke(sender)
    }

    fun release() {
        onChanged = null
    }
}

/** Preserve language/region and other locale keywords while selecting h12 or h23. */
@OptIn(ExperimentalForeignApi::class)
internal fun timePickerLocaleIdentifier(baseIdentifier: String, is24Hour: Boolean): String {
    val canonical = NSLocale.canonicalLocaleIdentifierFromString(baseIdentifier)
    val parts = canonical.split('@', limit = 2)
    val keywords = parts.getOrNull(1).orEmpty().split(';').filter { keyword ->
        keyword.isNotEmpty() && keyword.substringBefore('=').lowercase() !in setOf("hours", "hc")
    }
    val cycle = if (is24Hour) "h23" else "h12"
    return parts[0] + "@" + (keywords + "hours=$cycle").joinToString(";")
}
