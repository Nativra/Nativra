@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import platform.AVFoundation.AVMediaTypeAudio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MicrophoneUsageDescriptionTest {
    @Test
    fun missingMicrophoneUsageDescriptionFailsClosedWithoutCallingAvFoundation() {
        var auth = MicrophoneAuthorization.NotDetermined
        var configured = false
        var nativeCalls = 0
        val helper = AVMicrophonePermissionHelper(
            type = AVMediaTypeAudio,
            authorization = { auth },
            requestAccess = { callback ->
                nativeCalls++
                auth = MicrophoneAuthorization.Authorized
                callback(true)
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
            MicrophoneAuthorization.Authorized to true,
            MicrophoneAuthorization.Denied to false,
            MicrophoneAuthorization.Restricted to false,
        )) {
            var nativeCalls = 0
            val helper = AVMicrophonePermissionHelper(
                type = AVMediaTypeAudio,
                authorization = { auth },
                requestAccess = { nativeCalls++; it(true) },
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
