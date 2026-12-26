@file:OptIn(io.github.nativra.permissions.ExperimentalPermissionsApi::class)

package io.github.nativra.sample.screens.physical

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.nativra.permissions.*
import io.github.nativra.sample.screens.formatPermissionLabel
import io.github.nativra.sample.screens.formatPermissionStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

internal val wifiScenarios = listOf(
    VerificationScenario("passive", "Passive Status Check", "Start the external packet capture before opening this screen. Read status without requesting permission.", "ZERO _lnp._tcp Bonjour advertisements caused by passive reads. Cached status may be unknown/denied; passive reads must not prompt."),
    VerificationScenario("request", "Explicit Wi-Fi Permission Request", "Use a fresh privacy decision on a real iPhone/iPad. Tap Run, then allow or deny Local Network.", "Only this explicit request starts the local-network probe; result follows consent. Advertisement stops when the request completes."),
    VerificationScenario("overlap", "Alias Overlap Test — simultaneous", "Requests WifiAccessState, WifiNearbyDevices and WifiChangeState in the same UI turn. Keep the prompt open and watch the capture.", "All production aliases share the iOS local-network decision. No duplicate outstanding probe or orphan advertisement; each owner receives its result."),
    VerificationScenario("sequential", "Alias Overlap Test — sequential", "Requests the next production alias only after the previous alias callback. Reset privacy if a fresh prompt is needed.", "Consistent statuses and bounded probe lifetime across all three aliases, including already-decided requests."),
    VerificationScenario("delayed", "Delayed >3s Consent Observation", "Starts a request and a six-second observation timer. Wait more than three seconds before answering the OS prompt.", "No premature timeout/false denial at three seconds. Result follows the eventual user choice; timer expiry is observation only."),
    VerificationScenario("dispose", "Disposal / Remount Owner Test", "Starts a request, removes its composable owner after one second, then remounts after a further second. Delay consent; inspect the packet capture.", "Old owner/probe is cleaned up with no callback delivery to the disposed owner. Remount is passive and must not start another advertisement."),
    VerificationScenario("settings", "Open App Settings", "Change Local Network access in Settings, then return and observe status (do not request).", "Foreground refresh invalidates stale cached status back to Unknown/Denied without starting any new Bonjour publication; an explicit request is required to re-probe."),
)

internal val bluetoothScenarios = listOf(
    VerificationScenario("passive", "Passive Status Check", "Open this screen before requesting BLE. Observe BluetoothLe, BluetoothConnect and BluetoothScan.", "No unsolicited permission prompt or scan. Status is permission authorization, not proof that Bluetooth power is on."),
    VerificationScenario("request", "Explicit BLE Request", "Keep a real BLE peripheral nearby. Request BluetoothLe and answer the system prompt.", "Authorization callback reflects the choice, without requiring a fixed two-second response window."),
    VerificationScenario("delayed", ">2s Delayed Consent Timer", "Starts a BLE request and a five-second observation timer. Leave the prompt unanswered for more than two seconds.", "No false timeout/denial at two seconds. A later user response completes the request normally."),
    VerificationScenario("reentrant", "Reentrant / Repeated Request Guard", "Calls launchPermissionRequest three times on the same BluetoothLe owner in one turn. Then retry after completion.", "One in-flight operation; no overlapping prompts or duplicate completion for a coalesced request. A later deliberate retry still completes."),
    VerificationScenario("aliases", "BluetoothConnect / BluetoothScan", "Requests both production aliases. Android 12+ has distinct runtime permissions; iOS aliases share Bluetooth authorization.", "Each alias reports the platform-appropriate outcome. A granted permission is not evidence of a successful BLE connection/scan."),
    VerificationScenario("dispose", "Disposal & Remount Lifecycle Test", "Starts BLE request; automatically disposes the owner after one second and remounts one second later. Delay consent.", "Manager/delegate callbacks do not reach the disposed owner. Replacement remains passive until requested."),
    VerificationScenario("foreground", "Foreground/Background Refresh Check", "Start observation, background the app, toggle Bluetooth power in Settings/Control Center and return. Also change app Bluetooth permission in Settings.", "Lifecycle and refreshed status appear in the log; authorization stays distinct from radio power. No new permission prompt from refresh."),
    VerificationScenario("settings", "Open App Settings", "Change app Bluetooth authorization, then return to the Showcase.", "Status refresh reflects the new OS choice without requesting again."),
)

