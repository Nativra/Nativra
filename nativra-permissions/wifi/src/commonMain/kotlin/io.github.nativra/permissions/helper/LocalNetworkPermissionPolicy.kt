@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*

internal fun localNetworkSnapshot(outcome: PermissionRequestOutcome? = null): PermissionSnapshot {
    val published = outcome == PermissionRequestOutcome.Granted
    val requestability = if (outcome == PermissionRequestOutcome.ConfigurationError) {
        PermissionRequestability.ConfigurationError
    } else {
        PermissionRequestability.Requestable
    }
    return PermissionSnapshot(
        if (published) PermissionStatus.Granted else PermissionStatus.Denied(false),
        PermissionDetails(
            PermissionAvailability.Available,
            if (published) PermissionAccess.Full else PermissionAccess.Unknown,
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
