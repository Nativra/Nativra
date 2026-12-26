// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import platform.CoreLocation.*
import platform.Foundation.NSBundle
import platform.Foundation.NSTimer
import platform.darwin.NSObject

internal fun backgroundLocationUsageDescriptionConfigured(
    bundle: NSBundle = NSBundle.mainBundle,
): Boolean = hasUsageDescription(
    "NSLocationWhenInUseUsageDescription",
    "NSLocationAlwaysAndWhenInUseUsageDescription",
    bundle = bundle,
)

internal class BackgroundLocationPermissionHelper(
    private val createManager: () -> BackgroundLocationPermissionManager = { NativeBackgroundLocationPermissionManager() },
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
    private val scheduleTimeout: (() -> Unit) -> (() -> Unit) = { action ->
        val timer = NSTimer.scheduledTimerWithTimeInterval(60.0, repeats = false) { action() }
        val cancel: () -> Unit = { timer.invalidate() }
        cancel
    },
    private val isConfigured: () -> Boolean = ::backgroundLocationUsageDescriptionConfigured,
) : PermissionSnapshotHelper, PermissionLifecycleHelper {
    private var manager: BackgroundLocationPermissionManager? = null
    private var managerDelegate: BackgroundLocationManagerDelegate? = null
    private var pendingRequest: BackgroundLocationPermissionRequest? = null
    private var disposed = false
    private var outcome: PermissionRequestOutcome? = null

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            pendingRequest?.let {
                it.callbacks.add(onPermissionResult)
                return@dispatch
            }
            outcome = null
            val request = BackgroundLocationPermissionRequest(mutableListOf(onPermissionResult))
            pendingRequest = request
            try {
                val currentManager = getManager()
                if (disposed || pendingRequest !== request) return@dispatch
                val status = currentManager.authorizationStatus()
                request.initial = authorization(status)
                val snapshot = snapshot(status)
                if (!snapshot.status.isGranted && snapshot.details.requestability in setOf(
                        PermissionRequestability.Requestable, PermissionRequestability.Unknown,
                    )
                ) {
                    if (!isConfigured()) {
                        complete(request, false, PermissionRequestOutcome.ConfigurationError)
                        return@dispatch
                    }
                    val cancelTimeout = scheduleTimeout {
                        dispatch timeout@ {
                            if (disposed || pendingRequest !== request) return@timeout
                            // A Settings change may be observable before its delegate callback.
                            val current = authorization(currentManager.authorizationStatus())
                            if (backgroundLocationIsTerminal(current)) resolve(request, current)
                            else complete(request, false, PermissionRequestOutcome.TimedOut)
                        }
                    }
                    if (pendingRequest === request) {
                        request.cancelTimeout = cancelTimeout
                        currentManager.requestAuthorization()
                    } else {
                        cancelTimeout()
                    }
                } else {
                    complete(request, snapshot.status.isGranted, null)
                }
            } catch (failure: Throwable) {
                if (pendingRequest === request) {
                    pendingRequest = null
                    request.cancelTimeout?.invoke()
                    request.callbacks.clear()
                }
                throw failure
            }
        }
    }

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            val current = getManager()
            val status = current.authorizationStatus()
            // Foreground/Settings refresh can settle an active upgrade even if the
            // corresponding delegate notification has not arrived. WhenInUse never does.
            pendingRequest?.let { request ->
                if (request.initial != null && backgroundLocationIsTerminal(authorization(status))) {
                    resolve(request, authorization(status))
                }
            }
            if (!disposed) {
                val snapshot = snapshot(current.authorizationStatus())
                onResult(snapshot.withOutcome(outcome))
            }
        }
    }

    private fun snapshot(status: CLAuthorizationStatus) =
        backgroundLocationSnapshot(authorization(status))

    override fun onRefresh() {
        dispatch {
            if (disposed) return@dispatch
            val request = pendingRequest ?: return@dispatch
            val current = manager?.authorizationStatus()?.let(::authorization) ?: return@dispatch
            if (request.initial != null && backgroundLocationIsTerminal(current)) resolve(request, current)
        }
    }

    override fun dispose() {
        dispatch {
            if (disposed) return@dispatch
            disposed = true
            val request = pendingRequest
            pendingRequest = null
            request?.cancelTimeout?.invoke()
            request?.callbacks?.clear()
            val currentManager = manager
            manager = null
            currentManager?.delegate = null
            managerDelegate?.detach()
            managerDelegate = null
        }
    }

    private fun getManager(): BackgroundLocationPermissionManager {
        manager?.let { return it }
        val currentManager = createManager()
        val delegate = managerDelegate ?: BackgroundLocationManagerDelegate(
            currentAuthorizationStatus = {
                if (pendingRequest == null) null else manager?.authorizationStatus()
            },
            onAuthorizationChanged = ::authorizationChanged,
        ).also { managerDelegate = it }
        manager = currentManager
        try {
            currentManager.delegate = delegate
        } catch (failure: Throwable) {
            manager = null
            delegate.detach()
            managerDelegate = null
            throw failure
        }
        return currentManager
    }

    private fun authorizationChanged(status: CLAuthorizationStatus) {
        val request = pendingRequest ?: return
        dispatch {
            if (disposed || pendingRequest !== request || request.initial == null) return@dispatch
            // A delayed delegate event can arrive after another request has started.
            // Confirm its payload still describes the manager before consuming this request.
            val currentManager = checkNotNull(manager)
            if (status != currentManager.authorizationStatus()) return@dispatch
            val current = authorization(status)
            if (backgroundLocationIsTerminal(current)) resolve(request, current)
        }
    }

    private fun resolve(request: BackgroundLocationPermissionRequest, current: BackgroundLocationAuthorization) {
        val granted = current == BackgroundLocationAuthorization.Always
        complete(request, granted, when (current) {
            BackgroundLocationAuthorization.Always -> PermissionRequestOutcome.Granted
            BackgroundLocationAuthorization.Restricted -> PermissionRequestOutcome.Restricted
            else -> PermissionRequestOutcome.Denied
        })
    }

    private fun complete(
        request: BackgroundLocationPermissionRequest,
        granted: Boolean,
        result: PermissionRequestOutcome?,
    ) {
        if (disposed || pendingRequest !== request) return
        pendingRequest = null
        request.cancelTimeout?.invoke()
        outcome = result
        val callbacks = request.callbacks.toList()
        request.callbacks.clear()
        var firstFailure: Throwable? = null
        for (callback in callbacks) {
            if (disposed) break
            try {
                callback(granted)
            } catch (failure: Throwable) {
                val previousFailure = firstFailure
                if (previousFailure == null) firstFailure = failure
                else if (previousFailure !== failure) previousFailure.addSuppressed(failure)
            }
        }
        firstFailure?.let { throw it }
    }

    private fun authorization(status: CLAuthorizationStatus) = when (status) {
        kCLAuthorizationStatusAuthorizedAlways -> BackgroundLocationAuthorization.Always
        kCLAuthorizationStatusAuthorizedWhenInUse -> BackgroundLocationAuthorization.WhenInUse
        kCLAuthorizationStatusNotDetermined -> BackgroundLocationAuthorization.NotDetermined
        kCLAuthorizationStatusDenied -> BackgroundLocationAuthorization.Denied
        kCLAuthorizationStatusRestricted -> BackgroundLocationAuthorization.Restricted
        else -> BackgroundLocationAuthorization.Unknown
    }
}

