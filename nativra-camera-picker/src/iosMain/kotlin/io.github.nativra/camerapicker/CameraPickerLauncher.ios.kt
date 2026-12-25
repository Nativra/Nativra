// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.camerapicker

import androidx.compose.runtime.*
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.nativra.io.KmpFile
import kotlinx.coroutines.*
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** A stable owner survives callback recomposition and retains the complete active operation. */
internal class CameraPickerLauncherIosImpl(
    private val viewController: UIViewController,
    private val options: () -> CameraPickerOptions,
    private val isSourceTypeAvailable: (UIImagePickerControllerSourceType) -> Boolean =
        UIImagePickerController.Companion::isSourceTypeAvailable,
    private val privacyUsageDescription: (String) -> String? = { key ->
        NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String
    },
    private val cameraAuthorizationStatus: () -> Long = {
        AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
    },
    private val onResult: (CameraPickerResult) -> Unit,
) : CameraPickerLauncher {
    private class Request(val options: CameraPickerOptions) {
        var picker: UIImagePickerController? = null
        var delegate: NSObject? = null
        var job: Job? = null
        var processing = false
        // UIKit's void present call is not its completion. Keep this request's native leases
        // until the official completion, including when composition disposal arrives first.
        var presentationCompleted = false
        var dismissalStarted = false
        var dismissAnimated = true
        var afterDismissal: (() -> Unit)? = null
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var active: Request? = null
    private var disposed = false

    override fun launch() = onCameraMain {
        if (disposed) return@onCameraMain
        if (active != null) { onResult(CameraPickerResult.Busy); return@onCameraMain }
        if (viewController.presentedViewController != null || viewController.view.window == null) {
            onResult(CameraPickerResult.Failed(CameraFailureReason.Launch, "Camera presenter is not available or already presenting"))
            return@onCameraMain
        }
        val currentOptions = options()
        val source = when {
            isSourceTypeAvailable(UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera) ->
                UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
            currentOptions.iosPhotoLibraryFallback && isSourceTypeAvailable(UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypePhotoLibrary) ->
                UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypePhotoLibrary
            else -> { onResult(CameraPickerResult.Unavailable("No camera or allowed photo-library fallback is available")); return@onCameraMain }
        }
        val usesCamera = source == UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
        val privacyKey = if (usesCamera) "NSCameraUsageDescription" else "NSPhotoLibraryUsageDescription"
        if (privacyUsageDescription(privacyKey).isNullOrBlank()) {
            onResult(CameraPickerResult.Failed(CameraFailureReason.Configuration, "The host must provide $privacyKey"))
            return@onCameraMain
        }
        if (usesCamera) {
            val authorization = cameraAuthorizationStatus()
            if (authorization == AVAuthorizationStatusDenied || authorization == AVAuthorizationStatusRestricted) {
                onResult(CameraPickerResult.Failed(CameraFailureReason.Permission, "Camera access is denied or restricted"))
                return@onCameraMain
            }
        }
        // UIKit construction, delegate assignment and presentation all happen on Main, not only present().
        val request = Request(currentOptions)
        val picker = UIImagePickerController().apply { sourceType = source; allowsEditing = false }
        val delegate = object : NSObject(),
            UIImagePickerControllerDelegateProtocol,
            UINavigationControllerDelegateProtocol,
            UIAdaptivePresentationControllerDelegateProtocol {
            override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, Any?>) = onCameraMain {
                if (active !== request || request.processing) return@onCameraMain
                request.processing = true // Claim every terminal input, including a missing image.
                val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
                if (image == null) {
                    finish(request, CameraPickerResult.Failed(CameraFailureReason.Io, "Camera returned no original image"))
                    return@onCameraMain
                }
                // Dismiss before expensive encoding; retain the UIImage, not a live camera UI, in the job.
                dismissOwned(request, true) {
                    if (disposed || active !== request) return@dismissOwned
                    encodeImage(request, image)
                }
            }
            override fun imagePickerControllerDidCancel(picker: UIImagePickerController) = onCameraMain {
                if (active !== request || request.processing) return@onCameraMain
                request.processing = true
                finish(request, CameraPickerResult.Cancelled)
            }
            override fun presentationControllerDidDismiss(presentationController: UIPresentationController) = onCameraMain {
                if (active !== request || request.processing) return@onCameraMain
                request.processing = true
                // Sheet was already interactively swiped away by UIKit; clear native handles
                // directly without issuing a redundant dismissViewControllerAnimated call.
                active = null
                request.picker?.presentationController?.delegate = null
                request.picker?.delegate = null
                request.picker = null
                request.delegate = null
                if (!disposed) onResult(CameraPickerResult.Cancelled)
            }
        }
        request.picker = picker
        request.delegate = delegate
        picker.delegate = delegate
        picker.presentationController?.delegate = delegate
        active = request
        viewController.presentViewController(picker, true) {
            picker.presentationController?.delegate = delegate
            request.presentationCompleted = true
            advanceDismissal(request)
        }
    }

    private fun encodeImage(request: Request, image: UIImage) {
        request.job = scope.launch {
            writeCameraOutput(
                format = request.options.iosImageFormat,
                write = { path ->
                    val data = when (request.options.iosImageFormat) {
                        CameraImageFormat.Png -> UIImagePNGRepresentation(image)
                        CameraImageFormat.Jpeg -> UIImageJPEGRepresentation(image, request.options.iosJpegQuality)
                    }
                    data?.writeToFile(path, true) == true
                },
                deliver = { finish(request, it) },
            )
        }
    }

    private fun finish(request: Request, result: CameraPickerResult) {
        if (active !== request || disposed) return
        val complete = {
            if (active === request && !disposed) {
                active = null
                request.picker?.delegate = null
                request.picker = null
                request.delegate = null
                onResult(result) // All internal ownership was cleared before invoking application code.
            }
        }
        dismissOwned(request, true, complete)
    }

    private fun dismissOwned(request: Request, animated: Boolean, complete: () -> Unit) {
        request.dismissAnimated = request.dismissAnimated && animated
        // Disposal replaces any pending image/result continuation with no delivery.
        request.afterDismissal = complete
        advanceDismissal(request)
    }

    private fun advanceDismissal(request: Request) {
        val complete = request.afterDismissal ?: return
        val picker = request.picker
        if (picker == null) {
            request.afterDismissal = null // Encoding already crossed the native dismissal barrier.
            complete()
            return
        }
        if (!request.presentationCompleted || request.dismissalStarted) return
        request.dismissalStarted = true // Claim before UIKit; its completion may be synchronous.
        picker.presentationController?.delegate = null
        picker.delegate = null
        picker.dismissViewControllerAnimated(request.dismissAnimated) {
            picker.presentationController?.delegate = null
            picker.delegate = null
            request.picker = null
            request.delegate = null
            val complete = request.afterDismissal
            request.afterDismissal = null
            complete?.invoke()
        }
    }

    fun dispose() = onCameraMain {
        if (disposed) return@onCameraMain
        disposed = true
        val request = active
        active = null
        request?.job?.cancel()
        request?.let { dismissOwned(it, false) {} }
        scope.cancel()
    }
}

