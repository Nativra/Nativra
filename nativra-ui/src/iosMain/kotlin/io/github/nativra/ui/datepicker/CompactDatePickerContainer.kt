@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.datepicker

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.cinterop.CValue
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIColor
import platform.UIKit.UIDatePicker
import platform.UIKit.UILayoutFittingCompressedSize
import platform.UIKit.UITraitCollection
import platform.UIKit.UIView
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Owns the compact field's background without depending on UIDatePicker's
 * style-specific background setter. The real system control still owns input,
 * selection, accessibility and its popover; no private subviews are modified.
 */
internal class CompactDatePickerContainer(
    val picker: UIDatePicker,
    var onIntrinsicSizeChanged: (() -> Unit)? = null,
) : UIView(frame = picker.frame) {
    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        addSubview(picker)
    }

    /**
     * Measures tight compressed bounds around the compact UIDatePicker pill so Compose
     * does not reserve an oversized ~220pt rectangular slab with trailing-aligned content.
     */
    internal fun measureCompactSize(): DpSize {
        val compressed = picker.systemLayoutSizeFittingSize(UILayoutFittingCompressedSize.readValue())
        val (cw, ch) = compressed.useContents { width to height }
        if (cw.isFinite() && ch.isFinite() && cw > 0.0 && ch > 0.0) {
            return DpSize(cw.dp, ch.dp)
        }
        val intrinsic = picker.intrinsicContentSize
        val (iw, ih) = intrinsic.useContents { width to height }
        if (iw.isFinite() && ih.isFinite() && iw > 0.0 && ih > 0.0) {
            return DpSize(iw.dp, ih.dp)
        }
        val fitted = picker.sizeThatFits(CGSizeMake(0.0, 0.0))
        return fitted.useContents { DpSize(width.dp, height.dp) }
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) {
            dispatch_async(dispatch_get_main_queue()) { onIntrinsicSizeChanged?.invoke() }
        }
    }

    override fun traitCollectionDidChange(previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if (window != null) {
            dispatch_async(dispatch_get_main_queue()) { onIntrinsicSizeChanged?.invoke() }
        }
    }

    // DatePickerManager remeasures on selection changes. Delegate to the actual
    // control instead of UIView's empty default sizeThatFits implementation.
    override fun sizeThatFits(size: CValue<CGSize>): CValue<CGSize> = picker.sizeThatFits(size)

    override fun layoutSubviews() {
        super.layoutSubviews()
        picker.setFrame(bounds)
    }
}
