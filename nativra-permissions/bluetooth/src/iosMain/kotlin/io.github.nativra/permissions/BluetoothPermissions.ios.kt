package io.github.nativra.permissions

import io.github.nativra.permissions.helper.BluetoothPermissionHelper
import io.github.nativra.permissions.helper.PermissionDelegateRegistry

private const val BLUETOOTH_AUTHORIZATION_KEY = "nativra.bluetooth"

internal actual fun registerBluetoothLePermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = BLUETOOTH_AUTHORIZATION_KEY) {
        BluetoothPermissionHelper()
    }
}

internal actual fun registerBluetoothScanPermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = BLUETOOTH_AUTHORIZATION_KEY) {
        BluetoothPermissionHelper()
    }
}

internal actual fun registerBluetoothConnectPermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = BLUETOOTH_AUTHORIZATION_KEY) {
        BluetoothPermissionHelper()
    }
}

internal actual fun registerBluetoothAdvertisePermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = BLUETOOTH_AUTHORIZATION_KEY) {
        BluetoothPermissionHelper()
    }
}