@Composable
fun PhysicalWifiVerification(navigateBack: () -> Unit) {
    val session = rememberVerificationSession(23, "Wi-Fi & Local Network", wifiScenarios)
    PermissionVerificationScreen(session, false, navigateBack,
        "Real iOS hardware on an isolated LAN, with Local Network usage text and _lnp._tcp in NSBonjourServices (bundled). " +
            "On a SECOND machine on that LAN run dns-sd -B _lnp._tcp and tshark -f 'udp port 5353' (or tcpdump -i en0 udp port 5353). " +
            "Capture a baseline before opening this screen, identify this device's traffic and record packet timestamps/counts in scenario notes. " +
            "A browser query itself emits multicast traffic: distinguish queries from this app's service advertisements. " +
            "On iOS these APIs test local-network access, NOT SSID access or Wi-Fi configuration. " +
            "The production names at this revision are WifiAccessState, WifiNearbyDevices and WifiChangeState; all three are exercised directly. " +
            "For fresh consent use a fresh install/reset privacy decision. Android uses its own Wi-Fi permission behavior; Bonjour expectations are iOS-only.")
}

@Composable
fun PhysicalBluetoothVerification(navigateBack: () -> Unit) {
    val session = rememberVerificationSession(111, "Bluetooth Permissions & Lifecycle", bluetoothScenarios)
    PermissionVerificationScreen(session, true, navigateBack,
        "Use a physical iPhone/iPad or Android device and a powered, known BLE peripheral. Start with an undecided app Bluetooth permission for delayed-consent scenarios. " +
            "Compare Bluetooth power off/on in Control Center and Settings: Control Center disconnection is not always a full radio power-off. " +
            "These permission APIs do not scan/connect to the peripheral; validate radio behavior with your owned peripheral tool. " +
            "Record device OS, permission choice, radio power and foreground/background observations separately. Export before navigating away.")
}

@Composable
private fun PermissionVerificationScreen(session: VerificationSession, bluetooth: Boolean, navigateBack: () -> Unit, setup: String) {
    var status by remember { mutableStateOf("Permission owner initializing (no request)") }
    PhysicalDeviceHarness(session, setup, status, navigateBack) {
        PermissionScenarioControls(session, bluetooth) { status = it }
    }
}

