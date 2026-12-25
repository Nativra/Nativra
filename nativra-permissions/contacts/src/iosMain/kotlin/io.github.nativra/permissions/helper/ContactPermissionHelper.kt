// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import platform.Contacts.*

internal class ContactPermissionHelper : PermissionSnapshotHelper {
    private val store by lazy { CNContactStore() }
    private var outcome: PermissionRequestOutcome? = null

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        outcome = null
        handleLaunchPermissionRequest(onPermissionResult) {
            store.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { granted, error ->
                runOnPermissionMainThread {
                    val status = CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)
                    if (error != null) {
                        // Apple passes CNErrorCodeAuthorizationDenied (code 100 in CNErrorDomain)
                        // on ordinary user denial. Inspect the live authorization status so user
                        // denial / restriction is not misclassified as PermissionRequestOutcome.Failed.
                        outcome = when (status) {
                            CNAuthorizationStatusDenied -> PermissionRequestOutcome.Denied
                            CNAuthorizationStatusRestricted -> PermissionRequestOutcome.Restricted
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
    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        val authorization = when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
            CNAuthorizationStatusAuthorized -> ContactAuthorization.Full
            CNAuthorizationStatusLimited -> ContactAuthorization.Limited
            CNAuthorizationStatusNotDetermined -> ContactAuthorization.NotDetermined
            CNAuthorizationStatusDenied -> ContactAuthorization.Denied
            CNAuthorizationStatusRestricted -> ContactAuthorization.Restricted
            else -> ContactAuthorization.Unknown
        }
        val snapshot = contactSnapshot(authorization)
        onResult(snapshot.copy(details = snapshot.details.copy(lastRequest = outcome)))
    }
}
