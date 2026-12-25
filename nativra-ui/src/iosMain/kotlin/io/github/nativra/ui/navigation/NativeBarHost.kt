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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UITraitCollection
import platform.UIKit.UIView
import platform.UIKit.isAccessibilityElement
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

internal data class NativeBarScrimSpec(
    val color: Color,
    val alpha: Float,
    val isTopBar: Boolean,
    val extraOutsetDp: Dp = 0.dp,
    val featherDp: Dp = 20.dp,
)

/**
 * Clips an overlay-hosted [NativeBarHost] to Compose's horizontal clip bounds during
 * transitions (such as `AnimatedContent` inside `Modifier.clipToBounds()`) while leaving
 * unclipped bars unclipped so Liquid Glass capsules and shadows are never truncated.
 *
 * Also optionally hosts a non-interactive scroll-edge gradient scrim behind [host] inside
 * the same UIKit overlay plane so both Compose content and scrolled overlay `UIKitView`s
 * smoothly fade out behind Liquid Glass navigation and tab bars.
 */
private class NativeBarClipContainer(
    private val host: NativeBarHost,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    private val clipView = UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)).apply {
        opaque = false
        backgroundColor = UIColor.clearColor
        clipsToBounds = false
    }
    private val scrimView = UIImageView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)).apply {
        opaque = false
        backgroundColor = UIColor.clearColor
        userInteractionEnabled = false
        isAccessibilityElement = false
        hidden = true
        alpha = 0.0
    }
    private var clipHorizontally = false
    private var composePosXPt = 0.0
    private var clipLeftPt = 0.0
    private var visibleWidthPt = 0.0
    private var clipLeftBoundRootPt: Double? = null
    private var clipRightBoundRootPt: Double? = null
    private var lastActiveClipLeftBoundRootPt: Double? = null
    private var lastActiveClipRightBoundRootPt: Double? = null
    private var clipGeneration = 0L
    private var appliedClampedLeftPt = 0.0
    private var scrimSpec: NativeBarScrimSpec? = null
    private var cachedScrimKey: ScrimImageKey? = null

    init {
        opaque = false
        backgroundColor = UIColor.clearColor
        clipsToBounds = false
        addSubview(clipView)
        clipView.addSubview(scrimView)
        clipView.addSubview(host)
    }

    fun updateScrim(spec: NativeBarScrimSpec?) {
        scrimSpec = spec
        applyScrim()
    }

    fun updateHorizontalClip(
        isClipped: Boolean,
        posXPt: Double,
        leftPt: Double,
        widthPt: Double,
        leftBoundRootPt: Double?,
        rightBoundRootPt: Double?,
    ) {
        if (clipHorizontally == isClipped &&
            abs(composePosXPt - posXPt) < 0.25 &&
            abs(clipLeftPt - leftPt) < 0.25 &&
            abs(visibleWidthPt - widthPt) < 0.25 &&
            clipLeftBoundRootPt == leftBoundRootPt &&
            clipRightBoundRootPt == rightBoundRootPt
        ) {
            return
        }
        clipHorizontally = isClipped
        composePosXPt = posXPt
        clipLeftPt = leftPt
        visibleWidthPt = widthPt
        clipLeftBoundRootPt = leftBoundRootPt
        clipRightBoundRootPt = rightBoundRootPt
        if (leftBoundRootPt != null) lastActiveClipLeftBoundRootPt = leftBoundRootPt
        if (rightBoundRootPt != null) lastActiveClipRightBoundRootPt = rightBoundRootPt
        val generation = ++clipGeneration
        applyClipFrames()
        scheduleFrameSyncIfLagging(generation, remainingChecks = 16)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        applyClipFrames()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) {
            applyClipFrames()
        }
    }

    private fun currentOriginXInRootPt(): Double? {
        val refView = window?.rootViewController?.view ?: window ?: return null
        return convertPoint(CGPointMake(0.0, 0.0), toView = refView).useContents { x }
    }

    private fun scheduleFrameSyncIfLagging(generation: Long, remainingChecks: Int) {
        if (remainingChecks <= 0) return
        val actualX = currentOriginXInRootPt() ?: return
        if (abs(actualX - composePosXPt) <= 0.5) return
        val whenTime = dispatch_time(0uL, 25_000_000L)
        dispatch_after(whenTime, dispatch_get_main_queue()) {
            if (clipGeneration != generation || window == null) return@dispatch_after
            applyClipFrames()
            scheduleFrameSyncIfLagging(generation, remainingChecks - 1)
        }
    }

    private fun applyClipFrames() {
        val fullW = bounds.useContents { size.width }
        val fullH = bounds.useContents { size.height }
        if (fullW <= 0.0) {
            clipView.clipsToBounds = false
            clipView.setFrame(CGRectMake(0.0, 0.0, fullW, fullH))
            host.setFrame(CGRectMake(0.0, 0.0, fullW, fullH))
            applyScrim()
            return
        }

        // Compose's onGloballyPositioned runs during layout before UIKitInteropTransaction
        // commits the updated UIKit frame origin on Metal present. Intersect Compose's target
        // clip rect with the live UIKit view position against the root clip edge so the bar's
        // rendered bounds never overflow past the Compose clip edge even while UIKit lags.
        val actualX = currentOriginXInRootPt()
        val isLagging = actualX != null && abs(actualX - composePosXPt) > 0.5
        val effectiveLeftBound = clipLeftBoundRootPt ?: if (isLagging) lastActiveClipLeftBoundRootPt else null
        val effectiveRightBound = clipRightBoundRootPt ?: if (isLagging) lastActiveClipRightBoundRootPt else null

        val shouldClip = clipHorizontally || (
            isLagging && actualX != null && (
                (effectiveLeftBound != null && actualX < effectiveLeftBound - 0.5) ||
                    (effectiveRightBound != null && actualX + fullW > effectiveRightBound + 0.5)
                )
            )

        if (shouldClip) {
            val composeLeft = if (clipHorizontally) clipLeftPt.coerceIn(0.0, fullW) else 0.0
            val composeRight = if (clipHorizontally) (composeLeft + visibleWidthPt).coerceIn(composeLeft, fullW) else fullW

            val actualLeft = if (actualX != null && effectiveLeftBound != null) {
                (effectiveLeftBound - actualX).coerceIn(0.0, fullW)
            } else {
                0.0
            }
            val actualRight = if (actualX != null && effectiveRightBound != null) {
                (effectiveRightBound - actualX).coerceIn(0.0, fullW)
            } else {
                fullW
            }

            val clampedLeft = max(composeLeft, actualLeft).coerceIn(0.0, fullW)
            val clampedRight = min(composeRight, actualRight).coerceIn(clampedLeft, fullW)
            val clampedWidth = (clampedRight - clampedLeft).coerceAtLeast(0.0)

            clipView.clipsToBounds = true
            clipView.setFrame(CGRectMake(clampedLeft, 0.0, clampedWidth, fullH))
            host.setFrame(CGRectMake(-clampedLeft, 0.0, fullW, fullH))
            appliedClampedLeftPt = clampedLeft
        } else {
            clipView.clipsToBounds = false
            clipView.setFrame(CGRectMake(0.0, 0.0, fullW, fullH))
            host.setFrame(CGRectMake(0.0, 0.0, fullW, fullH))
            appliedClampedLeftPt = 0.0
            if (!isLagging) {
                lastActiveClipLeftBoundRootPt = null
                lastActiveClipRightBoundRootPt = null
            }
        }
        applyScrim()
    }

    private fun applyScrim() {
        val spec = scrimSpec
        val fullW = bounds.useContents { size.width }
        val fullH = bounds.useContents { size.height }
        if (spec == null || spec.alpha <= 0.005f || fullW <= 0.0 || fullH <= 0.0) {
            scrimView.hidden = true
            scrimView.alpha = 0.0
            return
        }
        val extraPt = spec.extraOutsetDp.value.toDouble().coerceAtLeast(0.0)
        val featherPt = spec.featherDp.value.toDouble().coerceAtLeast(0.0)
        val totalH = extraPt + fullH + featherPt
        if (totalH <= 0.0) {
            scrimView.hidden = true
            return
        }
        val offsetX = -appliedClampedLeftPt
        val originY = if (spec.isTopBar) -extraPt else -featherPt
        scrimView.setFrame(CGRectMake(offsetX, originY, fullW, totalH))
        val solidPct = if (spec.isTopBar) {
            (((extraPt + fullH * 0.20) / totalH).coerceIn(0.15, 0.78) * 100.0).roundToInt()
        } else {
            ((featherPt / totalH).coerceIn(0.10, 0.45) * 100.0).roundToInt()
        }
        val barPct = if (spec.isTopBar) {
            (((extraPt + fullH) / totalH).coerceIn(0.35, 0.94) * 100.0).roundToInt()
        } else {
            (((featherPt + fullH * 0.60) / totalH).coerceIn(0.45, 0.85) * 100.0).roundToInt()
        }
        val key = ScrimImageKey(
            argb = spec.color.value,
            isTopBar = spec.isTopBar,
            solidPct = solidPct,
            barPct = barPct,
        )
        if (cachedScrimKey != key) {
            scrimView.image = renderScrimGradientImage(spec.color, spec.isTopBar, solidPct / 100.0, barPct / 100.0)
            cachedScrimKey = key
        }
        scrimView.alpha = spec.alpha.toDouble().coerceIn(0.0, 1.0)
        scrimView.hidden = false
    }
}

