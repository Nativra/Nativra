// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.ui.sheet

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ComposeUIViewController
import io.github.nativra.ui.internal.NativePresentationState
import io.github.nativra.ui.internal.NativePresentationQueue
import io.github.nativra.ui.utils.applyLayoutDirection
import io.github.nativra.ui.utils.applyTheme
import io.github.nativra.ui.utils.toUIColor
import kotlinx.cinterop.objcPtr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import platform.Foundation.NSThread
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** Main-confined UIKit owner. Cancellation detaches a waiter, not a native animation. */
@OptIn(ExperimentalMaterial3Api::class)
internal class BottomSheetManager(
    private val parentUIViewController: UIViewController,
    private var isDark: Boolean,
    private var containerColor: Color,
    private var onDismiss: () -> Unit,
    private var confirmValueChange: (SheetValue) -> Boolean,
    private var onStateChanged: (SheetValue, SheetValue) -> Unit,
    content: @Composable () -> Unit,
    internal var layoutDirection: LayoutDirection = LayoutDirection.Ltr,
) {
    private val presentation = NativePresentationState()
    private val contentState = mutableStateOf<(@Composable () -> Unit)?>(content)
    private var controller: UIViewController? = null
    private var currentValue = SheetValue.Hidden
    private var shownValue = SheetValue.Expanded
    private var skipPartial = false
    private var showHandle = true
    private var preferredCornerRadiusPt: Double? = null
    var allowInteractiveDismiss = true
    private val waiters = mutableMapOf<CompletableDeferred<Unit>, Boolean>()

    private val delegate = BottomSheetControllerDelegate(
        onDismiss = {
            presentation.dismissedInteractively()
            currentValue = SheetValue.Hidden
            publishState()
            finishWaiters(false)
            NativePresentationQueue.release(parentUIViewController, this@BottomSheetManager)
            onDismiss()
        },
        confirmValueChange = { allowInteractiveDismiss && confirmValueChange(it) },
    ).apply {
        onDetentChanged = { value ->
            if (confirmValueChange(value)) {
                shownValue = value
                currentValue = value
                publishState()
            } else {
                controller?.sheetPresentationController?.selectedDetentIdentifier = shownValue.detentIdentifier()
            }
        }
    }

    private fun requireMain() = check(NSThread.isMainThread) { "UIKit sheet operations must run on Main" }

    private fun getController(): UIViewController = controller ?: run {
        // A Compose controller must not retain its owning manager through its
        // immutable content closure. Observe a separately clearable content lease.
        val lease = contentState
        ComposeUIViewController { lease.value?.invoke() }.apply {
            modalPresentationStyle = UIModalPresentationPageSheet
            modalTransitionStyle = UIModalTransitionStyleCoverVertical
            sheetPresentationController?.delegate = delegate
            presentationController?.delegate = delegate
        }.also { controller = it }
    }

    fun applyTheme(dark: Boolean) {
        requireMain()
        isDark = dark
        controller?.applyTheme(dark)
    }

    fun applyContainerColor(color: Color) {
        requireMain()
        containerColor = color
        controller?.view?.backgroundColor = color.toUIColor()
    }

    fun applyCornerRadius(radiusPt: Double?) {
        requireMain()
        preferredCornerRadiusPt = radiusPt
        controller?.sheetPresentationController?.preferredCornerRadius =
            radiusPt ?: UISheetPresentationControllerAutomaticDimension
    }

    fun applyLayoutDirection(direction: LayoutDirection) {
        requireMain()
        layoutDirection = direction
        controller?.applyLayoutDirection(direction)
    }

    fun applyShowDragHandle(visible: Boolean) {
        requireMain()
        showHandle = visible
        controller?.sheetPresentationController?.prefersGrabberVisible = visible
    }

    suspend fun show(skipPartiallyExpanded: Boolean, showDragHandle: Boolean, initialValue: SheetValue) {
        requireMain()
        skipPartial = skipPartiallyExpanded
        showHandle = showDragHandle
        if (currentValue == SheetValue.Hidden) shownValue = initialValue
        awaitVisibility(true)
    }

    suspend fun hide() {
        requireMain()
        awaitVisibility(false)
    }

    private suspend fun awaitVisibility(visible: Boolean) {
        check(!presentation.disposed) { "The native sheet owner has been disposed" }
        val completion = CompletableDeferred<Unit>() // one token per invocation; never reused
        waiters[completion] = visible
        presentation.request(visible)
        // A new intent may replace the next transition while the opposite native animation is
        // already running. Cancel only the unstarted intent's waiters, never that animation's
        // callers: show/hide/show and hide/show/hide must not strand the middle invocation.
        if (visible && presentation.phase == NativePresentationState.Phase.Presenting) {
            cancelWaiters(false)
        } else if (!visible && presentation.phase == NativePresentationState.Phase.Dismissing) {
            cancelWaiters(true)
        }
        if (!visible && NativePresentationQueue.cancelWaiting(parentUIViewController, this)) {
            check(presentation.cancelQueuedPresentation())
            currentValue = SheetValue.Hidden
            // A superseded queued show never reached UIKit. Its callers must not remain pending
            // or be told that a native presentation succeeded. Hidden callers complete normally.
            cancelWaiters(true)
            finishWaiters(false)
        }
        publishState()
        pump()
        if (presentation.phase == if (visible) NativePresentationState.Phase.Presented else NativePresentationState.Phase.Hidden) {
            finishWaiters(visible)
        }
        try {
            completion.await()
        } finally {
            waiters.remove(completion)
        }
    }

    private fun publishState() {
        onStateChanged(currentValue, if (presentation.requestedVisible) shownValue else SheetValue.Hidden)
    }

    private fun finishWaiters(visible: Boolean) {
        waiters.filterValues { it == visible }.keys.toList().forEach {
            waiters.remove(it)
            it.complete(Unit)
        }
    }

    private fun cancelWaiters(visible: Boolean) {
        waiters.filterValues { it == visible }.keys.toList().forEach {
            waiters.remove(it)
            it.cancel(CancellationException("Sheet visibility request superseded before its native transition"))
        }
    }

    private fun pump() {
        requireMain()
        val transition = presentation.nextTransition()
        if (transition == null) {
            releaseIfDisposed()
            return
        }
        val viewController = getController()
        val completion = {
            if (presentation.complete(transition)) {
                currentValue = if (transition.visible) shownValue else SheetValue.Hidden
                publishState()
                finishWaiters(transition.visible)
                if (!transition.visible) NativePresentationQueue.release(parentUIViewController, this)
                pump()
            }
        }
        if (transition.visible) {
            viewController.sheetPresentationController?.apply {
                detents = if (skipPartial) listOf(UISheetPresentationControllerDetent.largeDetent()) else listOf(
                    UISheetPresentationControllerDetent.mediumDetent(),
                    UISheetPresentationControllerDetent.largeDetent(),
                )
                selectedDetentIdentifier = shownValue.detentIdentifier()
                prefersGrabberVisible = showHandle
                preferredCornerRadius = preferredCornerRadiusPt ?: UISheetPresentationControllerAutomaticDimension
            }
            viewController.applyTheme(isDark)
            viewController.view.backgroundColor = containerColor.toUIColor()
            viewController.applyLayoutDirection(layoutDirection)
            NativePresentationQueue.acquire(parentUIViewController, this) {
                val canPresent = parentUIViewController.viewIfLoaded?.window != null &&
                    parentUIViewController.presentedViewController == null
                if (!canPresent) {
                    presentation.complete(transition)
                    presentation.dismissedInteractively()
                    currentValue = SheetValue.Hidden
                    publishState()
                    cancelWaiters(true)
                    finishWaiters(false)
                    NativePresentationQueue.release(parentUIViewController, this)
                    releaseIfDisposed()
                    return@acquire
                }
                parentUIViewController.presentViewController(viewController, animated = true, completion = completion)
            }
        } else {
            val alreadyDismissed = viewController.presentingViewController == null &&
                parentUIViewController.presentedViewController?.objcPtr() != viewController.objcPtr()
            if (alreadyDismissed) {
                dispatch_async(dispatch_get_main_queue()) { completion() }
            } else {
                viewController.dismissViewControllerAnimated(flag = true, completion = completion)
            }
        }
    }

    /** Forced ownership cleanup deliberately bypasses application transition vetoes. */
    fun dispose() {
        requireMain()
        presentation.dispose()
        onDismiss = {}
        onStateChanged = { _, _ -> }
        confirmValueChange = { false }
        // Invalidate the live composition before its native window goes away.
        // Dropping a plain closure only after dismissal cannot invalidate the
        // rendered subtree, and native ARC roots can outlive Kotlin GC passes.
        contentState.value = null
        waiters.keys.toList().forEach { it.cancel(CancellationException("Sheet owner disposed")) }
        waiters.clear()
        if (NativePresentationQueue.cancelWaiting(parentUIViewController, this)) {
            check(presentation.cancelQueuedPresentation())
        }
        pump() // a pending presentation completion will pump the queued terminal hide
    }

    private fun releaseIfDisposed() {
        if (!presentation.disposed || presentation.phase != NativePresentationState.Phase.Hidden) return
        controller?.presentationController?.delegate = null
        controller?.sheetPresentationController?.delegate = null
        delegate.releaseCallbacks()
        controller = null
        contentState.value = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private fun SheetValue.detentIdentifier(): String? = when (this) {
    SheetValue.PartiallyExpanded -> UISheetPresentationControllerDetentIdentifierMedium
    else -> UISheetPresentationControllerDetentIdentifierLarge
}

/** Retained delegate; the historical two-argument constructor remains available. */
@OptIn(ExperimentalMaterial3Api::class)
class BottomSheetControllerDelegate(
    private var onDismiss: () -> Unit,
    private var confirmValueChange: (SheetValue) -> Boolean,
) : NSObject(), UISheetPresentationControllerDelegateProtocol {
    internal var onDetentChanged: (SheetValue) -> Unit = {}

    /** Break retained Objective-C block/Kotlin owner edges after terminal cleanup. */
    internal fun releaseCallbacks() {
        check(NSThread.isMainThread)
        onDismiss = {}
        confirmValueChange = { false }
        onDetentChanged = {}
    }

    override fun presentationControllerShouldDismiss(presentationController: UIPresentationController): Boolean =
        confirmValueChange(SheetValue.Hidden)

    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) = onDismiss()

    override fun sheetPresentationControllerDidChangeSelectedDetentIdentifier(sheetPresentationController: UISheetPresentationController) {
        onDetentChanged(if (sheetPresentationController.selectedDetentIdentifier == UISheetPresentationControllerDetentIdentifierMedium)
            SheetValue.PartiallyExpanded else SheetValue.Expanded)
    }
}
