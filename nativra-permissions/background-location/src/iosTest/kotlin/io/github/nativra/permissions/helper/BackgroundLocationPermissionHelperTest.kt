@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted

class BackgroundLocationPermissionHelperTest {
    @Test
    fun initialNotDeterminedWaitsForAlwaysGrant() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusNotDetermined)
        fixture.manager.emit(kCLAuthorizationStatusNotDetermined, modern = true)
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
        assertEquals(1, fixture.manager.requests)
    }

    @Test
    fun initialNotDeterminedWaitsForDenial() {
        val fixture = BackgroundLocationFixture()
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
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusRestricted)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(false), results)
    }

    @Test
    fun unknownAuthorizationDoesNotRetireThePendingRequest() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(unknownBackgroundAuthorization, modern = true)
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
            unknownBackgroundAuthorization to PermissionStatus.Denied(false),
            kCLAuthorizationStatusAuthorizedAlways to PermissionStatus.Granted,
            kCLAuthorizationStatusAuthorizedWhenInUse to PermissionStatus.Denied(false),
        )
        for ((authorization, permissionStatus) in expected) {
            val fixture = BackgroundLocationFixture()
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
            kCLAuthorizationStatusDenied to false,
            kCLAuthorizationStatusRestricted to false,
        )
        for ((authorization, granted) in expected) {
            val fixture = BackgroundLocationFixture()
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
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest { results.add("first:$it") }
        fixture.helper.launchPermissionRequest { results.add("second:$it") }
        fixture.helper.launchPermissionRequest { results.add("third:$it") }
        assertEquals(1, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf("first:true", "second:true", "third:true"), results)
    }

    @Test
    fun reentrantPendingRequestSurvivesPreviousCompletion() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
        }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf("first:true"), results)
        assertEquals(2, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("first:true", "next:false"), results)
    }

    @Test
    fun reentrantDeterminedRequestCompletesSynchronously() {
        val fixture = BackgroundLocationFixture()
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
        val fixture = BackgroundLocationFixture()
        fixture.manager.onRequest = {
            if (fixture.manager.requests == 1) {
                fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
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
        val fixture = BackgroundLocationFixture()
        val failure = IllegalStateException("callback failure")
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
            throw failure
        }
        fixture.helper.launchPermissionRequest { results.add("coalesced:$it") }
        assertSame(failure, assertFailsWith<IllegalStateException> {
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        })
        assertEquals(listOf("coalesced:true"), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("coalesced:true", "next:false"), results)
    }

    @Test
    fun synchronousCallbackFailureCannotClearTheNewRequest() {
        val fixture = BackgroundLocationFixture()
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
        val fixture = BackgroundLocationFixture()
        val firstFailure = IllegalStateException("first")
        val secondFailure = IllegalArgumentException("second")
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { throw firstFailure }
        fixture.helper.launchPermissionRequest { throw secondFailure }
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertSame(firstFailure, assertFailsWith<IllegalStateException> {
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        })
        assertEquals(listOf(secondFailure), firstFailure.suppressedExceptions)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true)
        assertEquals(listOf(true), results)
    }

    @Test
    fun disposalWhilePendingDetachesAndDropsEveryCallback() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertNotNull(fixture.manager.delegate)
        fixture.helper.dispose()
        fixture.helper.dispose()
        assertNull(fixture.manager.delegate)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.getPermissionStatus { error("status after disposal") }
        assertTrue(results.isEmpty())
        assertEquals(1, fixture.manager.requests)
        assertEquals(1, fixture.manager.detachments)
    }

    @Test
    fun retainedDelegateSelectorsDoNotDeliverOrQueryAfterDisposal() {
        val fixture = BackgroundLocationFixture()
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
        val helper = BackgroundLocationPermissionHelper(
            createManager = { creations++; ControlledBackgroundLocationManager() },
            dispatch = { it() },
        )
        helper.dispose()
        helper.launchPermissionRequest { error("request after disposal") }
        helper.getPermissionStatus { error("query after disposal") }
        assertEquals(0, creations)
    }

    @Test
    fun disposalFromCompletionStopsRemainingCoalescedCallbacks() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.helper.dispose()
        }
        fixture.helper.launchPermissionRequest { results.add("second:$it") }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf("first:true"), results)
        assertNull(fixture.manager.delegate)
    }

    @Test
    fun separateInstancesNeverSharePendingOwnership() {
        val first = BackgroundLocationFixture()
        val second = BackgroundLocationFixture()
        val results = mutableListOf<String>()
        first.helper.launchPermissionRequest { results.add("first:$it") }
        second.helper.launchPermissionRequest { results.add("second:$it") }
        val retained = assertNotNull(first.manager.delegate)
        first.helper.dispose()
        first.manager.emit(kCLAuthorizationStatusAuthorizedAlways, target = retained)
        assertTrue(results.isEmpty())
        second.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("second:false"), results)
        assertEquals(1, first.manager.requests)
        assertEquals(1, second.manager.requests)
    }

    @Test
    fun modernAndDeprecatedDelegateOrdersCompleteOnlyOnce() {
        for (modernFirst in listOf(false, true)) {
            val fixture = BackgroundLocationFixture()
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results.add(it) }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = modernFirst)
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = !modernFirst)
            assertEquals(listOf(true), results)
            fixture.helper.dispose()
        }
    }

    @Test
    fun lateDeprecatedPayloadCannotCompleteAReentrantRequest() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest {
            results.add(it)
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add(next) }
        }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)

        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, updateStatus = false)
        assertEquals(listOf(true), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf(true, false), results)
        fixture.helper.dispose()
    }

    @Test
    fun immediateTimeoutCancelsItsTimerAndDoesNotLaunchNativeRequest() {
        val manager = ControlledBackgroundLocationManager()
        var cancelledTimers = 0
        val helper = BackgroundLocationPermissionHelper({ manager }, { it() }, scheduleTimeout = { expire ->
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
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<String>()
        fixture.helper.launchPermissionRequest {
            results.add("first:$it")
            fixture.manager.status = kCLAuthorizationStatusNotDetermined
            fixture.helper.launchPermissionRequest { next -> results.add("next:$next") }
        }
        fixture.dispatcher.paused = true
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true)
        fixture.dispatcher.paused = false
        fixture.dispatcher.runNext()
        fixture.dispatcher.runNext()
        assertEquals(listOf("first:true"), results)
        fixture.manager.emit(kCLAuthorizationStatusDenied)
        assertEquals(listOf("first:true", "next:false"), results)
    }

    @Test
    fun queuedLaunchQueryAndCompletionCannotOutliveDisposal() {
        val fixture = BackgroundLocationFixture()
        fixture.helper.launchPermissionRequest { error("completion after disposal") }
        fixture.dispatcher.paused = true
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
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
        val fixture = BackgroundLocationFixture()
        val failure = IllegalStateException("native launch failure")
        fixture.manager.onRequest = { throw failure }
        val results = mutableListOf<Boolean>()
        assertSame(failure, assertFailsWith<IllegalStateException> {
            fixture.helper.launchPermissionRequest { results.add(it) }
        })
        fixture.manager.onRequest = {}
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
        assertEquals(2, fixture.manager.requests)
    }

    @Test
    fun managerCreationAndRequestAreConfinedToInjectedDispatch() {
        val dispatcher = ControlledBackgroundLocationDispatcher()
        val manager = ControlledBackgroundLocationManager()
        var creations = 0
        val helper = BackgroundLocationPermissionHelper(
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
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.helper.getPermissionStatus { assertEquals(PermissionStatus.Denied(false), it) }
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
    }

    @Test
    fun synchronousInitialDelegateEventDoesNotLaunchOrCompleteTwice() {
        val fixture = BackgroundLocationFixture()
        fixture.manager.onAttach = { fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways) }
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertEquals(listOf(true), results)
        assertEquals(0, fixture.manager.requests)
    }

    @Test
    fun notDeterminedThroughWhenInUseRetainsTheGenerationUntilAlways() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true)
        fixture.helper.getPermissionSnapshot {
            assertEquals(PermissionAccess.Limited, it.details.access)
            assertNull(it.details.lastRequest)
        }
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways, modern = true)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
        assertEquals(1, fixture.manager.requests)
    }

    @Test
    fun deferredDenialAndRestrictionCompleteEachWaiterOnce() {
        for (terminal in listOf(kCLAuthorizationStatusDenied, kCLAuthorizationStatusRestricted)) {
            val fixture = BackgroundLocationFixture()
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results += it }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            fixture.helper.launchPermissionRequest { results += it }
            assertTrue(results.isEmpty())
            assertEquals(1, fixture.manager.requests)
            fixture.manager.emit(terminal)
            fixture.manager.emit(terminal, modern = true)
            assertEquals(listOf(false, false), results)
            fixture.helper.getPermissionSnapshot {
                assertEquals(if (terminal == kCLAuthorizationStatusRestricted) PermissionRequestOutcome.Restricted
                    else PermissionRequestOutcome.Denied, it.details.lastRequest)
            }
            fixture.helper.dispose()
        }
    }

    @Test
    fun allowOnceAndUnresolvedDeferredUpgradeTimeOutWithoutInventingDenial() {
        for (allowOnceExpires in listOf(false, true)) {
            val fixture = BackgroundLocationFixture()
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results += it }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            if (allowOnceExpires) fixture.manager.emit(kCLAuthorizationStatusNotDetermined)
            fixture.helper.getPermissionSnapshot { assertNull(it.details.lastRequest) }
            assertTrue(results.isEmpty())
            fixture.timeouts.single()()
            fixture.timeouts.single()()
            assertEquals(listOf(false), results)
            assertEquals(1, fixture.cancelledTimers)
            fixture.helper.getPermissionSnapshot { assertEquals(PermissionRequestOutcome.TimedOut, it.details.lastRequest) }
            // A later Settings upgrade refreshes access, without a second callback for the expired request.
            fixture.manager.status = kCLAuthorizationStatusAuthorizedAlways
            fixture.helper.getPermissionSnapshot { assertTrue(it.status.isGranted) }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
            assertEquals(listOf(false), results)
            fixture.helper.dispose()
        }
    }

    @Test
    fun settingsRefreshSettlesPendingUpgradeAndCancelsTimerExactlyOnce() {
        for (status in listOf(kCLAuthorizationStatusAuthorizedAlways, kCLAuthorizationStatusDenied)) {
            val fixture = BackgroundLocationFixture()
            val results = mutableListOf<Boolean>()
            fixture.helper.launchPermissionRequest { results += it }
            fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
            fixture.manager.status = status // Settings changed; no delegate event yet.
            fixture.helper.onRefresh()
            fixture.helper.getPermissionSnapshot { assertEquals(status == kCLAuthorizationStatusAuthorizedAlways, it.status.isGranted) }
            assertEquals(listOf(status == kCLAuthorizationStatusAuthorizedAlways), results)
            assertEquals(1, fixture.cancelledTimers)
            fixture.timeouts.single()()
            fixture.manager.emit(status, modern = true)
            assertEquals(1, results.size)
            fixture.helper.dispose()
        }
    }

    @Test
    fun timeoutRechecksAnUnreportedSettingsGrantBeforeReportingTimeout() {
        val fixture = BackgroundLocationFixture()
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results += it }
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse)
        fixture.manager.status = kCLAuthorizationStatusAuthorizedAlways
        fixture.timeouts.single()()
        assertEquals(listOf(true), results)
        fixture.helper.getPermissionSnapshot { assertEquals(PermissionRequestOutcome.Granted, it.details.lastRequest) }
        fixture.helper.dispose()
    }

    @Test
    fun alreadyWhenInUseRequestsAlwaysAndIgnoresRepeatedWhenInUse() {
        val fixture = BackgroundLocationFixture()
        fixture.manager.status = kCLAuthorizationStatusAuthorizedWhenInUse
        val results = mutableListOf<Boolean>()
        fixture.helper.launchPermissionRequest { results.add(it) }
        assertEquals(1, fixture.manager.requests)
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedWhenInUse, modern = true)
        assertTrue(results.isEmpty())
        fixture.manager.emit(kCLAuthorizationStatusAuthorizedAlways)
        assertEquals(listOf(true), results)
    }

    @Test
    fun unresolvedAlwaysUpgradeTimesOutAndCannotCompleteTheNextRequest() {
        val manager = ControlledBackgroundLocationManager()
        manager.status = kCLAuthorizationStatusAuthorizedWhenInUse
        val timers = mutableListOf<() -> Unit>()
        val helper = BackgroundLocationPermissionHelper({ manager }, { it() }, scheduleTimeout = {
            timers += it
            val cancel: () -> Unit = {}
            cancel
        }, isConfigured = { true })
        val results = mutableListOf<Boolean>()
        try {
            helper.launchPermissionRequest { results += it }
            timers.first()()
            assertEquals(listOf(false), results)
            helper.getPermissionSnapshot {
                assertEquals(io.github.nativra.permissions.PermissionRequestOutcome.TimedOut, it.details.lastRequest)
            }
            helper.launchPermissionRequest { results += it }
            timers.first()()
            assertEquals(listOf(false), results)
            manager.emit(kCLAuthorizationStatusAuthorizedAlways)
            assertEquals(listOf(false, true), results)
        } finally {
            helper.dispose()
        }
    }

    @Test
    fun missingAlwaysUsageDescriptionsFailClosedWithoutCallingCoreLocation() {
        val manager = ControlledBackgroundLocationManager().apply {
            status = kCLAuthorizationStatusAuthorizedWhenInUse
        }
        var configured = false
        var timeoutScheduled = 0
        val helper = BackgroundLocationPermissionHelper(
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

            configured = true
            helper.launchPermissionRequest { results += it }
            assertEquals(1, manager.requests)
            manager.emit(kCLAuthorizationStatusAuthorizedAlways)
            assertEquals(listOf(false, true), results)
        } finally {
            helper.dispose()
        }
    }
}