/** Owns one output until the worker completes and the result is handed to the caller. */
internal suspend fun writeCameraOutput(
    format: CameraImageFormat,
    write: (String) -> Boolean,
    outputDirectory: String = NSTemporaryDirectory(),
    deliver: (CameraPickerResult) -> Unit,
) {
    val suffix = if (format == CameraImageFormat.Png) ".png" else ".jpg"
    val base = if (outputDirectory.endsWith("/")) outputDirectory else "$outputDirectory/"
    val path = base + "nativra-camera-" + NSUUID().UUIDString + suffix
    var output: KmpFile? = null
    val failure = try {
        if (withContext(Dispatchers.Default) { write(path) }) {
            currentCoroutineContext().ensureActive()
            output = KmpFile(NSURL.fileURLWithPath(path))
            null
        } else "Could not encode/write the captured image"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        error.message ?: "Image encoding failed"
    } finally {
        // Wait for the worker to return before unlinking, even on cancellation during a write.
        if (output == null) NSFileManager.defaultManager.removeItemAtPath(path, null)
    }
    // A write can fail just as its job is cancelled. Clean up without reporting that failure.
    if (output == null) currentCoroutineContext().ensureActive()
    // Once delivered, the successful output is caller-owned, even if its callback throws.
    deliver(output?.let { CameraPickerResult.Captured(it) } ?: CameraPickerResult.Failed(
        CameraFailureReason.Io, checkNotNull(failure),
    ))
}

private fun onCameraMain(action: () -> Unit) {
    if (NSThread.isMainThread) action() else dispatch_async(dispatch_get_main_queue()) { action() }
}

actual val isCameraPickerSupported: Boolean get() = true

@Composable
actual fun rememberCameraPickerLauncher(onResult: (KmpFile) -> Unit): CameraPickerLauncher =
    rememberCameraPickerResultLauncher { if (it is CameraPickerResult.Captured) onResult(it.file) }

@Composable
actual fun rememberCameraPickerResultLauncher(options: CameraPickerOptions, onResult: (CameraPickerResult) -> Unit): CameraPickerLauncher {
    val viewController = LocalUIViewController.current
    val currentResult by rememberUpdatedState(onResult)
    val currentOptions by rememberUpdatedState(options)
    val owner = remember(viewController) {
        CameraPickerLauncherIosImpl(viewController, { currentOptions }, onResult = { currentResult(it) })
    }
    DisposableEffect(owner) { onDispose { owner.dispose() } }
    return owner
}
