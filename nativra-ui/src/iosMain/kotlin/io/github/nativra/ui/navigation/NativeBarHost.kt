@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.navigation

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIColor
import platform.UIKit.UITraitCollection
import platform.UIKit.UIView

/**
 * A layout-scoped owner for a native UIKit bar.
 *
 * The bar is never attached directly to a screen's root controller. It lives inside this view,
 * which Compose measures through [UIKitView], so clipping, route lifecycle and the composable's
 * bounds govern the bar. [layoutSubviews] is the only measurement path: there is no frame-polling
 * loop, and later width, safe-area or trait changes continue to be observed.
 */
internal class NativeBarHost(private val bar: UIView) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    private var lastHeight = 0.0

    var onMeasuredHeight: ((Double) -> Unit)? = null
        set(value) {
            field = value
            if (value != null) {
                // A callback installed after an early layout must receive the current size.
                lastHeight = 0.0
                setNeedsLayout()
            }
        }

    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        clipsToBounds = false
        // This host owns the frame. Auto Layout must not leave the bar's frame ambiguous.
        bar.opaque = false
        bar.backgroundColor = UIColor.clearColor
        bar.translatesAutoresizingMaskIntoConstraints = true
        addSubview(bar)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        bar.setFrame(bounds)

        // A host removed from the hierarchy must not publish a late or obsolete measurement.
        if (superview == null) return

        val proposedSize = bounds.useContents { CGSizeMake(size.width, size.height) }
        if (proposedSize.useContents { width <= 0.0 }) return

        val fittedHeight = bar.sizeThatFits(proposedSize).useContents { height }
        if (!shouldReportNativeBarHeight(fittedHeight, lastHeight)) return

        lastHeight = fittedHeight
        onMeasuredHeight?.invoke(fittedHeight)
        // The owner may synchronously resize us in the measurement callback. UIKit
        // can coalesce that invalidation into this very layout pass, leaving the
        // child at the cold placeholder until some unrelated resize occurs.
        // Reconcile to the CURRENT bounds; Compose owners still apply their size
        // asynchronously through the next ordinary interop layout.
        bar.setFrame(bounds)
        bar.layoutIfNeeded()
    }

    override fun didMoveToSuperview() {
        super.didMoveToSuperview()
        if (superview != null) {
            // Reattaching is a fresh ownership context even when the measured height matches.
            lastHeight = 0.0
            invalidateMeasurement()
        }
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        // A cold host or a host moved between windows must re-check its real size once attached.
        if (window != null) invalidateMeasurement()
    }

    override fun safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        invalidateMeasurement()
    }

    override fun traitCollectionDidChange(previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        invalidateMeasurement()
    }

    fun invalidateMeasurement() {
        bar.invalidateIntrinsicContentSize()
        bar.setNeedsLayout()
        setNeedsLayout()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun NativeBar(bar: UIView, initialHeight: Dp, modifier: Modifier) {
    var height by remember(bar) { mutableStateOf(initialHeight) }
    val host = remember(bar) { NativeBarHost(bar) }

    DisposableEffect(host) {
        host.onMeasuredHeight = { measuredHeight -> height = measuredHeight.dp }
        onDispose {
            // Detach the callback before interop can deliver another layout after disposal.
            host.onMeasuredHeight = null
        }
    }

    SideEffect { host.invalidateMeasurement() }

    key(host) {
        UIKitView(
            factory = { host },
            modifier = modifier.fillMaxWidth().height(height),
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                isNativeAccessibilityEnabled = true,
                // Render native bars in the foreground interop overlay container so Compose
                // never punches a BlendMode.Clear cutout through the Skia surface behind
                // floating Liquid Glass pills (which exposes the black UIWindow in Dark Mode).
                placedAsOverlay = true,
            ),
        )
    }
}
