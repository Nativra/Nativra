// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import platform.EventKit.*
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice

/** objectForInfoDictionaryKey also resolves localized InfoPlist.strings, unlike the raw infoDictionary. */
internal fun calendarUsageDescriptionConfigured(kind: CalendarRequestKind, bundle: NSBundle = NSBundle.mainBundle): Boolean =
    calendarUsageDescriptionValid(bundle.objectForInfoDictionaryKey(calendarUsageDescriptionKey(kind)))

/** Internal dispatch seam; implementations report errors as a boolean without exposing native details. */
internal interface CalendarEventStore {
    fun authorization(): CalendarAuthorization
    fun request(kind: CalendarRequestKind, completion: (granted: Boolean, failed: Boolean) -> Unit)
}

private class DefaultCalendarEventStore : CalendarEventStore {
    // First resolved on main. Each request below retains the store until its native callback.
    private val store by lazy { EKEventStore() }

    override fun authorization(): CalendarAuthorization =
        when (EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)) {
            EKAuthorizationStatusAuthorized -> CalendarAuthorization.Full
            EKAuthorizationStatusWriteOnly -> CalendarAuthorization.WriteOnly
            EKAuthorizationStatusNotDetermined -> CalendarAuthorization.NotDetermined
            EKAuthorizationStatusDenied -> CalendarAuthorization.Denied
            EKAuthorizationStatusRestricted -> CalendarAuthorization.Restricted
            else -> CalendarAuthorization.Unknown
        }

    override fun request(kind: CalendarRequestKind, completion: (Boolean, Boolean) -> Unit) {
        RetainedEventKitRequest(store, completion).start(kind)
    }
}

/** The native completion retains this owner even when a direct caller drops its helper. */
private class RetainedEventKitRequest(
    private var store: EKEventStore?,
    private var completion: ((Boolean, Boolean) -> Unit)?,
) {
    fun start(kind: CalendarRequestKind) {
        val requestStore = checkNotNull(store)
        val callback: (Boolean, platform.Foundation.NSError?) -> Unit = { granted, error ->
            runOnPermissionMainThread { finish(granted, error != null) }
        }
        when (kind) {
            CalendarRequestKind.Legacy -> requestStore.requestAccessToEntityType(EKEntityType.EKEntityTypeEvent, callback)
            CalendarRequestKind.FullAccess -> requestStore.requestFullAccessToEventsWithCompletion(callback)
            CalendarRequestKind.WriteOnly -> requestStore.requestWriteOnlyAccessToEventsWithCompletion(callback)
        }
    }

    private fun finish(granted: Boolean, failed: Boolean) {
        val callback = completion ?: return
        completion = null
        try {
            callback(granted, failed)
        } finally {
            store = null
        }
    }
}

internal class CalendarPermissionHelper(
    private val mode: CalendarAccessMode = CalendarAccessMode.Read,
    private val native: CalendarEventStore = DefaultCalendarEventStore(),
    private val majorVersion: () -> Int? = { UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() },
    private val configured: (CalendarRequestKind) -> Boolean = { calendarUsageDescriptionConfigured(it) },
) : PermissionSnapshotHelper, PermissionLifecycleHelper {
    private var disposed = false
    private var outcome: PermissionRequestOutcome? = null

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        // Direct helper callers, not only the Compose backend, must never race outcome/key/native dispatch.
        runOnPermissionMainThread {
            if (disposed) return@runOnPermissionMainThread
            outcome = null
            handleLaunchPermissionRequest(onPermissionResult) {
                val major = majorVersion()?.takeIf { it > 0 }
                val kind = major?.let { calendarRequestKind(it, mode) }
                // A missing/blank/wrongly typed purpose string can fail in native privacy code, outside Kotlin exceptions.
                // Fail before invoking EventKit; do not silently substitute a broader or a legacy permission request.
                if (kind == null || !configured(kind)) {
                    outcome = PermissionRequestOutcome.ConfigurationError
                    onPermissionResult(false)
                    return@handleLaunchPermissionRequest
                }
                var answered = false
                native.request(kind) { granted, failed ->
                    runOnPermissionMainThread complete@ {
                        if (disposed || answered) return@complete
                        answered = true
                        outcome = if (failed) PermissionRequestOutcome.Failed
                            else if (granted) PermissionRequestOutcome.Granted else PermissionRequestOutcome.Denied
                        onPermissionResult(granted && !failed)
                    }
                }
            }
        }
    }

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        runOnPermissionMainThread {
            if (disposed) return@runOnPermissionMainThread
            val snapshot = calendarSnapshot(native.authorization(), mode)
            onResult(snapshot.withOutcome(outcome))
        }
    }
    override fun dispose() = runOnPermissionMainThread { disposed = true }
}
