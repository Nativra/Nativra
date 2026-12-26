@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

/** Apple mDNSResponder `kDNSServiceErr_PolicyDenied` reported by `Network.framework` when Local Network access is denied. */
internal const val DNS_SERVICE_ERR_POLICY_DENIED: Int = -65570

internal enum class LocalNetworkErrorDomain {
    Dns,
    Posix,
    Tls,
    Other,
}

internal sealed interface LocalNetworkProbeEvent {
    data object ServiceDiscovered : LocalNetworkProbeEvent
    data object Ready : LocalNetworkProbeEvent
    data object Cancelled : LocalNetworkProbeEvent
    data class Waiting(val domain: LocalNetworkErrorDomain?, val code: Int?) : LocalNetworkProbeEvent
    data class Failed(val domain: LocalNetworkErrorDomain?, val code: Int?) : LocalNetworkProbeEvent
}

/**
 * Pure state-transition evaluator for `Network.framework` (`nw_browser` + `nw_listener`) probe events.
 *
 * - Never treats `Ready` alone as granted (Apple TN3179: `nw_browser` can enter `ready` before user consent).
 * - Maps DNS `kDNSServiceErr_PolicyDenied` (`-65570`) in `Waiting` or `Failed` directly to [PermissionRequestOutcome.Denied].
 * - Keeps transient non-policy `Waiting` states pending (`null`) so temporary network transitions are not conflated with denial.
 */
internal fun evaluateLocalNetworkProbeEvent(event: LocalNetworkProbeEvent): PermissionRequestOutcome? = when (event) {
    LocalNetworkProbeEvent.ServiceDiscovered -> PermissionRequestOutcome.Granted
    LocalNetworkProbeEvent.Ready,
    LocalNetworkProbeEvent.Cancelled,
    -> null
    is LocalNetworkProbeEvent.Waiting -> if (
        event.domain == LocalNetworkErrorDomain.Dns && event.code == DNS_SERVICE_ERR_POLICY_DENIED
    ) {
        PermissionRequestOutcome.Denied
    } else {
        null
    }
    is LocalNetworkProbeEvent.Failed -> if (
        event.domain == LocalNetworkErrorDomain.Dns && event.code == DNS_SERVICE_ERR_POLICY_DENIED
    ) {
        PermissionRequestOutcome.Denied
    } else {
        PermissionRequestOutcome.Failed
    }
}

internal fun localNetworkSnapshot(outcome: PermissionRequestOutcome? = null): PermissionSnapshot {
    val granted = outcome == PermissionRequestOutcome.Granted
    val denied = outcome == PermissionRequestOutcome.Denied
    val requestability = when (outcome) {
        PermissionRequestOutcome.ConfigurationError -> PermissionRequestability.ConfigurationError
        PermissionRequestOutcome.Denied -> PermissionRequestability.SettingsOnly
        else -> PermissionRequestability.Requestable
    }
    return PermissionSnapshot(
        when {
            granted -> PermissionStatus.Granted
            denied -> PermissionStatus.Denied(shouldShowRationale = true)
            else -> PermissionStatus.Denied(shouldShowRationale = false)
        },
        PermissionDetails(
            PermissionAvailability.Available,
            when {
                granted -> PermissionAccess.Full
                denied -> PermissionAccess.None
                else -> PermissionAccess.Unknown
            },
            requestability,
            lastRequest = outcome,
            capability = "local-network-probe",
        ),
    )
}

internal fun localNetworkConfigurationValid(usageDescription: Any?, bonjourServices: Any?): Boolean =
    usageDescription is String && usageDescription.isNotBlank() &&
        bonjourServices is List<*> &&
        bonjourServices.any { (it as? String)?.trimEnd('.') == "_lnp._tcp" }
