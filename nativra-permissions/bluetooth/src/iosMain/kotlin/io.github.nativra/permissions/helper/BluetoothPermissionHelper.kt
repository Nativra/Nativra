// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cValue
import platform.CoreBluetooth.*
import platform.Foundation.NSBundle
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTimer
import platform.darwin.NSObject

internal fun bluetoothUsageDescriptionConfigured(bundle: NSBundle = NSBundle.mainBundle): Boolean =
    hasUsageDescription("NSBluetoothAlwaysUsageDescription", bundle = bundle)

@OptIn(ExperimentalForeignApi::class)
private fun bluetoothAuthorization(): BluetoothAuthorization {
    // The class-level authorization accessor is available from iOS 13.1. Do not
    // construct a manager merely to query old systems (that can itself prompt).
    val supported = NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion(cValue {
        majorVersion = 13; minorVersion = 1; patchVersion = 0
    })
    if (!supported) return BluetoothAuthorization.Unsupported
    return when (CBManager.authorization) {
        CBManagerAuthorizationAllowedAlways -> BluetoothAuthorization.Allowed
        CBManagerAuthorizationNotDetermined -> BluetoothAuthorization.NotDetermined
        CBManagerAuthorizationDenied -> BluetoothAuthorization.Denied
        CBManagerAuthorizationRestricted -> BluetoothAuthorization.Restricted
        else -> BluetoothAuthorization.Unknown
    }
}

internal class BluetoothPermissionHelper(
    private val authorization: () -> BluetoothAuthorization = ::bluetoothAuthorization,
    private val createProbe: () -> BluetoothProbe = { AppleBluetoothProbe(authorization = authorization) },
    private val schedule: (Double, Boolean, () -> Unit) -> (() -> Unit) = { seconds, repeats, action ->
        val timer = NSTimer.scheduledTimerWithTimeInterval(seconds, repeats) { action() }
        val cancel: () -> Unit = { timer.invalidate() }
        cancel
    },
    private val isConfigured: () -> Boolean = ::bluetoothUsageDescriptionConfigured,
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
) : PermissionSnapshotHelper, PermissionLifecycleHelper {
    private var current: BluetoothRequest? = null
    private var outcome: PermissionRequestOutcome? = null
    private var disposed = false

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            onResult(bluetoothSnapshot(authorization(), outcome).withOutcome(outcome))
        }
    }

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            if (current != null) { onPermissionResult(false); return@dispatch }
            outcome = null
            handleLaunchPermissionRequest(onPermissionResult) {
                if (disposed || current != null) return@handleLaunchPermissionRequest
                if (!isConfigured()) {
                    outcome = PermissionRequestOutcome.ConfigurationError
                    onPermissionResult(false)
                    return@handleLaunchPermissionRequest
                }
                val request = BluetoothRequest(createProbe(), authorization, schedule = schedule) { completed, result ->
                    dispatch {
                        if (current === completed && !disposed) {
                            current = null
                            outcome = result
                            onPermissionResult(result == PermissionRequestOutcome.Granted)
                        }
                    }
                }
                current = request
                request.start()
            }
        }
    }

    override fun dispose() {
        dispatch {
            disposed = true
            val request = current
            current = null
            request?.cancel()
        }
    }
}

/** Kotlin ownership stays separate from the Objective-C delegate's inheritance. */
internal class AppleBluetoothProbe(
    private val authorization: () -> BluetoothAuthorization = ::bluetoothAuthorization,
    private val openManager: (AppleBluetoothDelegate) -> (() -> Unit) = { delegate ->
        val native = CBCentralManager(delegate, null)
        val close: () -> Unit = {
            native.delegate = null
            if (delegate.scanned && native.state == CBManagerStatePoweredOn) {
                native.stopScan()
            }
        }
        close
    },
) : BluetoothProbe {
    private var closeManager: (() -> Unit)? = null
    private var delegate: AppleBluetoothDelegate? = null
    private var scanning = false

    override fun start(onChange: () -> Unit) {
        // CBCentralManager's delegate is weak; the request-owned adapter retains it.
        val ownedDelegate = AppleBluetoothDelegate { isPoweredOn, scan ->
            onChange()
            if (delegate != null && !scanning && isPoweredOn() &&
                authorization() == BluetoothAuthorization.NotDetermined) {
                scanning = true
                scan()
            }
        }
        delegate = ownedDelegate
        val close = openManager(ownedDelegate)
        // A synchronous authorization callback can complete while construction runs.
        if (delegate === ownedDelegate) closeManager = close else close()
    }

    override fun stop() {
        val ownedDelegate = delegate
        delegate = null
        ownedDelegate?.detach()
        val close = closeManager
        closeManager = null
        close?.invoke()
    }
}

/** Objective-C protocol conformance only; no Kotlin probe interface on NSObject subclasses. */
internal class AppleBluetoothDelegate(
    private var onChange: ((() -> Boolean, () -> Unit) -> Unit)?,
) : NSObject(), CBCentralManagerDelegateProtocol {
    internal var scanned: Boolean = false
        private set

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        stateChanged({ central.state == CBManagerStatePoweredOn }) {
            scanned = true
            central.scanForPeripheralsWithServices(null, null)
        }
    }

    fun stateChanged(isPoweredOn: () -> Boolean, scan: () -> Unit) {
        onChange?.invoke(isPoweredOn, scan)
    }

    fun detach() {
        onChange = null
    }
}
