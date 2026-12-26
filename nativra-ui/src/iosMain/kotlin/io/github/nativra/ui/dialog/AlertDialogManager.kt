// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
// Modified for nativra (2026-10-27): preserve UIKit-owned alert delegation.
// Modified for Nativra (2026-11-03): refresh owned action-sheet anchors and release native references.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.nativra.ui.dialog

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.DialogProperties
import io.github.nativra.core.InternalNativraApi
import io.github.nativra.ui.dialog.uikit.*
import io.github.nativra.ui.internal.NativePresentationQueue
import io.github.nativra.ui.internal.NativePresentationState
import io.github.nativra.ui.utils.*
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.pointed
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectContainsPoint
import platform.Foundation.NSThread
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.objc.sel_registerName

/** Main-confined UIAlertController owner; disposal is not a semantic user dismissal. */
@InternalNativraApi
class AlertDialogManager internal constructor(
    private val parentUIViewController: UIViewController,
    internal var onDismissRequest: () -> Unit,
    internal var iosProperties: AlertDialogIosProperties,
    internal var properties: DialogProperties,
    internal var layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    internal var isDark: Boolean? = null,
) : NSObject() {
    private val presentation = NativePresentationState()
    private var controller: UIAlertController? = null
    private var controllerStructure: List<Any>? = null
    private var rebuild = false
    private var notifyDismiss = false
    private var actionChosen = false
    private val textFieldTargets = mutableListOf<Pair<UITextField, NSObject>>()
    private val textFieldChangeSelector = sel_registerName("textFieldDidChange:")
    private var outsideTap: UITapGestureRecognizer? = null
    private var ownedPopover: UIPopoverPresentationController? = null
    private var ownedPresentationController: UIPresentationController? = null
    internal var popoverAnchor: AlertDialogIosPopoverAnchor? = null
    private var ownedAnchorView: UIView? = null
    private var ownedAnchorBarButton: UIBarButtonItem? = null

    // UIAlertController's Alert presentation delegate belongs to UIKit: even
    // assigning null throws on current iOS. Only ActionSheet's public popover
    // delegate is ours, including its adapted compact presentation callbacks.
    // Non-inner delegate detaches callbacks on dispose to prevent an ObjC↔ObjC retain cycle.
    private var presentationDelegate: AlertPresentationDelegate? = AlertPresentationDelegate(
        onShouldDismiss = { canDismissNatively(it) },
        onDidDismiss = { dismissedNatively(it) },
        onPreparePopover = { popover ->
            requireMain()
            if (ownsPopover(popover)) refreshPopoverAnchor()
        },
        onRepositionPopover = { popover, willRepositionPopoverToRect, inView ->
            handleRepositionPopover(popover, willRepositionPopoverToRect, inView)
        },
    )

    private fun handleRepositionPopover(
        popoverPresentationController: UIPopoverPresentationController,
        willRepositionPopoverToRect: CPointer<CGRect>?,
        inView: CPointer<ObjCObjectVar<UIView?>>?,
    ) {
        requireMain()
        if (!ownsPopover(popoverPresentationController) || presentation.disposed ||
            presentation.phase == NativePresentationState.Phase.Dismissing) return
        when (val anchor = popoverAnchor.resolveFor(parentUIViewController)) {
            null -> Unit
            is ResolvedAlertPopoverAnchor.BarButton -> {
                // UIKit owns system bar-item geometry; never guess its private view.
                applyPopoverAnchor(popoverPresentationController, anchor)
            }
            is ResolvedAlertPopoverAnchor.ViewRect -> {
                // Both are UIKit-owned in/out pointers valid only for this callback.
                // A partial pointer pair is not permission to change one coordinate space.
                if (willRepositionPopoverToRect == null || inView == null) return
                anchor.rect.useContents {
                    val target = willRepositionPopoverToRect.pointed
                    target.origin.x = origin.x
                    target.origin.y = origin.y
                    target.size.width = size.width
                    target.size.height = size.height
                }
                inView.pointed.value = anchor.view
                applyPopoverAnchor(popoverPresentationController, anchor)
            }
        }
    }

    private fun requireMain() = check(NSThread.isMainThread) { "UIKit alert operations must run on Main" }

    private fun ownsNativeController(native: UIPresentationController): Boolean {
        val current = controller ?: return false
        return native.presentedViewController.objcPtr() == current.objcPtr()
    }

    private fun ownsDismissalController(native: UIPresentationController): Boolean =
        ownsNativeController(native) &&
            (native.objcPtr() == ownedPopover?.objcPtr() || native.objcPtr() == ownedPresentationController?.objcPtr()) &&
            hasOwnedDelegate(native)

    private fun hasOwnedDelegate(native: UIPresentationController): Boolean {
        val owned = presentationDelegate ?: return false
        return (native.delegate as? NSObject)?.objcPtr() == owned.objcPtr()
    }

    private fun canDismissNatively(native: UIPresentationController): Boolean {
        requireMain()
        return ownsDismissalController(native) && !presentation.disposed &&
            (actionChosen || properties.dismissOnClickOutside)
    }

    private fun dismissedNatively(native: UIPresentationController) {
        requireMain()
        // Popover/adaptation may report the same dismissal twice; a stale
        // controller must not dismiss or release a newly rebuilt presentation.
        if (!ownsDismissalController(native) || presentation.phase != NativePresentationState.Phase.Presented) return
        val notify = !presentation.disposed && !actionChosen
        presentation.dismissedInteractively()
        notifyDismiss = false
        rebuild = false
        clearController()
        NativePresentationQueue.release(parentUIViewController, this)
        if (notify) onDismissRequest()
    }

    private fun getController(): UIAlertController = controller ?: createController().also { controller = it }

    private fun createController(): UIAlertController {
        val structure = iosProperties.structure()
        controllerStructure = structure
        actionChosen = false
        return UIAlertController.alertControllerWithTitle(iosProperties.title.ifEmpty { null }, iosProperties.text.ifEmpty { null },
            iosProperties.style.toUIAlertControllerStyle()).apply {
            iosProperties.actions.forEachIndexed { index, descriptor ->
                addAction(UIAlertAction.actionWithTitle(descriptor.title, descriptor.style.toUIAlertActionStyle()) {
                    activateAction(index, structure)
                })
            }
            if (iosProperties.style == AlertDialogIosStyle.Alert) {
                val fieldCount = iosProperties.textFields.size
                iosProperties.textFields.forEachIndexed { index, descriptor ->
                    addTextFieldWithConfigurationHandler { field ->
                        if (field != null) {
                            val target = object : NSObject() {
                                @ObjCAction fun textFieldDidChange(sender: UITextField) {
                                    if (!presentation.disposed && iosProperties.structure() == structure) {
                                        iosProperties.textFields.getOrNull(index)?.onValueChange?.invoke(sender.text.orEmpty())
                                    }
                                }
                            }
                            textFieldTargets.add(field to target)
                            field.text = descriptor.initialValue
                            field.placeholder = descriptor.placeholder
                            field.keyboardType = descriptor.keyboardType.toUIKeyboardType()
                            field.setSecureTextEntry(descriptor.isSecure)
                            if (descriptor.isSecure ||
                                descriptor.keyboardType == io.github.nativra.ui.uikit.IosKeyboardType.EmailAddress ||
                                descriptor.keyboardType == io.github.nativra.ui.uikit.IosKeyboardType.URL
                            ) {
                                field.autocorrectionType = UITextAutocorrectionType.UITextAutocorrectionTypeNo
                                field.autocapitalizationType = UITextAutocapitalizationType.UITextAutocapitalizationTypeNone
                            }
                            field.returnKeyType = if (index < fieldCount - 1) {
                                UIReturnKeyType.UIReturnKeyNext
                            } else {
                                UIReturnKeyType.UIReturnKeyDone
                            }
                            field.addTarget(target, textFieldChangeSelector, UIControlEventEditingChanged)
                        }
                    }
                }
            }
            if (iosProperties.severity == AlertDialogIosSeverity.Critical) setSeverity(UIAlertControllerSeverityCritical)
            if (iosProperties.style == AlertDialogIosStyle.ActionSheet) {
                popoverPresentationController?.apply {
                    delegate = presentationDelegate
                    ownedPopover = this
                    popoverAnchor.resolveFor(parentUIViewController)?.let { applyPopoverAnchor(this, it) }
                }
            }
        }
    }

    /** Fetch callbacks from the latest descriptor only if native structure still matches. */
    internal fun activateAction(index: Int, expectedStructure: List<Any>? = controllerStructure) {
        requireMain()
        if (presentation.disposed || actionChosen || expectedStructure != iosProperties.structure()) return
        val action = iosProperties.actions.getOrNull(index)?.takeIf { it.enabled } ?: return
        actionChosen = true
        controller?.takeIf { it.preferredStyle == UIAlertControllerStyleActionSheet }?.modalInPresentation = false
        notifyDismiss = false
        presentation.request(false)
        pump()
        action.onClick()
    }

    internal fun updateDialogProperties() {
        requireMain()
        val viewController = controller ?: return
        if (controllerStructure != iosProperties.structure()) {
            rebuild = true
            presentation.request(false)
            pump()
            return
        }
        viewController.title = iosProperties.title.ifEmpty { null }
        viewController.message = iosProperties.text.ifEmpty { null }
        viewController.applyLayoutDirection(layoutDirection)
        isDark?.let { viewController.applyTheme(it) }
        viewController.modalInPresentation = !properties.dismissOnClickOutside &&
            !(actionChosen && viewController.preferredStyle == UIAlertControllerStyleActionSheet)
        viewController.setPreferredAction(null)
        iosProperties.actions.forEachIndexed { index, descriptor ->
            (viewController.actions.getOrNull(index) as? UIAlertAction)?.let {
                it.enabled = descriptor.enabled
                if (descriptor.isPreferred) viewController.setPreferredAction(it)
            }
        }
        val nativeFields = viewController.textFields
        if (nativeFields != null && iosProperties.style == AlertDialogIosStyle.Alert) {
            iosProperties.textFields.forEachIndexed { index, descriptor ->
                (nativeFields.getOrNull(index) as? UITextField)?.let { field ->
                    if (field.placeholder != descriptor.placeholder) {
                        field.placeholder = descriptor.placeholder
                    }
                    if (field.isSecureTextEntry() != descriptor.isSecure) {
                        field.setSecureTextEntry(descriptor.isSecure)
                    }
                }
            }
        }
        if (presentation.phase == NativePresentationState.Phase.Presented) {
            configureActionSheetPresentation(viewController)
        }
        refreshPopoverAnchor()
    }

    private fun configureActionSheetPresentation(viewController: UIAlertController) {
        if (viewController.preferredStyle != UIAlertControllerStyleActionSheet) return
        val current = viewController.presentationController ?: return
        if (!ownsNativeController(current)) return
        ownedPresentationController?.let { previous ->
            if (previous.objcPtr() != current.objcPtr() &&
                previous.objcPtr() != ownedPopover?.objcPtr() && hasOwnedDelegate(previous)
            ) previous.delegate = null
        }
        ownedPresentationController = current
        current.delegate = presentationDelegate
    }

    /** User/outside dismissal request, unlike [dispose]. */
    @ObjCAction
    fun dismiss() {
        requireMain()
        if (presentation.disposed || actionChosen || presentation.phase == NativePresentationState.Phase.Hidden) return
        notifyDismiss = true
        presentation.request(false)
        pump()
    }

    @ObjCAction
    fun onOutsideTap(sender: UITapGestureRecognizer) {
        requireMain()
        if (!properties.dismissOnClickOutside) return
        val view = controller?.view ?: return
        if (!CGRectContainsPoint(view.bounds, sender.locationInView(view))) dismiss()
    }

    fun showAlertDialog() {
        requireMain()
        presentation.request(true)
        pump()
    }

    /** Retains a terminal hide request even if UIKit is still presenting. */
    internal fun dispose() {
        requireMain()
        notifyDismiss = false
        rebuild = false
        onDismissRequest = {}
        popoverAnchor = null
        presentation.dispose()
        if (NativePresentationQueue.cancelWaiting(parentUIViewController, this)) {
            check(presentation.cancelQueuedPresentation())
            clearController()
        }
        pump()
        if (controller == null && presentation.phase == NativePresentationState.Phase.Hidden) {
            releasePresentationDelegate()
        }
    }

    private fun releasePresentationDelegate() {
        presentationDelegate?.releaseCallbacks()
        presentationDelegate = null
    }

    private fun pump() {
        if (!presentation.requestedVisible &&
            presentation.phase == NativePresentationState.Phase.Presenting &&
            NativePresentationQueue.cancelWaiting(parentUIViewController, this)) {
            check(presentation.cancelQueuedPresentation())
            val shouldNotify = notifyDismiss && !presentation.disposed && !actionChosen
            notifyDismiss = false
            clearController()
            if (rebuild && !presentation.disposed) {
                rebuild = false
                presentation.request(true)
            }
            if (shouldNotify) onDismissRequest()
        }
        val transition = presentation.nextTransition() ?: return
        val viewController = getController()
        if (transition.visible) {
            updateDialogProperties()
            NativePresentationQueue.acquire(parentUIViewController, this) {
                // A queued owner's original bounds/anchor may have changed before admission.
                refreshPopoverAnchor()
                val canPresent = parentUIViewController.viewIfLoaded?.window != null &&
                    parentUIViewController.presentedViewController == null
                if (!canPresent) {
                    // Fail closed without deadlocking NativePresentationQueue if UIKit would
                    // silently ignore presentViewController and never invoke its completion block.
                    presentation.complete(transition)
                    presentation.dismissedInteractively()
                    clearController()
                    NativePresentationQueue.release(parentUIViewController, this)
                    return@acquire
                }
                parentUIViewController.presentViewController(viewController, iosProperties.animated) {
                    if (presentation.complete(transition)) {
                        configureActionSheetPresentation(viewController)
                        if (viewController.preferredStyle == UIAlertControllerStyleAlert) {
                            outsideTap = UITapGestureRecognizer(this, sel_registerName("onOutsideTap:")).also {
                                it.cancelsTouchesInView = false
                                viewController.view.superview?.addGestureRecognizer(it)
                            }
                        }
                        pump()
                    }
                }
            }
        } else {
            val finishDismiss = {
                if (presentation.complete(transition)) {
                    val shouldNotify = notifyDismiss && !presentation.disposed && !actionChosen
                    notifyDismiss = false
                    clearController()
                    NativePresentationQueue.release(parentUIViewController, this)
                    if (rebuild && !presentation.disposed) {
                        rebuild = false
                        presentation.request(true)
                    }
                    if (shouldNotify) onDismissRequest()
                    pump()
                }
            }
            val alreadyDismissed = viewController.presentingViewController == null &&
                parentUIViewController.presentedViewController?.objcPtr() != viewController.objcPtr()
            if (alreadyDismissed) {
                // UIKit already self-dismissed the alert (e.g. during UIAlertAction tap);
                // calling dismissViewControllerAnimated would skip completion and deadlock the queue.
                dispatch_async(dispatch_get_main_queue()) { finishDismiss() }
            } else {
                viewController.dismissViewControllerAnimated(iosProperties.animated, completion = finishDismiss)
            }
        }
    }

    private fun clearController() {
        outsideTap?.let { it.view?.removeGestureRecognizer(it) }
        outsideTap = null
        ownedPopover?.let { popover ->
            if (hasOwnedDelegate(popover)) {
                clearPopoverAnchor(popover)
                popover.delegate = null
            }
        }
        ownedPresentationController?.let { if (hasOwnedDelegate(it)) it.delegate = null }
        ownedPresentationController = null
        ownedPopover = null
        ownedAnchorView = null
        ownedAnchorBarButton = null
        textFieldTargets.forEach { (field, target) ->
            field.removeTarget(target, textFieldChangeSelector, UIControlEventEditingChanged)
        }
        textFieldTargets.clear()
        controller = null
        controllerStructure = null
        if (presentation.disposed) {
            releasePresentationDelegate()
        }
    }

    private fun ownsPopover(popover: UIPopoverPresentationController): Boolean {
        val owned = ownedPopover ?: return false
        return owned.objcPtr() == popover.objcPtr() && ownsNativeController(popover) &&
            hasOwnedDelegate(popover)
    }

    private fun refreshPopoverAnchor() {
        val popover = ownedPopover ?: return
        if (!ownsPopover(popover) || presentation.disposed) return
        val anchor = popoverAnchor.resolveFor(parentUIViewController)
        if (anchor != null) applyPopoverAnchor(popover, anchor) else clearPopoverAnchor(popover)
    }

    private fun clearPopoverAnchor(popover: UIPopoverPresentationController) {
        ownedAnchorView?.let { if (it.objcPtr() == popover.sourceView?.objcPtr()) popover.sourceView = null }
        ownedAnchorBarButton?.let { if (it.objcPtr() == popover.barButtonItem?.objcPtr()) popover.barButtonItem = null }
        ownedAnchorView = null
        ownedAnchorBarButton = null
    }

    private fun applyPopoverAnchor(popover: UIPopoverPresentationController, anchor: ResolvedAlertPopoverAnchor) {
        when (anchor) {
            is ResolvedAlertPopoverAnchor.ViewRect -> {
                popover.barButtonItem = null
                popover.sourceView = anchor.view
                popover.sourceRect = anchor.rect
                popover.permittedArrowDirections = anchor.arrows
                ownedAnchorView = anchor.view
                ownedAnchorBarButton = null
            }
            is ResolvedAlertPopoverAnchor.BarButton -> {
                popover.sourceView = null
                popover.barButtonItem = anchor.item
                popover.permittedArrowDirections = anchor.arrows
                ownedAnchorView = null
                ownedAnchorBarButton = anchor.item
            }
        }
    }

    companion object {
        fun AlertDialogIosActionStyle.toUIAlertActionStyle(): UIAlertActionStyle = when (this) {
            AlertDialogIosActionStyle.Default -> UIAlertActionStyleDefault
            AlertDialogIosActionStyle.Cancel -> UIAlertActionStyleCancel
            AlertDialogIosActionStyle.Destructive -> UIAlertActionStyleDestructive
        }
        fun AlertDialogIosStyle.toUIAlertControllerStyle(): UIAlertControllerStyle = when (this) {
            AlertDialogIosStyle.ActionSheet -> UIAlertControllerStyleActionSheet
            AlertDialogIosStyle.Alert -> UIAlertControllerStyleAlert
        }
        fun AlertDialogIosAction.toUIAlertAction(): UIAlertAction = UIAlertAction.actionWithTitle(
            title, style.toUIAlertActionStyle(), handler = { onClick() },
        )
    }
}

