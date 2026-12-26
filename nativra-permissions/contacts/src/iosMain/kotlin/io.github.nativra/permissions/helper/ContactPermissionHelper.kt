// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.Contacts.*
import platform.Foundation.NSBundle
import platform.Foundation.NSError

internal fun contactsUsageDescriptionConfigured(bundle: NSBundle = NSBundle.mainBundle): Boolean =
    hasUsageDescription("NSContactsUsageDescription", bundle = bundle)

internal class ContactPermissionHelper(
    private val authorization: () -> ContactAuthorization = ::currentContactAuthorization,
    private val requestAccess: (((Boolean, NSError?) -> Unit) -> Unit)? = null,
    private val isConfigured: () -> Boolean = ::contactsUsageDescriptionConfigured,
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
) : PermissionSnapshotHelper {
    private val store by lazy { CNContactStore() }
    private var outcome: PermissionRequestOutcome? = null

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        dispatch {
            outcome = null
            handleLaunchPermissionRequest(onPermissionResult) {
                if (!isConfigured()) {
                    outcome = PermissionRequestOutcome.ConfigurationError
                    onPermissionResult(false)
                    return@handleLaunchPermissionRequest
                }
                val invokeRequest = requestAccess ?: { completion ->
                    store.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts, completion)
                }
                invokeRequest { granted, error ->
                    dispatch {
                        if (error != null) {
                            // Apple passes CNErrorCodeAuthorizationDenied (code 100 in CNErrorDomain)
                            // on ordinary user denial. Inspect the live authorization status so user
                            // denial / restriction is not misclassified as PermissionRequestOutcome.Failed.
                            outcome = when (authorization()) {
                                ContactAuthorization.Denied -> PermissionRequestOutcome.Denied
                                ContactAuthorization.Restricted -> PermissionRequestOutcome.Restricted
                                else -> if (error.domain == CNErrorDomain && error.code == 100L) {
                                    PermissionRequestOutcome.Denied
                                } else {
                                    PermissionRequestOutcome.Failed
                                }
                            }
                            onPermissionResult(false)
                        } else {
                            getPermissionSnapshot { onPermissionResult(granted && it.status.isGranted) }
                        }
                    }
                }
            }
        }
    }

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            onResult(contactSnapshot(authorization()).withOutcome(outcome))
        }
    }
}

private fun currentContactAuthorization(): ContactAuthorization =
    when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
        CNAuthorizationStatusAuthorized -> ContactAuthorization.Full
        CNAuthorizationStatusLimited -> ContactAuthorization.Limited
        CNAuthorizationStatusNotDetermined -> ContactAuthorization.NotDetermined
        CNAuthorizationStatusDenied -> ContactAuthorization.Denied
        CNAuthorizationStatusRestricted -> ContactAuthorization.Restricted
        else -> ContactAuthorization.Unknown
    }
