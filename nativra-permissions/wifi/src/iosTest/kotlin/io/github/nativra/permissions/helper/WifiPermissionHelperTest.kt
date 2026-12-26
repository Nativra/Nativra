package io.github.nativra.permissions.helper

import io.github.nativra.permissions.ExperimentalPermissionsApi
import io.github.nativra.permissions.PermissionAccess
import io.github.nativra.permissions.PermissionRequestOutcome
import io.github.nativra.permissions.shouldShowRationale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalPermissionsApi::class)
class WifiPermissionHelperTest {
    @Test
    fun passiveReadsAndRefreshNeverCreateAProbeEvenAfterAGrant() {
        var probes = 0
        var stopped = false
        var completions = 0
        lateinit var complete: (PermissionRequestOutcome) -> Unit
        val helper = WifiPermissionHelper(
            createProbe = {
                probes++
                object : LocalNetworkProbe {
                    override fun start(onResult: (PermissionRequestOutcome) -> Unit) { complete = onResult }
                    override fun stop() { stopped = true }
                }
            },
            isConfigured = { true },
            isActive = { true },
            scheduleTimeout = { {} },
        )

        helper.getPermissionSnapshot { assertEquals(PermissionAccess.Unknown, it.details.access) }
        helper.onRefresh()
        assertEquals(0, probes)

        helper.launchPermissionRequest {
            assertTrue(it)
            assertTrue(stopped)
            completions++
        }
        helper.onRefresh()
        helper.getPermissionSnapshot { assertEquals(PermissionAccess.Unknown, it.details.access) }
        assertEquals(1, probes)
        assertEquals(0, completions)
        assertFalse(stopped)
        complete(PermissionRequestOutcome.Granted)
        assertEquals(1, completions)
        helper.getPermissionSnapshot { assertEquals(PermissionAccess.Full, it.details.access) }
        helper.onRefresh()
        helper.getPermissionSnapshot {
            assertEquals(PermissionAccess.Unknown, it.details.access)
            assertNull(it.details.lastRequest)
        }
        assertEquals(1, probes)
        helper.dispose()
    }

    @Test
    fun unavailablePrerequisitesPreventProbeCreationAndReportDistinctOutcomes() {
        var configured = false
        val helper = WifiPermissionHelper(
            createProbe = { error("probe created without prerequisites") },
            isConfigured = { configured },
            isActive = { false },
        )

        helper.launchPermissionRequest { assertFalse(it) }
        helper.getPermissionSnapshot {
            assertEquals(PermissionRequestOutcome.ConfigurationError, it.details.lastRequest)
        }
        configured = true

        helper.launchPermissionRequest { assertFalse(it) }
        helper.getPermissionSnapshot {
            assertEquals(PermissionRequestOutcome.AppInactive, it.details.lastRequest)
        }
        helper.dispose()
    }

    @Test
    fun overlappingAliasesShareOneProbeAndBackgroundingCancelsAsAppInactive() {
        var probes = 0
        var stops = 0
        lateinit var complete: (PermissionRequestOutcome) -> Unit
        lateinit var fireBackground: () -> Unit
        val owner = LocalNetworkProbeOwner(
            createProbe = {
                probes++
                object : LocalNetworkProbe {
                    override fun start(onResult: (PermissionRequestOutcome) -> Unit) { complete = onResult }
                    override fun stop() { stops++ }
                }
            },
            isConfigured = { true },
            isActive = { true },
            scheduleTimeout = { {} },
            observeBackground = { cb -> fireBackground = cb; {} },
            dispatch = { it() },
        )
        val wifiAccess = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        val wifiChange = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        val wifiNearby = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        val results = mutableListOf<Boolean>()

        wifiAccess.launchPermissionRequest { results += it }
        wifiChange.launchPermissionRequest { results += it }
        wifiNearby.launchPermissionRequest { results += it }
        assertEquals(1, probes)
        assertEquals(0, stops)

        complete(PermissionRequestOutcome.Granted)
        assertEquals(listOf(true, true, true), results)
        assertEquals(1, stops)

        // Second probe interrupted by app backgrounding reports AppInactive (not Denied/TimedOut).
        var secondResult: Boolean? = null
        wifiAccess.launchPermissionRequest { secondResult = it }
        assertEquals(2, probes)
        fireBackground()
        assertEquals(false, secondResult)
        assertEquals(2, stops)
        wifiAccess.getPermissionSnapshot {
            assertEquals(PermissionRequestOutcome.AppInactive, it.details.lastRequest)
            assertEquals(PermissionAccess.Unknown, it.details.access)
        }

        // Disposing the last active waiter mid-probe stops the underlying Network.framework probe immediately.
        wifiAccess.launchPermissionRequest { error("Disposed waiter must not receive callback") }
        assertEquals(3, probes)
        wifiAccess.dispose()
        wifiChange.dispose()
        wifiNearby.dispose()
        assertEquals(3, stops)
        assertFalse(owner.hasActiveProbe)
    }

