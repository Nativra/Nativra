// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.Foundation.NSBundle
import platform.Photos.*
import platform.UIKit.UIDevice

internal fun galleryUsageDescriptionConfigured(bundle: NSBundle = NSBundle.mainBundle): Boolean =
    hasUsageDescription("NSPhotoLibraryUsageDescription", bundle = bundle)

internal class GalleryPermissionHelper(
    private val authorization: () -> GalleryAuthorization = ::currentGalleryAuthorization,
    private val requestAccess: ((GalleryAuthorization) -> Unit) -> Unit = ::requestGalleryAuthorization,
    private val isConfigured: () -> Boolean = ::galleryUsageDescriptionConfigured,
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
                requestAccess { resolved ->
                    dispatch { onPermissionResult(gallerySnapshot(resolved).status.isGranted) }
                }
            }
        }
    }

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            onResult(gallerySnapshot(authorization()).withOutcome(outcome))
        }
    }
}

private fun usesModernPhotoLibraryAccess(): Boolean =
    (UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0) >= 14

private fun currentGalleryAuthorization(): GalleryAuthorization {
    val current = if (usesModernPhotoLibraryAccess()) {
        PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)
    } else {
        PHPhotoLibrary.authorizationStatus()
    }
    return galleryAuthorizationFromPlatform(current)
}

private fun requestGalleryAuthorization(onResolved: (GalleryAuthorization) -> Unit) {
    val completion: (PHAuthorizationStatus) -> Unit = { onResolved(galleryAuthorizationFromPlatform(it)) }
    if (usesModernPhotoLibraryAccess()) {
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite, completion)
    } else {
        PHPhotoLibrary.requestAuthorization(completion)
    }
}

private fun galleryAuthorizationFromPlatform(status: PHAuthorizationStatus) = when (status) {
    PHAuthorizationStatusAuthorized -> GalleryAuthorization.Full
    PHAuthorizationStatusLimited -> GalleryAuthorization.Limited
    PHAuthorizationStatusNotDetermined -> GalleryAuthorization.NotDetermined
    PHAuthorizationStatusDenied -> GalleryAuthorization.Denied
    PHAuthorizationStatusRestricted -> GalleryAuthorization.Restricted
    else -> GalleryAuthorization.Unknown
}