internal interface BackgroundLocationPermissionManager {
    var delegate: BackgroundLocationManagerDelegate?
    fun authorizationStatus(): CLAuthorizationStatus
    fun requestAuthorization()
}

private class NativeBackgroundLocationPermissionManager : BackgroundLocationPermissionManager {
    private val manager = CLLocationManager()

    override var delegate: BackgroundLocationManagerDelegate?
        get() = manager.delegate as? BackgroundLocationManagerDelegate
        set(value) { manager.delegate = value }

    override fun authorizationStatus(): CLAuthorizationStatus = CLLocationManager.authorizationStatus()

    override fun requestAuthorization() = manager.requestAlwaysAuthorization()
}

private class BackgroundLocationPermissionRequest(val callbacks: MutableList<(Boolean) -> Unit>) {
    var initial: BackgroundLocationAuthorization? = null
    var cancelTimeout: (() -> Unit)? = null
}

internal class BackgroundLocationManagerDelegate(
    private var currentAuthorizationStatus: (() -> CLAuthorizationStatus?)?,
    private var onAuthorizationChanged: ((CLAuthorizationStatus) -> Unit)?,
) : NSObject(), CLLocationManagerDelegateProtocol {
    fun detach() {
        currentAuthorizationStatus = null
        onAuthorizationChanged = null
    }

    override fun locationManager(
        manager: CLLocationManager,
        didChangeAuthorizationStatus: CLAuthorizationStatus,
    ) = authorizationChanged(didChangeAuthorizationStatus)

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) =
        authorizationChanged()

    // Keep both authorization paths callable without a native manager in the test process.
    fun authorizationChanged(status: CLAuthorizationStatus) {
        onAuthorizationChanged?.invoke(status)
    }

    fun authorizationChanged() {
        val status = currentAuthorizationStatus?.invoke() ?: return
        onAuthorizationChanged?.invoke(status)
    }
}
