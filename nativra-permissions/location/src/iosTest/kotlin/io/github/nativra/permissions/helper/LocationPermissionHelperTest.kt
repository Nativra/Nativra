@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.PermissionAccess
import io.github.nativra.permissions.PermissionRequestOutcome
import io.github.nativra.permissions.PermissionRequestability
import io.github.nativra.permissions.PermissionSnapshot
import io.github.nativra.permissions.PermissionStatus
import io.github.nativra.permissions.shouldShowRationale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.kCLAuthorizationStatusAuthorized
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted

class LocationPermissionHelperTest {
    @Test
    fun fineReportsObservedAccuracyWithoutStartingAPurposeKeyRequest() {
        val manager = ControlledLocationManager().apply {
            status = kCLAuthorizationStatusAuthorizedWhenInUse
            preciseAccuracy = false
        }
        val helper = LocationPermissionHelper({ manager }, { it() }, requirePrecise = true)
        val snapshots = mutableListOf<PermissionSnapshot>()
        val results = mutableListOf<Boolean>()
        try {
            helper.getPermissionSnapshot { snapshots += it }
            helper.launchPermissionRequest { results += it }
            helper.getPermissionSnapshot { snapshots += it }
            assertEquals(listOf(false), results)
            assertEquals(0, manager.requests)
            for (snapshot in snapshots) {
                assertEquals(PermissionStatus.Denied(true), snapshot.status)
                assertEquals(PermissionAccess.Approximate, snapshot.details.access)
                assertEquals(PermissionRequestability.SettingsOnly, snapshot.details.requestability)
                assertEquals("foreground-location", snapshot.details.capability)
                assertNull(snapshot.details.lastRequest)
            }
            assertEquals(2, snapshots.size)

            manager.preciseAccuracy = true
            helper.getPermissionSnapshot { snapshots += it }
            assertEquals(PermissionStatus.Granted, snapshots.last().status)
            assertEquals(PermissionAccess.Full, snapshots.last().details.access)
            assertEquals(PermissionRequestability.NotRequired, snapshots.last().details.requestability)
            assertEquals(0, manager.requests)
        } finally {
            helper.dispose()
        }
    }

