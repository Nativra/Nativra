@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class BluetoothUsageDescriptionTest {
    @Test
    fun missingBluetoothAlwaysUsageDescriptionFailsClosedWithoutConstructingProbe() {
        var auth = BluetoothAuthorization.NotDetermined
        var configured = false
        var probesCreated = 0
        lateinit var triggerChange: () -> Unit
        val helper = BluetoothPermissionHelper(
            authorization = { auth },
            createProbe = {
                probesCreated++
                object : BluetoothProbe {
                    override fun start(onChange: () -> Unit) { triggerChange = onChange }
                    override fun stop() = Unit
                }
            },
            schedule = { _, _, _ -> {} },
            isConfigured = { configured },
            dispatch = { it() },
        )
        try {
            helper.getPermissionSnapshot { snapshot ->
                assertEquals(PermissionRequestability.Requestable, snapshot.details.requestability)
                assertNull(snapshot.details.lastRequest)
            }

            val results = mutableListOf<Boolean>()
            helper.launchPermissionRequest { results += it }
            assertEquals(listOf(false), results)
            assertEquals(0, probesCreated)
            helper.getPermissionSnapshot { snapshot ->
                assertEquals(PermissionRequestOutcome.ConfigurationError, snapshot.details.lastRequest)
                assertEquals(PermissionRequestability.ConfigurationError, snapshot.details.requestability)
                assertFalse(snapshot.status.shouldShowRationale)
            }

            configured = true
            helper.launchPermissionRequest { results += it }
            assertEquals(1, probesCreated)
            auth = BluetoothAuthorization.Allowed
            triggerChange()
            assertEquals(listOf(false, true), results)
        } finally {
            helper.dispose()
        }
    }

    @Test
    fun determinedAndUnsupportedStatusesShortCircuitWithoutCheckingInfoPlist() {
        for ((auth, expected) in listOf(
            BluetoothAuthorization.Allowed to true,
            BluetoothAuthorization.Denied to false,
            BluetoothAuthorization.Restricted to false,
            BluetoothAuthorization.Unsupported to false,
        )) {
            var probesCreated = 0
            val helper = BluetoothPermissionHelper(
                authorization = { auth },
                createProbe = { probesCreated++; error("probe must not be constructed") },
                schedule = { _, _, _ -> {} },
                isConfigured = { false },
                dispatch = { it() },
            )
            val results = mutableListOf<Boolean>()
            helper.launchPermissionRequest { results += it }
            assertEquals(listOf(expected), results)
            assertEquals(0, probesCreated)
            helper.dispose()
        }
    }
}