private val unknownBackgroundAuthorization =
    kCLAuthorizationStatusAuthorizedWhenInUse + kCLAuthorizationStatusAuthorizedAlways

private class BackgroundLocationFixture {
    val manager = ControlledBackgroundLocationManager()
    val dispatcher = ControlledBackgroundLocationDispatcher()
    val timeouts = mutableListOf<() -> Unit>()
    var cancelledTimers = 0
    val helper = BackgroundLocationPermissionHelper({ manager }, dispatcher::dispatch, scheduleTimeout = {
        timeouts += it
        val cancel: () -> Unit = { cancelledTimers++ }
        cancel
    }, isConfigured = { true })
}

internal class ControlledBackgroundLocationManager : BackgroundLocationPermissionManager {
    var status: CLAuthorizationStatus = kCLAuthorizationStatusNotDetermined
    var requests = 0
        private set
    var statusReads = 0
        private set
    var detachments = 0
        private set
    var onRequest: () -> Unit = {}
    var onAttach: () -> Unit = {}

    override var delegate: BackgroundLocationManagerDelegate? = null
        set(value) {
            field = value
            if (value == null) detachments++ else onAttach()
        }

    override fun authorizationStatus(): CLAuthorizationStatus {
        statusReads++
        return status
    }

    override fun requestAuthorization() {
        requests++
        onRequest()
    }

    fun emit(
        authorization: CLAuthorizationStatus,
        modern: Boolean = false,
        target: BackgroundLocationManagerDelegate? = delegate,
        updateStatus: Boolean = true,
    ) {
        if (updateStatus) status = authorization
        if (modern) target?.authorizationChanged()
        else target?.authorizationChanged(authorization)
    }
}

private class ControlledBackgroundLocationDispatcher {
    var paused = false
    private val pending = mutableListOf<() -> Unit>()

    fun dispatch(action: () -> Unit) {
        if (paused) pending.add(action) else action()
    }

    fun runNext() {
        pending.removeAt(0).invoke()
    }
}