    @Test
    fun initialNotDeterminedWaitsForGrant() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusNotDetermined)
        fixture.manager.emit(kCLAuthorizationStatusNotDetermined, modern = true)
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf(true), results)
        assertEquals(1, fixture.manager.requests)
    }

    @Test
    fun initialNotDeterminedWaitsForDenial() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusNotDetermined)
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusDenied, modern = true)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf(false), results)
    }

    @Test
    fun restrictedIsTerminalWithoutGrant() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusRestricted)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf(false), results)
    }

    @Test
    fun unknownAuthorizationDoesNotRetireThePendingRequest() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(unknownLocationAuthorization, modern = true)
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
    }

    @Test
    fun statusQueriesPreserveExistingGrantAndRationaleMapping() {
        val expected = listOf(
            kCLAuthorizationStatusNotDetermined to PermissionStatus.Denied(false),
            kCLAuthorizationStatusDenied to PermissionStatus.Denied(true),
            kCLAuthorizationStatusRestricted to PermissionStatus.Denied(true),
            unknownLocationAuthorization to PermissionStatus.Denied(false),
            kCLAuthorizationStatusAuthorized to PermissionStatus.Granted,
            kCLAuthorizationStatusAuthorizedAlways to PermissionStatus.Granted,
            kCLAuthorizationStatusAuthorizedWhenInUse to PermissionStatus.Granted,
        )
        for ((authorization, permissionStatus) in expected) {
            val fixture = LocationFixture()
            fixture.manager.status = authorization
            val results = mutableListOf<PermissionStatus>()
            fixture.helper.getPermissionStatus { results.add(it) }
            assertEquals(listOf(permissionStatus), results)
            assertEquals(0, fixture.manager.requests)
            fixture.helper.dispose()
        }
    }

    @Test
    fun determinedStatusesCompleteSynchronouslyWithoutNativeRequests() {
        val expected = listOf(
            kCLAuthorizationStatusAuthorizedAlways to true,
            kCLAuthorizationStatusAuthorizedWhenInUse to true,
            kCLAuthorizationStatusDenied to false,
            kCLAuthorizationStatusRestricted to false,
        )
        for ((authorization, granted) in expected) {
            val fixture = LocationFixture()
            fixture.manager.status = authorization
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results.add(it) }
            assertEquals(listOf(granted), results)
            assertEquals(0, fixture.manager.requests)
            fixture.helper.dispose()
        }
    }

    @Test
    fun overlappingLaunchesCoalesceWithoutReplacingEitherCallback() {
        val fixture = LocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest { results.add("first:$it") }
        fixture.helper.launchPermissionRequest { results.add("second:$it") }
        fixture.helper.launchPermissionRequest { results.add("third:$it") }
        assertEquals(1, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf("first:true", "second:true", "third:true"), results)
    }

    @Test
    fun reentrantPendingRequestSurvivesPreviousCompletion() {
        val fixture = LocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
        }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf("first:true"), results)
        assertEquals(2, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("first:true", "next:false"), results)
    }

    @Test
    fun reentrantDeterminedRequestCompletesSynchronously() {
        val fixture = LocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
            results.add("returned")
        }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf("first:true", "next:true", "returned"), results)
        assertEquals(1, fixture.manager.requests)
    }

    @Test
    fun synchronousNativeCompletionRetiresBeforeReentrantRequest() {
        val fixture = LocationFixture()
        fixture.manager.onRequest = {
            if (fixture.manager.requests == 1) {
                fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            }
        }
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
        }
        assertEquals(2, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("first:true", "next:false"), results)
    }

    @Test
    fun callbackFailureKeepsCoalescedDeliveryAndReentrantOwnership() {
        val fixture = LocationFixture()
        val failure = IllegalStateException("callback failure")
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
            throw failure
        }
        fixture.helper.launchPermissionRequest { results.add("coalesced:$it") }
        assertSame(failure, assertFailsWith<IllegalStateException> {
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        })
        assertEquals(listOf("coalesced:true"), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("coalesced:true", "next:false"), results)
    }

    @Test
    fun synchronousCallbackFailureCannotClearTheNewRequest() {
        val fixture = LocationFixture()
        val failure = IllegalStateException("synchronous callback failure")
        fixture.manager.onRequest = {
            if (fixture.manager.requests == 1) {
                fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
            }
        }
        val results = mutableListOf<Boolean>()
        assertSame(failure, assertFailsWith<IllegalStateException> {
            fixture.helper.launchPermissionRequest {
                fixture.manager.status = kCLAuthorizationStatusNotDetermined
                fixture.helper.launchPermissionRequest { next -> results.add(next) }
                throw failure
            }
        })
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf(false), results)
        assertEquals(2, fixture.manager.requests)
    }

    @Test
    fun fanOutPreservesTheFirstExceptionAndRetiresAllOldCallbacks() {
        val fixture = LocationFixture()
        val firstFailure = IllegalStateException("first")
        val secondFailure = IllegalArgumentException("second")
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { throw firstFailure }
        fixture.helper.launchPermissionRequest { throw secondFailure }
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertSame(firstFailure, assertFailsWith<IllegalStateException> {
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        })
        assertEquals(listOf(secondFailure), firstFailure.suppressedExceptions)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true)
        assertEquals(listOf(true), results)
    }

    @Test
    fun disposalWhilePendingDetachesAndDropsEveryCallback() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertNotNull(fixture.manager.delegate)
        fixture.helper.dispose()
        fixture.helper.dispose()
        assertNull(fixture.manager.delegate)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.getPermissionStatus { error("status after disposal") }
        assertTrue(results.isEmpty())
        assertEquals(1, fixture.manager.requests)
        assertEquals(1, fixture.manager.detachments)
    }

    @Test
    fun retainedDelegateSelectorsDoNotDeliverOrQueryAfterDisposal() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        val retained = assertNotNull(fixture.manager.delegate)
        fixture.helper.dispose()
        val reads = fixture.manager.statusReads
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, target = retained)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true, target = retained)
        assertTrue(results.isEmpty())
        assertEquals(reads, fixture.manager.statusReads)
    }

    @Test
    fun disposalBeforeUseDoesNotCreateANativeManager() {
        var creations = 0
        val helper = LocationPermissionHelper(
            createManager = { creations++; ControlledLocationManager() },
            dispatch = { it() },
        )
        helper.dispose()
        helper.launchPermissionRequest { error("request after disposal") }
        helper.getPermissionStatus { error("query after disposal") }
        assertEquals(0, creations)
    }

    @Test
    fun disposalFromCompletionStopsRemainingCoalescedCallbacks() {
        val fixture = LocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.helper.dispose()
        }
        fixture.helper.launchPermissionRequest { results.add("second:$it") }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf("first:true"), results)
        assertNull(fixture.manager.delegate)
    }

    @Test
    fun separateInstancesNeverSharePendingOwnership() {
        val first = LocationFixture()
        val second = LocationFixture()
        val results = mutableListOf<String>()
        first.helper.launchPermissionRequest { results.add("first:$it") }
        second.helper.launchPermissionRequest { results.add("second:$it") }
        val retained = assertNotNull(first.manager.delegate)
        first.helper.dispose()
        first.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, target = retained)
        assertTrue(results.isEmpty())
        second.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("second:false"), results)
        assertEquals(1, first.manager.requests)
        assertEquals(1, second.manager.requests)
    }

    @Test
    fun modernAndDeprecatedDelegateOrdersCompleteOnlyOnce() {
        for (modernFirst in listOf(false, true)) {
            val fixture = LocationFixture()
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results.add(it) }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = modernFirst)
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = !modernFirst)
            assertEquals(listOf(true), results)
            fixture.helper.dispose()
        }
    }

    @Test
    fun lateDeprecatedPayloadCannotCompleteAReentrantRequest() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest {
            results.add(it)
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add(next) }
        }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)

        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, updateStatus = false)
        assertEquals(listOf(true), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf(true, false), results)
        fixture.helper.dispose()
    }

    @Test
    fun immediateTimeoutCancelsItsTimerAndDoesNotLaunchNativeRequest() {
        val manager = ControlledLocationManager()
        var cancelledTimers = 0
        val helper = LocationPermissionHelper({ manager }, { it() }, scheduleTimeout = { expire ->
            expire()
            val cancel: () -> Unit = { cancelledTimers++ }
            cancel
        }, isConfigured = { true })
        val results = mutableListOf<Boolean>()

        helper.launchPermissionRequest { results.add(it) }

        assertEquals(listOf(false), results)
        assertEquals(0, manager.requests)
        assertEquals(1, cancelledTimers)
        helper.dispose()
    }

    @Test
    fun queuedDuplicateCannotCompleteAReentrantGeneration() {
        val fixture = LocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
        }
        fixture.dispatcher.paused = true
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true)
        fixture.dispatcher.paused = false
        fixture.dispatcher.runNext()
        fixture.dispatcher.runNext()
        assertEquals(listOf("first:true"), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("first:true", "next:false"), results)
    }

    @Test
    fun queuedLaunchQueryAndCompletionCannotOutliveDisposal() {
        val fixture = LocationFixture()
        fixture.helper.launchPermissionRequest { error("completion after disposal") }
        fixture.dispatcher.paused = true
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        fixture.helper.launchPermissionRequest { error("launch after disposal") }
        fixture.helper.getPermissionStatus { error("query after disposal") }
        fixture.dispatcher.paused = false
        fixture.helper.dispose()
        repeat(3) { fixture.dispatcher.runNext() }
        assertNull(fixture.manager.delegate)
        assertEquals(1, fixture.manager.requests)
    }

    @Test
    fun nativeRequestFailureRetiresWithoutSyntheticDenial() {
        val fixture = LocationFixture()
        val failure = IllegalStateException("native launch failure")
        fixture.manager.onRequest = { throw failure }
        val results = mutableListOf<Boolean>()
        assertSame(failure, assertFailsWith<IllegalStateException> {
            fixture.helper.launchPermissionRequest { results.add(it) }
        })
        fixture.manager.onRequest = {}
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf(true), results)
        assertEquals(2, fixture.manager.requests)
    }

    @Test
    fun managerCreationAndRequestAreConfinedToInjectedDispatch() {
        val dispatcher = ControlledLocationDispatcher()
        val manager = ControlledLocationManager()
        var creations = 0
        val helper = LocationPermissionHelper(
            createManager = { creations++; manager },
            dispatch = dispatcher::dispatch,
            isConfigured = { true },
        )
        dispatcher.paused = true
        helper.launchPermissionRequest {}
        assertEquals(0, creations)
        assertEquals(0, manager.requests)
        dispatcher.paused = false
        dispatcher.runNext()
        assertEquals(1, creations)
        assertEquals(1, manager.requests)
        helper.dispose()
    }

    @Test
    fun statusQueriesDoNotRetireAPendingRequest() {
        val fixture = LocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.getPermissionStatus { assertEquals(PermissionStatus.Denied(false), it) }
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        assertEquals(listOf(true), results)
    }

    @Test
    fun synchronousInitialDelegateEventDoesNotLaunchOrCompleteTwice() {
        val fixture = LocationFixture()
        fixture.manager.onAttach = { fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways) }
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertEquals(listOf(true), results)
        assertEquals(0, fixture.manager.requests)
    }

    @Test
    fun missingWhenInUseUsageDescriptionFailsClosedWithoutCallingCoreLocation() {
        val manager = ControlledLocationManager()
        var configured = false
        var timeoutScheduled = 0
        val helper = LocationPermissionHelper(
            createManager = { manager },
            dispatch = { it() },
            scheduleTimeout = {
                timeoutScheduled++
                val cancel: () -> Unit = {}
                cancel
            },
            isConfigured = { configured },
        )
        val results = mutableListOf<Boolean>()
        try {
            // Passive status read never requires Info.plist keys.
            helper.getPermissionSnapshot { snapshot ->
                assertEquals(PermissionRequestability.Requestable, snapshot.details.requestability)
                assertNull(snapshot.details.lastRequest)
            }
            helper.launchPermissionRequest { results += it }
            assertEquals(listOf(false), results)
            assertEquals(0, manager.requests)
            assertEquals(0, timeoutScheduled)
            helper.getPermissionSnapshot { snapshot ->
                assertEquals(PermissionRequestOutcome.ConfigurationError, snapshot.details.lastRequest)
                assertEquals(PermissionRequestability.ConfigurationError, snapshot.details.requestability)
                assertFalse(snapshot.status.shouldShowRationale)
            }

            // Re-evaluating dynamically once configured proceeds cleanly.
            configured = true
            helper.launchPermissionRequest { results += it }
            assertEquals(1, manager.requests)
            manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            assertEquals(listOf(false, true), results)
        } finally {
            helper.dispose()
        }
    }

    @Test
    fun determinedStatusesShortCircuitEvenWhenUsageDescriptionIsMissing() {
        val manager = ControlledLocationManager().apply {
            status = kCLAuthorizationStatusAuthorizedWhenInUse
        }
        val helper = LocationPermissionHelper(
            createManager = { manager },
            dispatch = { it() },
            isConfigured = { false },
        )
        val results = mutableListOf<Boolean>()
        try {
            helper.launchPermissionRequest { results += it }
            assertEquals(listOf(true), results)
            assertEquals(0, manager.requests)
        } finally {
            helper.dispose()
        }
    }
}

