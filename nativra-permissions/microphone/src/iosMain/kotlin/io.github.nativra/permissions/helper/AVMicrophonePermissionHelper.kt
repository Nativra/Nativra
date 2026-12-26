// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.AVFoundation.*
import platform.Foundation.NSBundle

internal fun microphoneUsageDescriptionConfigured(bundle: NSBundle = NSBundle.mainBundle): Boolean =
    hasUsageDescription("NSMicrophoneUsageDescription", bundle = bundle)

internal class AVMicrophonePermissionHelper(
    private val type: AVMediaType,
    private val authorization: () -> MicrophoneAuthorization = { microphoneAuthorization(type) },
    private val requestAccess: ((Boolean) -> Unit) -> Unit = { callback ->
        AVCaptureDevice.requestAccessForMediaType(type, callback)
    },
    private val isConfigured: () -> Boolean = ::microphoneUsageDescriptionConfigured,
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
) : PermissionSnapshotHelper {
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
                requestAccess { granted ->
                    dispatch { onPermissionResult(granted) }
                }
            }
        }
    }

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            onResult(microphoneSnapshot(authorization()).withOutcome(outcome))
        }
    }
}

private fun microphoneAuthorization(type: AVMediaType): MicrophoneAuthorization =
    when (AVCaptureDevice.authorizationStatusForMediaType(type)) {
        AVAuthorizationStatusAuthorized -> MicrophoneAuthorization.Authorized
        AVAuthorizationStatusNotDetermined -> MicrophoneAuthorization.NotDetermined
        AVAuthorizationStatusDenied -> MicrophoneAuthorization.Denied
        AVAuthorizationStatusRestricted -> MicrophoneAuthorization.Restricted
        else -> MicrophoneAuthorization.Unknown
    }
