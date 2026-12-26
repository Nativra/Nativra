@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class GalleryUsageDescriptionTest {
    @Test
    fun missingPhotoLibraryUsageDescriptionFailsClosedWithoutCallingPhotoKit() {
        var auth = GalleryAuthorization.NotDetermined
        var configured = false
        var nativeCalls = 0
        val helper = GalleryPermissionHelper(
            authorization = { auth },
            requestAccess = { callback ->
                nativeCalls++
                auth = GalleryAuthorization.Full
                callback(auth)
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
            GalleryAuthorization.Full to true,
            GalleryAuthorization.Limited to true,
            GalleryAuthorization.Denied to false,
            GalleryAuthorization.Restricted to false,
        )) {
            var nativeCalls = 0
            val helper = GalleryPermissionHelper(
                authorization = { auth },
                requestAccess = { nativeCalls++; it(GalleryAuthorization.Full) },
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