private val unknownLocationAuthorization =
    kCLAuthorizationStatusAuthorizedWhenInUse + kCLAuthorizationStatusAuthorizedAlways

private class LocationFixture {
    val manager = ControlledLocationManager()
    val dispatcher = ControlledLocationDispatcher()
    val helper = LocationPermissionHelper({ manager }, dispatcher::dispatch, isConfigured = { true })
}

internal class ControlledLocationManager : LocationPermissionManager {
    var status: CLAuthorizationStatus = kCLAuthorizationStatusNotDetermined
    var preciseAccuracy = true
    var requests = 0
        private set
    var statusReads = 0
        private set
    var detachments = 0
        private set
    var onRequest: () -> Unit = {}
    var onAttach: () -> Unit = {}

    override var delegate: LocationManagerDelegate? = null
        set(value) {
            field = value
            if (value == null) detachments++ else onAttach()
        }

    override fun authorizationStatus(): CLAuthorizationStatus {
        statusReads++
        return status
    }

    override fun hasPreciseAccuracy() = preciseAccuracy

    override fun requestAuthorization() {
        requests++
        onRequest()
    }

    fun emit(
        authorization: CLAuthorizationStatus,
        modern: Boolean = false,
        target: LocationManagerDelegate? = delegate,
        updateStatus: Boolean = true,
    ) {
        if (updateStatus) status = authorization
        if (modern) target?.authorizationChanged()
        else target?.authorizationChanged(authorization)
    }
}

private class ControlledLocationDispatcher {
    var paused = false
    private val pending = mutableListOf<() -> Unit>()

    fun dispatch(action: () -> Unit) {
        if (paused) pending.add(action) else action()
    }

    fun runNext() {
        pending.removeAt(0).invoke()
    }
}
