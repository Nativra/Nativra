@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.permissions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.ObjCSignatureOverride
import platform.Contacts.CNContact
import platform.Contacts.CNContactEmailAddressesKey
import platform.Contacts.CNContactFormatter
import platform.Contacts.CNContactFormatterStyle.CNContactFormatterStyleFullName
import platform.Contacts.CNContactPhoneNumbersKey
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNPhoneNumber
import platform.ContactsUI.CNContactPickerDelegateProtocol
import platform.ContactsUI.CNContactPickerViewController
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIPresentationController
import platform.UIKit.UIViewController
import platform.UIKit.presentationController
import platform.darwin.NSObject
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

@Composable
actual fun rememberContactPickerLauncher(onResult: (ContactPickerResult) -> Unit): ContactPickerLauncher {
    val presenter = LocalUIViewController.current
    val callback by rememberUpdatedState(onResult)
    val launcher = remember(presenter) { IosContactPickerLauncher(presenter) { callback(it) } }
    DisposableEffect(launcher) { onDispose { launcher.dispose() } }
    return launcher
}

internal class IosContactPickerLauncher(
    presenter: UIViewController,
    private val canPresent: () -> Boolean = {
        presenter.viewIfLoaded?.window != null && presenter.presentedViewController == null &&
            !presenter.isBeingDismissed() && !presenter.isBeingPresented()
    },
    private val present: (CNContactPickerViewController, () -> Unit) -> Unit = { picker, completion ->
        presenter.presentViewController(picker, animated = true, completion = completion)
    },
    scheduleCheck: (() -> Unit) -> Unit = ::scheduleContactPickerCheck,
    private val hasPresenter: (CNContactPickerViewController) -> Boolean = { it.presentingViewController != null },
    private val hasWindow: (CNContactPickerViewController) -> Boolean = { it.viewIfLoaded?.window != null },
    private val dismiss: (CNContactPickerViewController, Boolean, (() -> Unit)?) -> Unit = { picker, animated, completion ->
        picker.dismissViewControllerAnimated(animated, completion)
    },
    onResult: (ContactPickerResult) -> Unit,
) : ContactPickerLauncher {
    override val capabilities = ContactPickerCapabilities(canPickContact = true)
    private val controller = ContactPickerPresentationController(canPresent, scheduleCheck, onResult)

    override fun launch() = onContactPickerMain { controller.launch { PickerPresentation() } }

    fun dispose() = onContactPickerMain { controller.dispose() }

    private inner class PickerPresentation : ContactPickerPresentationController.Presentation {
        private val picker = CNContactPickerViewController()
        private var observedController: UIPresentationController? = null
        // Separate non-inner NSObject delegate whose Kotlin callbacks are cleared on
        // dismissal/disposal, breaking the Kotlin <-> ObjC retain cycle that would
        // otherwise leak CNContactPickerViewController and the host UIViewController.
        private var delegate: ContactPickerNativeDelegate? = ContactPickerNativeDelegate(
            onDismissed = { controller.didDismiss(this@PickerPresentation) },
            onCancelled = { controller.finish(this@PickerPresentation, ContactPickerResult.Cancelled) },
            onContactSelected = { contact ->
                if (!controller.canFinish(this@PickerPresentation)) return@ContactPickerNativeDelegate
                val result = try {
                    ContactPickerResult.Success(contact.toPickedContact())
                } catch (failure: Exception) {
                    ContactPickerResult.Error("Could not read the selected contact", failure)
                }
                controller.finish(this@PickerPresentation, result)
            },
        )

        override val hasPresenter: Boolean get() = this@IosContactPickerLauncher.hasPresenter(picker)
        override val hasWindow: Boolean get() = this@IosContactPickerLauncher.hasWindow(picker)
        override val isBeingDismissed: Boolean get() = picker.isBeingDismissed()

        override fun present(completion: () -> Unit) {
            picker.delegate = delegate
            this@IosContactPickerLauncher.present(picker, completion)
        }

        override fun observeDismissal() {
            val presentationController = picker.presentationController ?: return
            if (observedController === presentationController) return
            observedController?.delegate = null
            presentationController.delegate = delegate
            observedController = presentationController
        }

        override fun clearDelegates() {
            picker.delegate = null
            observedController?.delegate = null
            observedController = null
            delegate?.detach()
            delegate = null
        }

        override fun dismiss(animated: Boolean, completion: (() -> Unit)?) {
            this@IosContactPickerLauncher.dismiss(picker, animated, completion)
        }
    }
}

private class ContactPickerNativeDelegate(
    private var onDismissed: (() -> Unit)?,
    private var onCancelled: (() -> Unit)?,
    private var onContactSelected: ((CNContact) -> Unit)?,
) : NSObject(), CNContactPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
    fun detach() {
        onDismissed = null
        onCancelled = null
        onContactSelected = null
    }

    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
        onDismissed?.invoke()
    }

    override fun contactPickerDidCancel(picker: CNContactPickerViewController) {
        onCancelled?.invoke()
    }

    @ObjCSignatureOverride
    override fun contactPicker(picker: CNContactPickerViewController, didSelectContact: CNContact) {
        onContactSelected?.invoke(didSelectContact)
    }
}

internal fun CNContact.toPickedContact(): PickedContact {
    val nameKeys = CNContactFormatter.descriptorForRequiredKeysForStyle(CNContactFormatterStyleFullName)
    return PickedContact(
        id = identifier,
        displayName = if (areKeysAvailable(listOf(nameKeys))) {
            CNContactFormatter.stringFromContact(this, CNContactFormatterStyleFullName)
        } else null,
        phoneNumbers = if (isKeyAvailable(CNContactPhoneNumbersKey)) {
            phoneNumbers.mapNotNull { ((it as? CNLabeledValue)?.value as? CNPhoneNumber)?.stringValue }.distinct()
        } else emptyList(),
        emails = if (isKeyAvailable(CNContactEmailAddressesKey)) {
            emailAddresses.mapNotNull {
                when (val value: Any? = (it as? CNLabeledValue)?.value) {
                    is String -> value
                    is NSString -> value.toString()
                    else -> null
                }
            }.distinct()
        } else emptyList(),
    )
}

private fun scheduleContactPickerCheck(action: () -> Unit) {
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 2_000_000_000), dispatch_get_main_queue()) { action() }
}

private fun onContactPickerMain(action: () -> Unit) {
    if (NSThread.isMainThread) action() else dispatch_async(dispatch_get_main_queue()) { action() }
}
