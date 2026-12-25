package io.github.nativra.permissions

import io.github.nativra.permissions.helper.PermissionDelegateRegistry
import io.github.nativra.permissions.helper.SystemLocalNetworkProbeOwner
import io.github.nativra.permissions.helper.WifiPermissionHelper

private const val LOCAL_NETWORK_AUTHORIZATION_KEY = "nativra.localNetwork"

internal actual fun registerWifiAccessStatePermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = LOCAL_NETWORK_AUTHORIZATION_KEY) {
        WifiPermissionHelper(probeOwner = SystemLocalNetworkProbeOwner)
    }
}

internal actual fun registerWifiChangeStatePermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = LOCAL_NETWORK_AUTHORIZATION_KEY) {
        WifiPermissionHelper(probeOwner = SystemLocalNetworkProbeOwner)
    }
}

internal actual fun registerWifiNearbyDevicesPermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = LOCAL_NETWORK_AUTHORIZATION_KEY) {
        WifiPermissionHelper(probeOwner = SystemLocalNetworkProbeOwner)
    }
}
