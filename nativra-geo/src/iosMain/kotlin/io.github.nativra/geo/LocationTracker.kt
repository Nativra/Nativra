// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.nativra.geo

import androidx.compose.runtime.State
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLDistanceFilterNone
import platform.CoreLocation.kCLErrorDenied
import platform.CoreLocation.kCLErrorLocationUnknown
import platform.CoreLocation.kCLLocationAccuracyBest
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSThread
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObject
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.sel_registerName

/**
 * iOS foreground location tracker backed by [CLLocationManager].
 *
 * No method silently prompts for location authorization or enables background
 * location updates; callers must request location permission explicitly beforehand.
 * Entering background stops active updates and returning to foreground refreshes
 * permission status so callers explicitly restart tracking when desired.
 */
actual class LocationTracker internal constructor(
    backend: LocationTrackingBackend,
    observeAppLifecycle: Boolean,
) {
    constructor() : this(IosLocationTrackingBackend(), observeAppLifecycle = true)

    private val controller = LocationTrackingController(LocationTrackingCapability.Foreground)
    private val notificationTokens = mutableListOf<NSObjectProtocol>()

    @OptIn(ExperimentalNativeApi::class)
    init {
        controller.bind(backend, restartAllowed = false)
        if (observeAppLifecycle) {
            val center = NSNotificationCenter.defaultCenter
            val weakController = WeakReference(controller)
            notificationTokens += center.addObserverForName(
                UIApplicationDidEnterBackgroundNotification,
                null,
                NSOperationQueue.mainQueue,
            ) { weakController.get()?.stop() }
            notificationTokens += center.addObserverForName(
                UIApplicationWillEnterForegroundNotification,
                null,
                NSOperationQueue.mainQueue,
            ) { weakController.get()?.refreshPermission() }
        }
    }

    actual val capability: LocationTrackingCapability = LocationTrackingCapability.Foreground
    actual val snapshotState: State<LocationTrackingSnapshot> = controller.snapshotState
    actual val fixState: State<LocationFix?> = controller.fixState
    actual val locationState: State<LatLng> = controller.locationState
    actual val extendedLocationState: State<ExtendedLocation> = controller.extendedLocationState

    actual suspend fun startTracking() {
        startTrackingWithResult()
    }

    actual suspend fun startTrackingWithResult(): LocationStartResult =
        withContext(Dispatchers.Main.immediate) {
            controller.awaitStart(::onMainThread)
        }

    actual fun stopTracking() {
        onMainThread { controller.stop() }
    }

    actual fun close() {
        onMainThread {
            val center = NSNotificationCenter.defaultCenter
            notificationTokens.forEach { center.removeObserver(it) }
            notificationTokens.clear()
            controller.close()
        }
    }
}

actual fun createLocationTracker(): LocationTracker = LocationTracker()

internal class IosLocationTrackingBackend(
    private val desiredAccuracy: Double = kCLLocationAccuracyBest,
    private val distanceFilter: Double = kCLDistanceFilterNone,
) : LocationTrackingBackend {
    // Reuse a single CLLocationManager for authorization/accuracy queries rather than
    // constructing a fresh CoreLocation XPC client on every incoming GPS fix.
    private val statusManager: CLLocationManager by lazy { CLLocationManager() }

    override fun permissionAccuracy(): LocationPermissionAccuracy? {
        val status = statusManager.authorizationStatus
        if (status != kCLAuthorizationStatusAuthorizedWhenInUse &&
            status != kCLAuthorizationStatusAuthorizedAlways
        ) {
            return null
        }
        return if (statusManager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationFullAccuracy) {
            LocationPermissionAccuracy.Precise
        } else {
            LocationPermissionAccuracy.Approximate
        }
    }

    override fun createSubscription(): LocationSubscription =
        IosLocationSubscription(desiredAccuracy, distanceFilter)
}

