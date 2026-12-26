// Modified for nativra (2026-10-24): permission safety, capability and request-lifecycle fixes.
@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimer
import platform.Foundation.NSUUID
import platform.Network.nw_advertise_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_set_state_changed_handler
import platform.Network.nw_browser_start
import platform.Network.nw_browser_state_cancelled
import platform.Network.nw_browser_state_failed
import platform.Network.nw_browser_state_ready
import platform.Network.nw_browser_state_waiting
import platform.Network.nw_browser_t
import platform.Network.nw_connection_cancel
import platform.Network.nw_endpoint_get_bonjour_service_name
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_posix
import platform.Network.nw_error_domain_tls
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t
import platform.Network.nw_listener_cancel
import platform.Network.nw_listener_create
import platform.Network.nw_listener_set_advertise_descriptor
import platform.Network.nw_listener_set_new_connection_handler
import platform.Network.nw_listener_set_queue
import platform.Network.nw_listener_set_state_changed_handler
import platform.Network.nw_listener_start
import platform.Network.nw_listener_state_cancelled
import platform.Network.nw_listener_state_failed
import platform.Network.nw_listener_state_ready
import platform.Network.nw_listener_state_waiting
import platform.Network.nw_listener_t
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_set_include_peer_to_peer
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState.UIApplicationStateActive
import platform.darwin.dispatch_get_main_queue

internal val SystemLocalNetworkProbeOwner: LocalNetworkProbeOwner = LocalNetworkProbeOwner()

/**
 * Main-confined process-wide owner that serializes and coalesces local-network Bonjour probes
 * across all three Wi-Fi aliases (`WifiAccessState`, `WifiChangeState`, `WifiNearbyDevices`).
 *
 * Passive reads never invoke [launch] and never construct `nw_browser` or `nw_listener`.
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
            if (activeRequest == null && sharedOutcome != null) {
                sharedOutcome = null
                sharedGeneration++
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
            val probe = createProbe()
            val pending = mutableListOf(waiter)
            val request = LocalNetworkRequest(
                probe = probe,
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
            waiters = pending
            activeRequest = request
            try {
                request.start()
            } catch (failure: Throwable) {
                if (activeRequest === request) {
                    activeRequest = null
                    waiters = null
                    request.cancel()
                }
                throw failure
            }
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
            if (nextGen > seenGeneration) {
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

/**
 * `Network.framework` (`nw_browser` + `nw_listener`) probe invoked ONLY during explicit requests.
 *
 * Uses `nw_parameters_create()` + `nw_tcp_create_options()` rather than
 * `nw_parameters_create_secure_tcp(NW_PARAMETERS_DISABLE_PROTOCOL, ...)` because Kotlin/Native
 * wraps C block sentinels into distinct Objective-C blocks, breaking Apple's sentinel pointer check.
 */
@OptIn(ExperimentalForeignApi::class)
private class AppleLocalNetworkProbe : LocalNetworkProbe {
    private var browser: nw_browser_t = null
    private var listener: nw_listener_t = null
    private var activeCallback: ((PermissionRequestOutcome) -> Unit)? = null

