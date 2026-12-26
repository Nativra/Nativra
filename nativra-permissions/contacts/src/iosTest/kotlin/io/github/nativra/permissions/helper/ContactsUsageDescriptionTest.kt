@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ContactsUsageDescriptionTest {
    @Test
    fun missingContactsUsageDescriptionFailsClosedWithoutCallingCnContactStore() {
        var auth = ContactAuthorization.NotDetermined
        var configured = false
        var nativeCalls = 0
        val helper = ContactPermissionHelper(
            authorization = { auth },
            requestAccess = { completion ->
                nativeCalls++
                auth = ContactAuthorization.Full
                completion(true, null)
            },
            isConfigured = { configured },
            dispatch = { it() },
        )

        helper.getPermissionSnapshot { snapshot ->
            assertEquals(PermissionRequestability.Requestable, snapshot.details.requestability)
            assertNull(snapshot.details.lastRequest)
        }

        val results = mutableListOf<Boolean>()
        helper.launchPermissionRequest { results += it }
        assertEquals(listOf(false), results)
        assertEquals(0, nativeCalls)
        helper.getPermissionSnapshot { snapshot ->
            assertEquals(PermissionRequestOutcome.ConfigurationError, snapshot.details.lastRequest)
            assertEquals(PermissionRequestability.ConfigurationError, snapshot.details.requestability)
            assertFalse(snapshot.status.shouldShowRationale)
        }

        configured = true
        helper.launchPermissionRequest { results += it }
        assertEquals(1, nativeCalls)
        assertEquals(listOf(false, true), results)
    }

    @Test
    fun determinedStatusesShortCircuitWithoutCheckingInfoPlist() {
        for ((auth, expected) in listOf(
            ContactAuthorization.Full to true,
            ContactAuthorization.Limited to true,
            ContactAuthorization.Denied to false,
            ContactAuthorization.Restricted to false,
        )) {
            var nativeCalls = 0
            val helper = ContactPermissionHelper(
                authorization = { auth },
                requestAccess = { nativeCalls++; it(true, null) },
                isConfigured = { false },
                dispatch = { it() },
            )
            val results = mutableListOf<Boolean>()
            helper.launchPermissionRequest { results += it }
            assertEquals(listOf(expected), results)
            assertEquals(0, nativeCalls)
        }
    }
}