private class IosLocationSubscription(
    private val desiredAccuracy: Double,
    private val distanceFilter: Double,
) : LocationSubscription {
    private var manager: CLLocationManager? = null
    private var delegate: Delegate? = null
    private var stopped = false

    override fun start(callbacks: LocationSubscriptionCallbacks) {
        if (stopped) return
        if (!CLLocationManager.locationServicesEnabled()) {
            callbacks.onRegistered(LocationTrackingError(LocationTrackingFailure.ProviderUnavailable))
            return
        }
        val locationManager = CLLocationManager().apply {
            desiredAccuracy = this@IosLocationSubscription.desiredAccuracy
            distanceFilter = this@IosLocationSubscription.distanceFilter
            pausesLocationUpdatesAutomatically = false
        }
        val locationDelegate = Delegate(callbacks)
        manager = locationManager
        delegate = locationDelegate
        locationManager.delegate = locationDelegate
        locationManager.startUpdatingLocation()
        callbacks.onRegistered(null)
        callbacks.onAvailability(true)
        // Deliver an already-available cached fix if valid; timestamps remain honest.
        locationManager.location?.toLocationFix()?.let { fix ->
            if (!stopped) callbacks.onLocation(fix)
        }
    }

    override fun stop(onComplete: (LocationTrackingError?) -> Unit) {
        if (stopped) {
            onComplete(null)
            return
        }
        stopped = true
        val activeManager = manager
        manager = null
        delegate?.invalidate()
        delegate = null
        activeManager?.delegate = null
        activeManager?.stopUpdatingLocation()
        onComplete(null)
    }

    private class Delegate(
        private var callbacks: LocationSubscriptionCallbacks?,
    ) : NSObject(), CLLocationManagerDelegateProtocol {
        fun invalidate() {
            callbacks = null
        }

        @ObjCSignatureOverride
        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            if (callbacks == null) return
            val fixes = didUpdateLocations.mapNotNull { (it as? CLLocation)?.toLocationFix() }
            if (fixes.isEmpty()) return
            onMainThread {
                val live = callbacks ?: return@onMainThread
                live.onAvailability(true)
                fixes.forEach(live::onLocation)
            }
        }

        @ObjCSignatureOverride
        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
            val code = didFailWithError.code
            onMainThread {
                val live = callbacks ?: return@onMainThread
                when (code) {
                    kCLErrorLocationUnknown -> live.onAvailability(false)
                    kCLErrorDenied -> live.onFailure(
                        LocationTrackingError(
                            reason = LocationTrackingFailure.PermissionDenied,
                            platformCode = code.toInt(),
                        ),
                    )
                    else -> live.onFailure(
                        LocationTrackingError(
                            reason = LocationTrackingFailure.ProviderError,
                            platformCode = code.toInt(),
                        ),
                    )
                }
            }
        }

        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
            handleAuthorizationChange(manager.authorizationStatus)
        }

        override fun locationManager(
            manager: CLLocationManager,
            didChangeAuthorizationStatus: CLAuthorizationStatus,
        ) {
            handleAuthorizationChange(didChangeAuthorizationStatus)
        }

        private fun handleAuthorizationChange(status: CLAuthorizationStatus) {
            if (status != kCLAuthorizationStatusAuthorizedWhenInUse &&
                status != kCLAuthorizationStatusAuthorizedAlways
            ) {
                onMainThread {
                    callbacks?.onFailure(LocationTrackingError(LocationTrackingFailure.PermissionDenied))
                }
            }
        }
    }
}

internal fun CLLocation.toLocationFix(): LocationFix? {
    val coords = coordinate.useContents { LatLng(latitude, longitude) }
    if (!coords.isValid) return null
    val hAcc = horizontalAccuracy.takeIf { it.isFinite() && it >= 0.0 }
    val vAcc = verticalAccuracy.takeIf { it.isFinite() && it >= 0.0 }
    val alt = if (vAcc != null) altitude.takeIf { it.isFinite() } else null
    val spd = speed.takeIf { it.isFinite() && it >= 0.0 }
    val spdAcc = speedAccuracy.takeIf { it.isFinite() && it >= 0.0 }
    val crs = course.takeIf { it.isFinite() && it >= 0.0 && it < 360.0 }
    val crsAcc = courseAccuracy.takeIf { it.isFinite() && it >= 0.0 }
    val ts = (timestamp.timeIntervalSince1970 * 1000.0).toLong().takeIf { it > 0L }
    val simulated = if (respondsToSelector(sel_registerName("sourceInformation"))) {
        sourceInformation?.isSimulatedBySoftware
    } else {
        null
    }
    return LocationFix(
        coordinates = coords,
        coordinatesAccuracyMeters = hAcc,
        speedMps = spd,
        speedAccuracyMps = spdAcc,
        courseDegrees = crs,
        courseAccuracyDegrees = crsAcc,
        altitudeMeters = alt,
        altitudeAccuracyMeters = vAcc,
        timestampMs = ts,
        elapsedRealtimeNanos = null,
        isMock = simulated,
    )
}

private fun onMainThread(action: () -> Unit) {
    if (NSThread.isMainThread) action() else dispatch_async(dispatch_get_main_queue(), action)
}
