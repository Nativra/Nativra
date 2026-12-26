@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.permissions.helper

import io.github.nativra.permissions.*
import kotlin.test.*

class LocalNetworkPermissionPolicyTest {
    @Test fun passiveObservationIsUnknownNotAProbeOrAPermanentDenial() {
        val snapshot = localNetworkSnapshot()
        assertFalse(snapshot.status.isGranted)
        assertFalse(snapshot.status.shouldShowRationale)
        assertEquals(PermissionAccess.Unknown, snapshot.details.access)
        assertEquals("local-network-probe", snapshot.details.capability)
        assertNull(snapshot.details.lastRequest)
    }
    @Test fun errorsAndTimeoutsDoNotBecomeUserDenial() {
        listOf(PermissionRequestOutcome.Failed, PermissionRequestOutcome.TimedOut,
            PermissionRequestOutcome.ConfigurationError, PermissionRequestOutcome.AppInactive).forEach {
            val snapshot = localNetworkSnapshot(it)
            assertEquals(it, snapshot.details.lastRequest)
            assertFalse(snapshot.status.shouldShowRationale)
            assertEquals(PermissionAccess.Unknown, snapshot.details.access)
        }
    }
    @Test fun publicationIsReportedAsLocalNetworkScopeOnly() {
        val snapshot = localNetworkSnapshot(PermissionRequestOutcome.Granted)
        assertTrue(snapshot.status.isGranted)
        assertEquals("local-network-probe", snapshot.details.capability)
    }
    @Test fun configurationRequiresBothUsageTextAndDeclaredBonjourService() {
        assertFalse(localNetworkConfigurationValid(null, listOf("_lnp._tcp")))
        assertFalse(localNetworkConfigurationValid(" ", listOf("_lnp._tcp")))
        assertFalse(localNetworkConfigurationValid("Find devices", null))
        assertFalse(localNetworkConfigurationValid("Find devices", listOf("_http._tcp")))
        assertTrue(localNetworkConfigurationValid("Find devices", listOf("_lnp._tcp")))
        assertTrue(localNetworkConfigurationValid("Find devices", listOf("_lnp._tcp.")))
        val cfg = localNetworkSnapshot(PermissionRequestOutcome.ConfigurationError)
        assertEquals(PermissionRequestability.ConfigurationError, cfg.details.requestability)
    }

    @Test fun explicitOsDenialMapsToSettingsOnlyWithoutConflatingTimeouts() {
        val denied = localNetworkSnapshot(PermissionRequestOutcome.Denied)
        assertEquals(PermissionStatus.Denied(shouldShowRationale = true), denied.status)
        assertEquals(PermissionAccess.None, denied.details.access)
        assertEquals(PermissionRequestability.SettingsOnly, denied.details.requestability)
        assertEquals(PermissionRequestOutcome.Denied, denied.details.lastRequest)
    }

    @Test fun networkFrameworkEventsDetectPolicyDeniedWithoutFalseReadyGrants() {
        // Ready alone must NEVER resolve as Granted (Apple TN3179).
        assertNull(evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Ready))
        assertNull(evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Cancelled))

        // Discovering our own probe service resolves Granted.
        assertEquals(
            PermissionRequestOutcome.Granted,
            evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.ServiceDiscovered),
        )

        // DNS kDNSServiceErr_PolicyDenied (-65570) resolves immediately to Denied.
        assertEquals(
            PermissionRequestOutcome.Denied,
            evaluateLocalNetworkProbeEvent(
                LocalNetworkProbeEvent.Waiting(LocalNetworkErrorDomain.Dns, DNS_SERVICE_ERR_POLICY_DENIED),
            ),
        )
        assertEquals(
            PermissionRequestOutcome.Denied,
            evaluateLocalNetworkProbeEvent(
                LocalNetworkProbeEvent.Failed(LocalNetworkErrorDomain.Dns, DNS_SERVICE_ERR_POLICY_DENIED),
            ),
        )

        // Non-policy waiting states stay pending rather than fabricating denial.
        assertNull(evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Waiting(LocalNetworkErrorDomain.Posix, 50)))
        assertNull(evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Waiting(LocalNetworkErrorDomain.Dns, -65537)))
        assertNull(evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Waiting(null, null)))

        // Non-policy failures map to Failed (not Denied).
        assertEquals(
            PermissionRequestOutcome.Failed,
            evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Failed(LocalNetworkErrorDomain.Posix, 50)),
        )
        assertEquals(
            PermissionRequestOutcome.Failed,
            evaluateLocalNetworkProbeEvent(LocalNetworkProbeEvent.Failed(LocalNetworkErrorDomain.Dns, -65537)),
        )
    }
}