private data class ScrimImageKey(
    val argb: ULong,
    val isTopBar: Boolean,
    val solidPct: Int,
    val barPct: Int,
)

private fun smoothstep(edge0: Double, edge1: Double, x: Double): Double {
    if (edge1 <= edge0) return if (x < edge0) 0.0 else 1.0
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
}

private fun renderScrimGradientImage(
    color: Color,
    isTopBar: Boolean,
    p1: Double,
    p2: Double,
): UIImage? {
    val steps = 64
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(1.0, steps.toDouble()), false, 1.0)
    try {
        val ctx = UIGraphicsGetCurrentContext() ?: return null
        val r = color.red.toDouble()
        val g = color.green.toDouble()
        val b = color.blue.toDouble()
        for (row in 0 until steps) {
            val t = (row + 0.5) / steps.toDouble()
            val a = if (isTopBar) {
                when {
                    t <= p1 -> 1.0
                    t <= p2 -> 1.0 - 0.14 * smoothstep(p1, p2, t)
                    else -> 0.86 * (1.0 - smoothstep(p2, 1.0, t))
                }
            } else {
                when {
                    t <= p1 -> 0.45 * smoothstep(0.0, p1, t)
                    t <= p2 -> 0.45 + 0.45 * smoothstep(p1, p2, t)
                    else -> 0.90 + 0.08 * smoothstep(p2, 1.0, t)
                }
            }
            CGContextSetRGBFillColor(ctx, r, g, b, a.coerceIn(0.0, 1.0))
            CGContextFillRect(ctx, CGRectMake(0.0, row.toDouble(), 1.0, 1.0))
        }
        return UIGraphicsGetImageFromCurrentImageContext()
    } finally {
        UIGraphicsEndImageContext()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun NativeBar(
    bar: UIView,
    initialHeight: Dp,
    modifier: Modifier,
    scrim: NativeBarScrimSpec? = null,
    onRelease: () -> Unit = {},
) {
    var height by remember(bar) { mutableStateOf(initialHeight) }
    val density = LocalDensity.current
    val host = remember(bar) { NativeBarHost(bar) }
    val container = remember(host) { NativeBarClipContainer(host) }

    DisposableEffect(host) {
        host.onMeasuredHeight = { measuredHeight -> height = measuredHeight.dp }
        onDispose {
            // Detach the callback before interop can deliver another layout after disposal.
            host.onMeasuredHeight = null
        }
    }

    SideEffect {
        host.invalidateMeasurement()
        container.updateScrim(scrim)
    }

    key(container) {
        UIKitView(
            factory = { container },
            onRelease = { onRelease() },
            modifier = modifier
                .fillMaxWidth()
                .height(height)
                .onGloballyPositioned { coordinates ->
                    if (!coordinates.isAttached) return@onGloballyPositioned
                    val pos = coordinates.positionInWindow()
                    val bounds = coordinates.boundsInWindow()
                    val scale = density.density.toDouble().coerceAtLeast(1.0)
                    val posXPt = pos.x.toDouble() / scale
                    val fullWidthPt = coordinates.size.width.toDouble() / scale
                    val clippedLeft = bounds.left - pos.x > 0.5f
                    val clippedRight = (pos.x + coordinates.size.width) - bounds.right > 0.5f
                    val leftPt = (bounds.left - pos.x).coerceAtLeast(0f).toDouble() / scale
                    val visibleWidthPt = (bounds.right - bounds.left).coerceAtLeast(0f).toDouble() / scale
                    val isClipped = fullWidthPt > 0.0 && (clippedLeft || clippedRight)
                    val leftBoundRootPt = if (clippedLeft) bounds.left.toDouble() / scale else null
                    val rightBoundRootPt = if (clippedRight && bounds.right > bounds.left) bounds.right.toDouble() / scale else null
                    container.updateHorizontalClip(
                        isClipped = isClipped,
                        posXPt = posXPt,
                        leftPt = leftPt,
                        widthPt = visibleWidthPt,
                        leftBoundRootPt = leftBoundRootPt,
                        rightBoundRootPt = rightBoundRootPt,
                    )
                },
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
