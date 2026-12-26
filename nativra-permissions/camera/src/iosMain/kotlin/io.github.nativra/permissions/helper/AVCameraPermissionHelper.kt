// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.AVFoundation.*
import platform.Foundation.NSBundle

internal fun cameraUsageDescriptionConfigured(bundle: NSBundle = NSBundle.mainBundle): Boolean =
    hasUsageDescription("NSCameraUsageDescription", bundle = bundle)

internal class AVCameraPermissionHelper(
    private val type: AVMediaType,
    private val authorization: () -> CameraAuthorization = { cameraAuthorization(type) },
    private val requestAccess: ((Boolean) -> Unit) -> Unit = { callback ->
        AVCaptureDevice.requestAccessForMediaType(type, callback)
    },
    private val isConfigured: () -> Boolean = ::cameraUsageDescriptionConfigured,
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
            onResult(cameraSnapshot(authorization()).withOutcome(outcome))
        }
    }
}

private fun cameraAuthorization(type: AVMediaType): CameraAuthorization =
    when (AVCaptureDevice.authorizationStatusForMediaType(type)) {
        AVAuthorizationStatusAuthorized -> CameraAuthorization.Authorized
        AVAuthorizationStatusNotDetermined -> CameraAuthorization.NotDetermined
        AVAuthorizationStatusDenied -> CameraAuthorization.Denied
        AVAuthorizationStatusRestricted -> CameraAuthorization.Restricted
        else -> CameraAuthorization.Unknown
    }