    @Test
    fun policyDeniedOutcomePropagatesAcrossAliasesStopsProbeAndResetsOnRefresh() {
        var stops = 0
        lateinit var complete: (PermissionRequestOutcome) -> Unit
        val owner = LocalNetworkProbeOwner(
            createProbe = {
                object : LocalNetworkProbe {
                    override fun start(onResult: (PermissionRequestOutcome) -> Unit) { complete = onResult }
                    override fun stop() { stops++ }
                }
            },
            isConfigured = { true },
            isActive = { true },
            scheduleTimeout = { {} },
            dispatch = { it() },
        )
        val wifiAccess = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        val wifiNearby = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        val results = mutableListOf<Boolean>()

        wifiAccess.launchPermissionRequest { results += it }
        wifiNearby.launchPermissionRequest { results += it }
        complete(PermissionRequestOutcome.Denied)

        assertEquals(listOf(false, false), results)
        assertEquals(1, stops)
        wifiAccess.getPermissionSnapshot { snapshot ->
            assertTrue(snapshot.status.shouldShowRationale)
            assertEquals(PermissionAccess.None, snapshot.details.access)
            assertEquals(PermissionRequestOutcome.Denied, snapshot.details.lastRequest)
        }
        wifiNearby.getPermissionSnapshot { snapshot ->
            assertEquals(PermissionAccess.None, snapshot.details.access)
            assertEquals(PermissionRequestOutcome.Denied, snapshot.details.lastRequest)
        }

        // Resume/refresh invalidates the cached probe outcome without restarting a probe,
        // and propagates invalidation to sibling aliases without requiring their own onRefresh().
        wifiAccess.onRefresh()
        wifiAccess.getPermissionSnapshot { snapshot ->
            assertEquals(PermissionAccess.Unknown, snapshot.details.access)
            assertNull(snapshot.details.lastRequest)
        }
        wifiNearby.getPermissionSnapshot { snapshot ->
            assertEquals(PermissionAccess.Unknown, snapshot.details.access)
            assertNull(snapshot.details.lastRequest)
        }
        wifiAccess.dispose()
        wifiNearby.dispose()
    }

    @Test
    fun createProbeFailureDoesNotDeadlockSubsequentLocalNetworkRequests() {
        var attempts = 0
        lateinit var complete: (PermissionRequestOutcome) -> Unit
        val owner = LocalNetworkProbeOwner(
            createProbe = {
                attempts++
                if (attempts == 1) error("transient probe init failure")
                object : LocalNetworkProbe {
                    override fun start(onResult: (PermissionRequestOutcome) -> Unit) { complete = onResult }
                    override fun stop() = Unit
                }
            },
            isConfigured = { true },
            isActive = { true },
            scheduleTimeout = { {} },
            dispatch = { it() },
        )
        val helper = WifiPermissionHelper(dispatch = { it() }, probeOwner = owner)
        try {
            kotlin.test.assertFailsWith<IllegalStateException> {
                helper.launchPermissionRequest { error("first attempt should throw") }
            }
            assertFalse(owner.hasActiveProbe)

            val results = mutableListOf<Boolean>()
            helper.launchPermissionRequest { results += it }
            complete(PermissionRequestOutcome.Granted)
            assertEquals(listOf(true), results)
        } finally {
            helper.dispose()
        }
    }
}
