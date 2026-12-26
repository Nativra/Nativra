@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.PermissionAccess
import io.github.nativra.permissions.PermissionRequestOutcome
import io.github.nativra.permissions.PermissionRequestability
import io.github.nativra.permissions.PermissionSnapshot
import io.github.nativra.permissions.PermissionStatus
import io.github.nativra.permissions.isGranted
import io.github.nativra.permissions.shouldShowRationale
import platform.Foundation.NSThread
import platform.UIKit.UIDevice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Injected EventKit boundary only: never requests system access or reads real calendar data. */
class CalendarPermissionDispatchTest {
    @Test
    fun legacyReadAndWriteDispatchOnlyLegacyApi() {
        for (mode in CalendarAccessMode.entries) {
            val store = FakeStore()
            assertTrue(request(mode, 16, store))
            assertEquals(listOf(CalendarRequestKind.Legacy), store.requests)
        }
    }

    @Test
    fun modernReadAndWriteDispatchDistinctApis() {
        for ((mode, kind) in listOf(CalendarAccessMode.Read to CalendarRequestKind.FullAccess,
                CalendarAccessMode.Write to CalendarRequestKind.WriteOnly)) {
            val store = FakeStore()
            assertTrue(request(mode, 17, store))
            assertEquals(listOf(kind), store.requests)
        }
    }

    @Test
    fun runningSimulatorSelectsTheExactEventKitRequestAndPurposeKey() {
        val major = UIDevice.currentDevice.systemVersion.substringBefore('.').toInt()
        for (mode in CalendarAccessMode.entries) {
            val (expectedKind, expectedKey) = when {
                major < 17 -> CalendarRequestKind.Legacy to "NSCalendarsUsageDescription"
                mode == CalendarAccessMode.Read -> CalendarRequestKind.FullAccess to "NSCalendarsFullAccessUsageDescription"
                else -> CalendarRequestKind.WriteOnly to "NSCalendarsWriteOnlyAccessUsageDescription"
            }
            val store = FakeStore()
            val keys = mutableListOf<String>()
            val helper = CalendarPermissionHelper(mode, store, configured = { kind ->
                val key = calendarUsageDescriptionKey(kind)
                keys += key
                key == expectedKey
            })
            assertTrue(request(helper))
            assertEquals(listOf(expectedKey), keys)
            assertEquals(listOf(expectedKind), store.requests)
        }
    }

    @Test
    fun missingMatchingPurposeStringPreventsEveryKindOfNativeRequest() {
        val keys = listOf("NSCalendarsUsageDescription", "NSCalendarsFullAccessUsageDescription",
            "NSCalendarsWriteOnlyAccessUsageDescription")
        val cases = listOf(
            Triple(16, CalendarAccessMode.Read, keys[0]),
            Triple(16, CalendarAccessMode.Write, keys[0]),
            Triple(17, CalendarAccessMode.Read, keys[1]),
            Triple(17, CalendarAccessMode.Write, keys[2]),
        )
        for ((version, mode, missingKey) in cases) {
            val store = FakeStore()
            val configuredKeys = keys - missingKey
            val helper = CalendarPermissionHelper(mode, store, { version }) { kind ->
                calendarUsageDescriptionKey(kind) in configuredKeys
            }
            assertFalse(request(helper), "iOS $version $mode requires $missingKey")
            assertTrue(store.requests.isEmpty())
            val snapshot = snapshot(helper)
            assertFalse(snapshot.status.isGranted)
            assertFalse(snapshot.status.shouldShowRationale)
            assertEquals(PermissionRequestOutcome.ConfigurationError, snapshot.details.lastRequest)
            assertEquals(PermissionRequestability.ConfigurationError, snapshot.details.requestability)
        }
    }

    @Test
    fun unknownVersionPreventsNativeRequest() {
        val store = FakeStore()
        assertFalse(request(CalendarAccessMode.Read, null, store))
        assertTrue(store.requests.isEmpty())
    }

    @Test
    fun grantedStatusDoesNotPromptOrRequireAKey() {
        for (version in listOf(16, 17)) {
            for (mode in CalendarAccessMode.entries) {
                val store = FakeStore(status = CalendarAuthorization.Full)
                val helper = CalendarPermissionHelper(mode, store, { version }) { error("Already granted") }
                assertTrue(request(helper))
                assertTrue(store.requests.isEmpty())
                val snapshot = snapshot(helper)
                assertTrue(snapshot.status.isGranted)
                assertEquals(PermissionAccess.Full, snapshot.details.access)
                assertEquals(PermissionRequestability.NotRequired, snapshot.details.requestability)
            }
        }
    }

