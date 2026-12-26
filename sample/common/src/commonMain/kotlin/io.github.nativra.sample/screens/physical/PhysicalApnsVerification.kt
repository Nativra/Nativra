@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.sample.screens.physical

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.nativra.permissions.*
import io.github.nativra.sample.currentPlatform

/** Native app-delegate callbacks and runtime registerForRemoteNotifications call counter. */
internal object ApnsDiagnostics {
    var configuredVariant by mutableStateOf("No native iOS app delegate configuration received")
        private set
    var registrationCallCount by mutableStateOf(0)
        private set
    var events by mutableStateOf(emptyList<DiagnosticEvent>())
        private set
    private var sequence = 0
    fun configure(variant: String) { configuredVariant = sanitizeDiagnostic(variant) }
    fun recordRegistrationAttempt(count: Int, wasMainThread: Boolean, timestamp: String) {
        registrationCallCount = count
        receive(timestamp, "apns-register-call", "callCount=$count wasMainThread=$wasMainThread")
    }
    fun receive(timestamp: String, kind: String, message: String) {
        events = (events + DiagnosticEvent(++sequence, timestamp, kind, sanitizeDiagnostic(message))).takeLast(100)
    }
}

internal val apnsScenarios = listOf(
    VerificationScenario("fresh", "Fresh Remote Request", "Install the selected signed build with a fresh notification decision. Request RemoteNotification and allow consent. Observe both permission and app-delegate callbacks.", "Entitled: authorized permission and an APNs success callback (network permitting). Unentitled control: authorization may still be granted, but registration must fail with a sanitized entitlement error. No raw device token is exposed."),
    VerificationScenario("local", "Local Notification → Remote Upgrade: local step", "First request Notification only. Wait for authorization before running the remote-upgrade step below.", "Local authorization must not invoke registerForRemoteNotifications. Zero APNs registration calls at the symbolic breakpoint."),
    VerificationScenario("upgrade", "Local Notification → Remote Upgrade: remote step", "After local authorization is granted, request RemoteNotification.", "An APNs registration attempt occurs despite already-authorized local notifications; no redundant consent prompt. Outcome depends on the selected signing variant."),
    VerificationScenario("rerequest", "Already-Authorized Remote Re-request", "After granting notifications and completing the first remote request, explicitly request RemoteNotification again.", "Registration is attempted again on the main thread. Success/failure callback is independent of the permission result; no new authorization prompt."),
    VerificationScenario("passive", "Passive Status Check", "Before any requests, inspect local and remote status. Count registerForRemoteNotifications calls using the Xcode symbolic breakpoint described above.", "Exactly ZERO APNs registration calls from passive observation. Callback absence alone cannot prove zero calls."),
    VerificationScenario("denied", "Denied State Check", "Deny notification access in Settings, return, then explicitly request RemoteNotification.", "Denied/SettingsOnly status. No APNs registration attempt; permission denial and registration failure remain distinct."),
    VerificationScenario("settings", "Open App Settings", "Change notification authorization and foreground the app.", "Passive status refresh does not attempt APNs registration."),
)

@Composable
fun PhysicalApnsVerification(navigateBack: () -> Unit) {
    val session = rememberVerificationSession(112, "APNs & Remote Notifications", apnsScenarios)
    var status by remember { mutableStateOf("Waiting for permission owner; no request made") }
    PhysicalDeviceHarness(session,
        "iOS physical-device test. In sample/ios use the documented Entitled build (development APNs provisioning) and Unentitled control build. " +
            "Select the matching case below; this selector records the test case and NEVER changes signing. " +
            "Fresh consent may require reinstall/reset notification settings. Network APNs delivery can be delayed; do not infer success from permission granted. " +
            "In Xcode add symbolic breakpoint -[UIApplication registerForRemoteNotifications], log the call/thread and continue; reset its hit count before each case. " +
            "Record the count in notes: the app-delegate callback log cannot measure attempted calls or prove their absence. " +
            "Use both variants; export each report before switching. No remote payload or raw device token is logged or exported.",
        status, navigateBack,
    ) {
        ApnsScenarioControls(session) { status = it }
    }
}

@Composable
private fun ApnsScenarioControls(session: VerificationSession, setStatus: (String) -> Unit) {
    var mounted by remember { mutableStateOf(true) }
    var ownerNumber by remember { mutableStateOf(1) }
    var states by remember { mutableStateOf<List<PermissionState>>(emptyList()) }
    var lastEvent by remember { mutableStateOf(ApnsDiagnostics.events.lastOrNull()?.sequence ?: 0) }
    var callbackCount by remember { mutableStateOf(0) }
    val nativeEvents = ApnsDiagnostics.events
    LaunchedEffect(nativeEvents) {
        nativeEvents.filter { it.sequence > lastEvent }.forEach { e ->
            session.event(e.kind, "Native timestamp=${e.timestamp} ${e.message}")
            lastEvent = e.sequence
            if (e.kind == "apns-registered" || e.kind == "apns-failed") {
                callbackCount++
            }
        }
    }
    LaunchedEffect(Unit) {
        session.event(
            "build",
            "Configured: ${ApnsDiagnostics.configuredVariant}; registerForRemoteNotificationsCount=${ApnsDiagnostics.registrationCallCount}",
        )
    }
    Text("Configured native build: ${ApnsDiagnostics.configuredVariant}")
    Text("Selected case: ${session.variant}. Export before changing; changing case clears scenario results.")
    listOf("Entitled Build", "Unentitled Control Build").forEach { variant ->
        FilterChip(selected = session.variant == variant, onClick = { session.selectVariant(variant) }, label = { Text(variant) })
    }
    if (!currentPlatform.isIOS) Text("APNs is iOS-only. Other platforms can inspect the template but cannot run these scenarios.")
    if (mounted) key(ownerNumber) {
        BindPermissionOwner(session, listOf(Permission.RemoteNotification, Permission.Notification), ownerNumber, { states = it })
    }
    val summary = formatPhysicalPermissionSummary(states, mounted)
    val rawSummary = if (!mounted) {
        "Owner disposed — no permission state mounted"
    } else {
        states.joinToString("\n") { "${it.permission.name}: ${it.status}; ${it.details}" }
    }
    LaunchedEffect(summary) { setStatus(summary.ifBlank { "Owner initializing" }) }
    Text("Native registerForRemoteNotifications calls: ${ApnsDiagnostics.registrationCallCount}; callbacks since entering this case: $callbackCount")
    OutlinedButton(onClick = {
        if (mounted) {
            mounted = false
            states = emptyList()
            session.event("owner", "Manually disposed; registerForRemoteNotificationsCount=${ApnsDiagnostics.registrationCallCount}")
        } else {
            ownerNumber++
            mounted = true
            session.event("owner", "Manually remounted owner $ownerNumber; registerForRemoteNotificationsCount=${ApnsDiagnostics.registrationCallCount}")
        }
    }) { Text(if (mounted) "Dispose owner now" else "Remount owner") }
    ScenarioCards(session, enabled = currentPlatform.isIOS && mounted && states.size == 2 && session.variant != "Not applicable") { id ->
        when (id) {
            "passive" -> session.event("passive-status", "$rawSummary; NO request issued. registerForRemoteNotificationsCount=${ApnsDiagnostics.registrationCallCount}")
            "settings" -> states[0].openAppSettings()
            else -> {
                val index = if (id == "local") 1 else 0
                session.event("request", "${states[index].permission.name}.launchPermissionRequest(); selected case=${session.variant}")
                states[index].launchPermissionRequest()
            }
        }
    }
}