@Composable
private fun PermissionScenarioControls(session: VerificationSession, bluetooth: Boolean, setStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var mounted by remember { mutableStateOf(true) }
    var ownerNumber by remember { mutableStateOf(1) }
    var states by remember { mutableStateOf<List<PermissionState>>(emptyList()) }
    var sequentialIndex by remember { mutableStateOf<Int?>(null) }
    var timer by remember { mutableStateOf("No observation timer running") }
    var timerRunning by remember { mutableStateOf(false) }
    var disposalRunning by remember { mutableStateOf(false) }
    val permissions = remember(bluetooth) {
        if (bluetooth) listOf(Permission.BluetoothLe, Permission.BluetoothConnect, Permission.BluetoothScan)
        else listOf(Permission.WifiAccessState, Permission.WifiNearbyDevices, Permission.WifiChangeState)
    }
    if (mounted) key(ownerNumber) {
        BindPermissionOwner(session, permissions, ownerNumber, onStates = { states = it }) { index ->
            if (sequentialIndex == index) {
                val next = index + 1
                sequentialIndex = if (next < states.size) next else null
                if (next < states.size) scope.launch {
                    session.event("request", "Sequential alias: ${states[next].permission.name}")
                    states[next].launchPermissionRequest()
                }
            }
        }
    }
    val summary = formatPhysicalPermissionSummary(states, mounted)
    val rawSummary = if (!mounted) {
        "Owner disposed — no permission state mounted"
    } else {
        states.joinToString("\n") { "${it.permission.name}: ${it.status}; ${it.details}" }
    }
    LaunchedEffect(summary) { setStatus(summary.ifBlank { "Owner initializing" }) }
    Text(timer)
    OutlinedButton(onClick = {
        sequentialIndex = null
        if (mounted) { mounted = false; states = emptyList(); session.event("owner", "Manually disposed") }
        else { ownerNumber++; mounted = true; session.event("owner", "Manually remounted owner $ownerNumber") }
    }, enabled = !disposalRunning) { Text(if (mounted) "Dispose owner now" else "Remount owner") }
    ScenarioCards(session, enabled = mounted && states.size == permissions.size && !disposalRunning) { id ->
        fun request(index: Int = 0) {
            session.event("request", "${states[index].permission.name}.launchPermissionRequest() owner=$ownerNumber")
            states[index].launchPermissionRequest()
        }
        when (id) {
            "passive", "foreground" -> session.event("passive-status", rawSummary + " (no launchPermissionRequest called)")
            "request" -> request()
            "overlap" -> states.indices.forEach { request(it) }
            "aliases" -> { request(1); request(2) }
            "sequential" -> { sequentialIndex = 0; request() }
            "reentrant" -> repeat(3) { request() }
            "delayed" -> {
                if (timerRunning) session.event("timer", "Observation already running; not starting another request")
                else {
                    timerRunning = true
                    val started = TimeSource.Monotonic.markNow()
                    scope.launch {
                        val seconds = if (bluetooth) 5 else 6
                        for (elapsed in 1..seconds) {
                            delay(1000)
                            timer = "${started.elapsedNow().inWholeMilliseconds}ms elapsed; sample $elapsed/$seconds — observation only, not a permission timeout"
                            session.event("timer", "$timer; ${states.joinToString { "${it.permission.name}=${it.status}" }}")
                        }
                        timerRunning = false
                    }
                    request()
                }
            }
            "dispose" -> {
                disposalRunning = true
                request()
                scope.launch {
                    delay(1000)
                    sequentialIndex = null
                    mounted = false
                    states = emptyList()
                    session.event("owner", "Disposal requested during pending consent")
                    delay(1000)
                    ownerNumber++
                    mounted = true
                    disposalRunning = false
                    session.event("owner", "Replacement owner $ownerNumber mounted passively")
                }
            }
            "settings" -> { session.event("settings", "Opening app settings"); states.first().openAppSettings() }
        }
    }
}

@Composable
internal fun BindPermissionOwner(
    session: VerificationSession,
    permissions: List<Permission>,
    ownerNumber: Int,
    onStates: (List<PermissionState>) -> Unit,
    onResult: (Int) -> Unit = {},
) {
    val generation = session.generation
    val alive = remember { mutableStateOf(true) }
    val latestResult by rememberUpdatedState(onResult)
    val states = permissions.mapIndexed { index, permission ->
        key(permission.name) {
            rememberPermissionState(permission) { granted ->
                if (session.generation == generation) {
                    session.event(if (alive.value) "permission-callback" else "DISPOSED-OWNER-CALLBACK", "${permission.name} granted=$granted owner=$ownerNumber")
                    if (alive.value) latestResult(index)
                }
            }
        }
    }
    SideEffect { onStates(states) }
    val statuses = states.joinToString("; ") { "${it.permission.name}=${it.status} details=${it.details}" }
    LaunchedEffect(statuses) { session.event("observed-status", "owner=$ownerNumber $statuses") }
    DisposableEffect(Unit) {
        session.event("owner", "Mounted owner=$ownerNumber; status observation only")
        onDispose {
            alive.value = false
            if (session.generation == generation) session.event("owner", "Disposed owner=$ownerNumber")
        }
    }
}

internal fun formatPhysicalPermissionSummary(
    states: List<PermissionState>,
    mounted: Boolean,
): String {
    if (!mounted) return "Owner disposed — no permission state mounted"
    return states.joinToString("\n") { state ->
        val label = formatPermissionLabel(state.permission)
        val statusText = formatPermissionStatus(state.status)
        val availability = formatPascalCaseToken(state.details.availability.name)
        val requestability = formatPascalCaseToken(state.details.requestability.name)
        "$label: $statusText ($availability, $requestability)"
    }
}

private fun formatPascalCaseToken(raw: String): String {
    val spaced = raw.replace(Regex("([a-z])([A-Z])"), "$1 $2")
    return spaced.replaceFirstChar { it.uppercase() }
        .split(' ')
        .mapIndexed { index, word -> if (index == 0) word else word.lowercase() }
        .joinToString(" ")
}