private class AlertPresentationDelegate(
    private var onShouldDismiss: ((UIPresentationController) -> Boolean)?,
    private var onDidDismiss: ((UIPresentationController) -> Unit)?,
    private var onPreparePopover: ((UIPopoverPresentationController) -> Unit)?,
    private var onRepositionPopover: (
        (UIPopoverPresentationController, CPointer<CGRect>?, CPointer<ObjCObjectVar<UIView?>>?) -> Unit
    )?,
) : NSObject(), UIPopoverPresentationControllerDelegateProtocol {
    override fun presentationControllerShouldDismiss(presentationController: UIPresentationController): Boolean =
        onShouldDismiss?.invoke(presentationController) ?: false

    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
        onDidDismiss?.invoke(presentationController)
    }

    override fun popoverPresentationControllerShouldDismissPopover(
        popoverPresentationController: UIPopoverPresentationController,
    ): Boolean = onShouldDismiss?.invoke(popoverPresentationController) ?: false

    override fun popoverPresentationControllerDidDismissPopover(
        popoverPresentationController: UIPopoverPresentationController,
    ) {
        onDidDismiss?.invoke(popoverPresentationController)
    }

    override fun prepareForPopoverPresentation(popoverPresentationController: UIPopoverPresentationController) {
        onPreparePopover?.invoke(popoverPresentationController)
    }

    override fun popoverPresentationController(
        popoverPresentationController: UIPopoverPresentationController,
        willRepositionPopoverToRect: CPointer<CGRect>?,
        inView: CPointer<ObjCObjectVar<UIView?>>?,
    ) {
        onRepositionPopover?.invoke(popoverPresentationController, willRepositionPopoverToRect, inView)
    }

    fun releaseCallbacks() {
        onShouldDismiss = null
        onDidDismiss = null
        onPreparePopover = null
        onRepositionPopover = null
    }
}