    @Test
    fun deniedAndRestrictedNeverCheckKeysOrDispatch() {
        val cases = listOf(
            CalendarAuthorization.Denied to PermissionRequestability.SettingsOnly,
            CalendarAuthorization.Restricted to PermissionRequestability.Restricted,
        )
        for ((authorization, requestability) in cases) {
            for (mode in CalendarAccessMode.entries) {
                val store = FakeStore(status = authorization)
                val helper = CalendarPermissionHelper(mode, store) { error("Native access is blocked") }
                assertFalse(request(helper))
                assertTrue(store.requests.isEmpty())
                val snapshot = snapshot(helper)
                assertFalse(snapshot.status.isGranted)
                assertEquals(PermissionAccess.None, snapshot.details.access)
                assertEquals(requestability, snapshot.details.requestability)
                assertNull(snapshot.details.lastRequest)
            }
        }
    }

    @Test
    fun writeOnlyReadUpgradeUsesFullAccessButWriteDoesNotPrompt() {
        val readStore = FakeStore(status = CalendarAuthorization.WriteOnly)
        val read = snapshot(CalendarPermissionHelper(CalendarAccessMode.Read, readStore))
        assertFalse(read.status.isGranted)
        assertEquals(PermissionAccess.WriteOnly, read.details.access)
        assertEquals(PermissionRequestability.Requestable, read.details.requestability)
        assertTrue(request(CalendarAccessMode.Read, 17, readStore))
        assertEquals(listOf(CalendarRequestKind.FullAccess), readStore.requests)
        val writeStore = FakeStore(status = CalendarAuthorization.WriteOnly)
        val write = CalendarPermissionHelper(CalendarAccessMode.Write, writeStore) { error("Already granted") }
        assertTrue(request(write))
        assertTrue(writeStore.requests.isEmpty())
        assertEquals(PermissionAccess.WriteOnly, snapshot(write).details.access)
        assertEquals(PermissionRequestability.NotRequired, snapshot(write).details.requestability)
    }

    @Test
    fun nativeErrorAndDenialCompleteFalseWithDistinctOutcomes() {
        val cases = listOf(
            FakeStore(failed = true) to PermissionRequestOutcome.Failed,
            FakeStore(granted = false) to PermissionRequestOutcome.Denied,
        )
        for ((store, outcome) in cases) {
            val helper = CalendarPermissionHelper(CalendarAccessMode.Read, store, { 17 }) { true }
            assertFalse(request(helper))
            assertEquals(listOf(CalendarRequestKind.FullAccess), store.requests)
            assertEquals(outcome, snapshot(helper).details.lastRequest)
        }
    }

    @Test
    fun statusReflectsWriteOnlyAndRefreshesAfterSettingsChange() {
        assertTrue(NSThread.isMainThread, "Native test runner must drive the main thread")
        val store = FakeStore(status = CalendarAuthorization.WriteOnly)
        val helper = CalendarPermissionHelper(CalendarAccessMode.Read, store, { 17 }, { true })
        var status: PermissionStatus? = null
        helper.getPermissionStatus { status = it }
        assertFalse(assertIs<PermissionStatus.Denied>(status).shouldShowRationale)
        store.status = CalendarAuthorization.Full
        helper.getPermissionStatus { status = it }
        assertIs<PermissionStatus.Granted>(status)
    }
}

private fun request(
    mode: CalendarAccessMode,
    version: Int?,
    store: FakeStore,
): Boolean = request(CalendarPermissionHelper(mode, store, { version }) { true })

private fun request(helper: CalendarPermissionHelper): Boolean {
    assertTrue(NSThread.isMainThread, "Native test runner must drive the main thread")
    val results = mutableListOf<Boolean>()
    helper.launchPermissionRequest {
        assertTrue(NSThread.isMainThread)
        results += it
    }
    assertEquals(1, results.size, "A calendar request must complete exactly once")
    return results.single()
}

private fun snapshot(helper: CalendarPermissionHelper): PermissionSnapshot {
    assertTrue(NSThread.isMainThread)
    var value: PermissionSnapshot? = null
    helper.getPermissionSnapshot { value = it }
    return assertNotNull(value)
}

private class FakeStore(
    var status: CalendarAuthorization = CalendarAuthorization.NotDetermined,
    private val granted: Boolean = true,
    private val failed: Boolean = false,
) : CalendarEventStore {
    val requests = mutableListOf<CalendarRequestKind>()
    override fun authorization(): CalendarAuthorization {
        assertTrue(NSThread.isMainThread)
        return status
    }
    override fun request(kind: CalendarRequestKind, completion: (Boolean, Boolean) -> Unit) {
        assertTrue(NSThread.isMainThread)
        requests += kind
        completion(granted, failed)
    }
}
