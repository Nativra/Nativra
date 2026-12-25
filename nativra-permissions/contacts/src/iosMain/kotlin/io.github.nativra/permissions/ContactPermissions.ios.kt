package io.github.nativra.permissions

import io.github.nativra.permissions.helper.ContactPermissionHelper
import io.github.nativra.permissions.helper.PermissionDelegateRegistry

private const val CONTACTS_AUTHORIZATION_KEY = "nativra.contacts"

internal actual fun registerReadContactsPermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = CONTACTS_AUTHORIZATION_KEY) {
        ContactPermissionHelper()
    }
}

internal actual fun registerWriteContactsPermission(permission: Permission) {
    PermissionDelegateRegistry.register(permission, authorizationKey = CONTACTS_AUTHORIZATION_KEY) {
        ContactPermissionHelper()
    }
}
