// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import platform.Foundation.NSBundle
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimer
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState.UIApplicationStateActive
import platform.darwin.NSObject

internal val SystemLocalNetworkProbeOwner: LocalNetworkProbeOwner = LocalNetworkProbeOwner()

/**
 * Main-confined process-wide owner that serializes and coalesces local-network Bonjour probes
 * across all three Wi-Fi aliases (`WifiAccessState`, `WifiChangeState`, `WifiNearbyDevices`).
 *
 * Passive reads never invoke [launch] and never construct or publish an `NSNetService`.
 */
internal class LocalNetworkProbeOwner(
    private val createProbe: () -> LocalNetworkProbe = { AppleLocalNetworkProbe() },
    private val isConfigured: () -> Boolean = ::defaultLocalNetworkConfigured,
    private val isActive: () -> Boolean = ::defaultLocalNetworkAppActive,
    private val scheduleTimeout: (() -> Unit) -> (() -> Unit) = ::defaultLocalNetworkTimeout,
    private val observeBackground: (() -> Unit) -> (() -> Unit) = ::defaultObserveAppBackground,
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
) {
    private class Waiter(
        val isActive: () -> Boolean,
        val onOutcome: (PermissionRequestOutcome) -> Unit,
    )

    private var activeRequest: LocalNetworkRequest? = null
    private var waiters: MutableList<Waiter>? = null
    private var sharedOutcome: PermissionRequestOutcome? = null
    private var sharedGeneration: Long = 0L

    val hasActiveProbe: Boolean get() = activeRequest != null

    fun currentSharedOutcome(seenGeneration: Long): Pair<Long, PermissionRequestOutcome?> {
        return if (sharedGeneration > seenGeneration) sharedGeneration to sharedOutcome
        else seenGeneration to null
    }

    fun invalidateSharedOutcome() {
        dispatch {
            if (activeRequest == null) {
                sharedOutcome = null
            }
        }
    }

    fun launch(
        isWaiterActive: () -> Boolean,
        onOutcome: (PermissionRequestOutcome) -> Unit,
    ) {
        dispatch launch@ {
            if (!isWaiterActive()) return@launch
            val waiter = Waiter(isWaiterActive, onOutcome)
            waiters?.let { pending ->
                pending += waiter
                return@launch
            }
            val failure = when {
                !isConfigured() -> PermissionRequestOutcome.ConfigurationError
                !isActive() -> PermissionRequestOutcome.AppInactive
                else -> null
            }
            if (failure != null) {
                sharedOutcome = failure
                sharedGeneration++
                onOutcome(failure)
                return@launch
            }
            val pending = mutableListOf(waiter)
            waiters = pending
            val request = LocalNetworkRequest(
                probe = createProbe(),
                scheduleTimeout = { expired ->
                    scheduleTimeout { dispatch { expired() } }
                },
                onComplete = { completed, outcome ->
                    dispatch {
                        if (activeRequest !== completed) return@dispatch
                        activeRequest = null
                        val deliveredWaiters = waiters
                        waiters = null
                        sharedOutcome = outcome
                        sharedGeneration++
                        var firstFailure: Throwable? = null
                        for (entry in deliveredWaiters.orEmpty()) {
                            if (!entry.isActive()) continue
                            try {
                                entry.onOutcome(outcome)
                            } catch (failure: Throwable) {
                                if (firstFailure == null) firstFailure = failure
                                else if (firstFailure !== failure) firstFailure.addSuppressed(failure)
                            }
                        }
                        firstFailure?.let { throw it }
                    }
                },
                observeBackground = { onBackground ->
                    observeBackground { dispatch { onBackground() } }
                },
            )
            activeRequest = request
            request.start()
        }
    }

    fun onWaiterDisposed() {
        dispatch {
            val pending = waiters ?: return@dispatch
            pending.removeAll { !it.isActive() }
            if (pending.isEmpty()) {
                val request = activeRequest
                activeRequest = null
                waiters = null
                request?.cancel()
            }
        }
    }
}