    override fun start(onResult: (PermissionRequestOutcome) -> Unit) {
        activeCallback = onResult
        val suffix = NSUUID().UUIDString.take(8)
        val probeName = "nativraLocalNetworkProbe-${++nextProbeSequence}-$suffix"
        val queue = dispatch_get_main_queue()

        val parameters = nw_parameters_create()
        if (parameters == null) {
            deliver(PermissionRequestOutcome.Failed)
            return
        }
        val stack = nw_parameters_copy_default_protocol_stack(parameters)
        val tcpOptions = nw_tcp_create_options()
        if (stack != null && tcpOptions != null) {
            nw_protocol_stack_set_transport_protocol(stack, tcpOptions)
        }
        nw_parameters_set_include_peer_to_peer(parameters, true)

        val advertiseDescriptor = nw_advertise_descriptor_create_bonjour_service(
            name = probeName,
            type = "_lnp._tcp",
            domain = "local.",
        )
        val browseDescriptor = nw_browse_descriptor_create_bonjour_service(
            type = "_lnp._tcp",
            domain = "local.",
        )
        if (advertiseDescriptor == null || browseDescriptor == null) {
            deliver(PermissionRequestOutcome.Failed)
            return
        }
        val createdListener = nw_listener_create(parameters)
        val createdBrowser = nw_browser_create(browseDescriptor, parameters)
        if (createdListener == null || createdBrowser == null) {
            createdBrowser?.let { nw_browser_cancel(it) }
            createdListener?.let { nw_listener_cancel(it) }
            deliver(PermissionRequestOutcome.Failed)
            return
        }

        listener = createdListener
        browser = createdBrowser

        nw_listener_set_advertise_descriptor(createdListener, advertiseDescriptor)
        nw_listener_set_queue(createdListener, queue)
        nw_listener_set_new_connection_handler(createdListener) { connection ->
            if (connection != null) nw_connection_cancel(connection)
        }
        nw_listener_set_state_changed_handler(createdListener) { state, error ->
            val event = when (state) {
                nw_listener_state_ready -> LocalNetworkProbeEvent.Ready
                nw_listener_state_waiting -> error.toWaitingEvent()
                nw_listener_state_failed -> error.toFailedEvent()
                nw_listener_state_cancelled -> LocalNetworkProbeEvent.Cancelled
                else -> null
            }
            event?.let(::handleEvent)
        }

        nw_browser_set_queue(createdBrowser, queue)
        nw_browser_set_state_changed_handler(createdBrowser) { state, error ->
            val event = when (state) {
                nw_browser_state_ready -> LocalNetworkProbeEvent.Ready
                nw_browser_state_waiting -> error.toWaitingEvent()
                nw_browser_state_failed -> error.toFailedEvent()
                nw_browser_state_cancelled -> LocalNetworkProbeEvent.Cancelled
                else -> null
            }
            event?.let(::handleEvent)
        }
        nw_browser_set_browse_results_changed_handler(createdBrowser) { _, newResult, _ ->
            if (newResult != null) {
                val endpoint = nw_browse_result_copy_endpoint(newResult)
                val discoveredName = endpoint?.let { nw_endpoint_get_bonjour_service_name(it)?.toKString() }
                if (discoveredName == probeName) {
                    handleEvent(LocalNetworkProbeEvent.ServiceDiscovered)
                }
            }
        }

        nw_listener_start(createdListener)
        nw_browser_start(createdBrowser)
    }

    private fun handleEvent(event: LocalNetworkProbeEvent) {
        val outcome = evaluateLocalNetworkProbeEvent(event) ?: return
        deliver(outcome)
    }

    private fun deliver(outcome: PermissionRequestOutcome) {
        val callback = activeCallback ?: return
        activeCallback = null
        callback(outcome)
    }

    override fun stop() {
        activeCallback = null
        val currentBrowser = browser
        browser = null
        if (currentBrowser != null) {
            nw_browser_set_browse_results_changed_handler(currentBrowser, null)
            nw_browser_set_state_changed_handler(currentBrowser, null)
            nw_browser_cancel(currentBrowser)
        }
        val currentListener = listener
        listener = null
        if (currentListener != null) {
            nw_listener_set_state_changed_handler(currentListener, null)
            nw_listener_set_new_connection_handler(currentListener, null)
            nw_listener_cancel(currentListener)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun nw_error_t.toErrorDomain(): LocalNetworkErrorDomain? {
    val error = this ?: return null
    return when (nw_error_get_error_domain(error)) {
        nw_error_domain_dns -> LocalNetworkErrorDomain.Dns
        nw_error_domain_posix -> LocalNetworkErrorDomain.Posix
        nw_error_domain_tls -> LocalNetworkErrorDomain.Tls
        else -> LocalNetworkErrorDomain.Other
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun nw_error_t.toWaitingEvent(): LocalNetworkProbeEvent.Waiting =
    LocalNetworkProbeEvent.Waiting(toErrorDomain(), this?.let { nw_error_get_error_code(it) })

@OptIn(ExperimentalForeignApi::class)
private fun nw_error_t.toFailedEvent(): LocalNetworkProbeEvent.Failed =
    LocalNetworkProbeEvent.Failed(toErrorDomain(), this?.let { nw_error_get_error_code(it) })