/** Legacy Wi-Fi aliases only probe local-network access, not SSID/configuration rights. */
internal class WifiPermissionHelper(
    createProbe: () -> LocalNetworkProbe = { AppleLocalNetworkProbe() },
    isConfigured: () -> Boolean = ::defaultLocalNetworkConfigured,
    isActive: () -> Boolean = ::defaultLocalNetworkAppActive,
    scheduleTimeout: (() -> Unit) -> (() -> Unit) = ::defaultLocalNetworkTimeout,
    observeBackground: (() -> Unit) -> (() -> Unit) = ::defaultObserveAppBackground,
    private val dispatch: (() -> Unit) -> Unit = ::runOnPermissionMainThread,
    private val probeOwner: LocalNetworkProbeOwner = LocalNetworkProbeOwner(
        createProbe = createProbe,
        isConfigured = isConfigured,
        isActive = isActive,
        scheduleTimeout = scheduleTimeout,
        observeBackground = observeBackground,
        dispatch = dispatch,
    ),
) : PermissionSnapshotHelper, PermissionLifecycleHelper {
    private var snapshot = localNetworkSnapshot()
    private var seenGeneration = 0L
    private var disposed = false

    override fun getPermissionSnapshot(onResult: (PermissionSnapshot) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            val (nextGen, shared) = probeOwner.currentSharedOutcome(seenGeneration)
            if (shared != null) {
                seenGeneration = nextGen
                snapshot = localNetworkSnapshot(shared)
            }
            onResult(snapshot)
        }
    }

    // iOS has no passive local-network authorization query. Never publish from remember,
    // status reads, or lifecycle refresh; invalidate the last probe instead of faking certainty.
    override fun onRefresh() {
        dispatch {
            if (disposed) return@dispatch
            if (!probeOwner.hasActiveProbe) {
                probeOwner.invalidateSharedOutcome()
                snapshot = localNetworkSnapshot()
            }
        }
    }

    override fun launchPermissionRequest(onPermissionResult: (Boolean) -> Unit) {
        dispatch {
            if (disposed) return@dispatch
            probeOwner.launch(
                isWaiterActive = { !disposed },
                onOutcome = { outcome ->
                    if (!disposed) {
                        val (nextGen, _) = probeOwner.currentSharedOutcome(seenGeneration)
                        seenGeneration = nextGen
                        snapshot = localNetworkSnapshot(outcome)
                        onPermissionResult(outcome == PermissionRequestOutcome.Granted)
                    }
                },
            )
        }
    }

    override fun dispose() {
        dispatch {
            if (disposed) return@dispatch
            disposed = true
            probeOwner.onWaiterDisposed()
        }
    }
}

private fun defaultLocalNetworkConfigured(): Boolean {
    val bundle = NSBundle.mainBundle
    return localNetworkConfigurationValid(
        bundle.objectForInfoDictionaryKey("NSLocalNetworkUsageDescription"),
        bundle.objectForInfoDictionaryKey("NSBonjourServices"),
    )
}

private fun defaultLocalNetworkAppActive(): Boolean =
    UIApplication.sharedApplication.applicationState == UIApplicationStateActive

private fun defaultLocalNetworkTimeout(expired: () -> Unit): () -> Unit {
    val timer = NSTimer.scheduledTimerWithTimeInterval(60.0, repeats = false) { expired() }
    return { timer.invalidate() }
}

private fun defaultObserveAppBackground(onBackground: () -> Unit): () -> Unit {
    val center = NSNotificationCenter.defaultCenter
    val token = center.addObserverForName(
        name = UIApplicationDidEnterBackgroundNotification,
        `object` = null,
        queue = NSOperationQueue.mainQueue,
    ) { onBackground() }
    return { center.removeObserver(token) }
}

private var nextProbeSequence = 0L

/** The Kotlin request adapter owns, but does not inherit from, its native delegate. */
private class AppleLocalNetworkProbe : LocalNetworkProbe {
    private var service: NSNetService? = null
    private var delegate: AppleLocalNetworkDelegate? = null

    override fun start(onResult: (PermissionRequestOutcome) -> Unit) {
        val ownedDelegate = AppleLocalNetworkDelegate(onResult)
        delegate = ownedDelegate
        val probeName = "nativraLocalNetworkProbe-${++nextProbeSequence}"
        val native = NSNetService(domain = "local.", type = "_lnp._tcp.", name = probeName, port = 0)
        service = native
        native.delegate = ownedDelegate
        native.publish()
    }

    override fun stop() {
        val ownedDelegate = delegate
        delegate = null
        ownedDelegate?.onResult = null // Drop late delivery before stopping the native service.
        val native = service
        service = null
        native?.delegate = null
        native?.stop()
    }
}

/** Objective-C protocol conformance is separate from the Kotlin LocalNetworkProbe interface. */
private class AppleLocalNetworkDelegate(
    var onResult: ((PermissionRequestOutcome) -> Unit)?,
) : NSObject(), NSNetServiceDelegateProtocol {
    override fun netServiceDidPublish(sender: NSNetService) {
        onResult?.invoke(PermissionRequestOutcome.Granted)
    }

    override fun netService(sender: NSNetService, didNotPublish: Map<Any?, *>) {
        onResult?.invoke(PermissionRequestOutcome.Failed)
    }
}
