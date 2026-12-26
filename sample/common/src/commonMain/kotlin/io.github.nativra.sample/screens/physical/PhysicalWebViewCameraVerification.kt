@file:OptIn(io.github.nativra.core.ExperimentalNativraApi::class)

package io.github.nativra.sample.screens.physical

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.core.LocalPlatformContext as LocalFileContext
import io.github.nativra.io.releaseTemporaryCopy
import io.github.nativra.picker.rememberFileSaverLauncher
import io.github.nativra.ui.web.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal val webCameraScenarios = listOf(
    VerificationScenario("fileRear", "HTML File-Input Camera Capture — rear", "Use the in-page rear file-input. Capture a photo, accept it, then repeat and cancel.", "Native camera presents and dismisses safely; accepted capture yields image MIME type/byte count. Cancel returns to the live WebView without a crash. No photo data is exported."),
    VerificationScenario("fileFront", "HTML File-Input Camera Capture — front", "Use the front file-input (capture=user). Record actual camera selection; OS camera UI may override the hint.", "Capture or cancel survives native presentation/dismissal. Record actual front-camera behavior separately from the HTML capture hint."),
    VerificationScenario("videoRear", "getUserMedia Video Capture — rear", "Load your trusted HTTPS page, install the diagnostic panel if needed, then tap its getUserMedia rear button. Allow app and site camera permission.", "Live rear video and video-playing JS event, or an explicit error. Built-in HTML/insecure-origin results do not satisfy this scenario."),
    VerificationScenario("videoFront", "getUserMedia Video Capture — front", "On the same trusted HTTPS page tap getUserMedia front, then Stop video. Test allowsInlineMediaPlayback both on and off (toggle remounts).", "Live front video; stream tracks stop on Stop/dismissal. Record inline/fullscreen differences and any native presentation errors."),
    VerificationScenario("dismiss", "WebView Dismissal / Lifecycle Survival", "Start video/capture first, then run this scenario to remove WebView. Use Remount and repeat. Background/foreground during each flow.", "No crash, retained harness log and an incremented disposal/remount counter. Camera privacy indicator clears after disposal; no stale callback is attributed to a new owner."),
    VerificationScenario("safari", "Same-device Safari Comparison", "Open the identical hosted diagnostic HTML URL in Safari on this device. Compare both inputs, both video cameras, allow/deny, cancellation, inline/fullscreen and background/foreground.", "Record Safari/iOS version, URL/origin, outcomes and differences in notes. Safari behavior is a comparison, not WKWebView verification."),
)

@Composable
fun PhysicalWebViewCameraVerification(navigateBack: () -> Unit) {
    val session = rememberVerificationSession(168, "WebView Camera Capture", webCameraScenarios)
    var status by remember { mutableStateOf("Built-in diagnostic HTML; no HTTPS getUserMedia evidence yet") }
    PhysicalDeviceHarness(session,
        "Use real iOS hardware. Both HTML file-input capture and getUserMedia video must be exercised; they are separate WebKit paths. " +
            "The built-in page is ready for file-input/feature inspection, but a made-up base URL does NOT establish HTTPS. " +
            "Save the diagnostic HTML below and serve it on an HTTPS origin you control with a device-trusted certificate, no authentication secrets in the URL, and camera allowed by Permissions-Policy. " +
            "Enter that URL, load it, then use the in-page buttons (real user gestures). Alternatively load a trusted page you control and install the diagnostic panel. " +
            "Keep WebKit's default camera permission prompt; no global auto-grant is enabled. Camera usage description is bundled. " +
            "Deny/allow at both app and site prompts, record JS errors, and repeat in Safari on the same device. Desktop/browser previews are not iOS evidence.",
        status, navigateBack,
    ) { WebCameraControls(session) { status = it } }
}

@Composable
private fun WebCameraControls(session: VerificationSession, setStatus: (String) -> Unit) {
    var url by remember { mutableStateOf("https://nativra.github.io/Nativra/camera.html") }
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    var inline by remember { mutableStateOf(true) }
    var mounted by remember { mutableStateOf(true) }
    var owner by remember { mutableStateOf(1) }
    var creations by remember { mutableStateOf(0) }
    var disposals by remember { mutableStateOf(0) }
    var evaluate by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val fileContext = LocalFileContext.current
    val saver = rememberFileSaverLauncher(
        onError = { session.event("html-save-error", it.message ?: "Save failed") },
        onResult = { file -> file?.releaseTemporaryCopy(fileContext); session.event("html-save", "Save callback; verify destination and host file over HTTPS") },
    )
    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Trusted HTTPS URL you control") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    Button(enabled = isTrustedHttpsUrl(url), onClick = {
        loadedUrl = url.trim(); owner++; mounted = true
        session.event("navigation", "Trusted HTTPS page selected: ${url.trim()}")
    }) { Text("Load trusted HTTPS page") }
    OutlinedButton(onClick = { loadedUrl = null; owner++; mounted = true; session.event("navigation", "Built-in HTML (not a secure HTTPS origin)") }) { Text("Load built-in diagnostic HTML") }
    OutlinedButton(onClick = { saver.launch(cameraDiagnosticHtml.encodeToByteArray(), "nativra-camera-diagnostics", "html") }) { Text("Save diagnostic HTML to host / compare in Safari") }
    Row {
        Switch(checked = inline, onCheckedChange = {
            inline = it; owner++
            session.event("settings", "allowsInlineMediaPlayback=$inline; remounting with NEW state (creation-only setting)")
        })
        Text("allowsInlineMediaPlayback", Modifier.padding(12.dp))
    }
    Text("WebView creations=$creations; disposals=$disposals. Harness remains alive; verify camera privacy indicator after dismissal.")
    OutlinedButton(onClick = {
        if (mounted) { mounted = false }
        else { owner++; mounted = true }
    }) { Text(if (mounted) "Dismiss WebView" else "Remount WebView") }
    if (mounted) key(owner) {
        val currentOwner = owner
        CameraWebViewOwner(
            session, loadedUrl, inline, currentOwner,
            onCreated = { creations++ },
            onDisposed = { disposals++ },
            onEvaluator = { fn ->
                if (fn != null) {
                    evaluate = fn
                } else if (currentOwner == owner) {
                    evaluate = null
                }
            },
            setStatus = setStatus,
        )
    } else {
        Text("WebView dismissed. Remount to continue; diagnostic history is retained.")
    }
    OutlinedButton(enabled = mounted && loadedUrl != null && evaluate != null, onClick = { evaluate?.invoke(cameraDiagnosticScript) }) { Text("Install diagnostic panel on trusted page") }
    OutlinedButton(enabled = mounted && evaluate != null, onClick = { evaluate?.invoke("JSON.stringify(window.__nckCamera ? window.__nckCamera.snapshot() : {error:'No diagnostic panel installed'})") }) { Text("Read JS status / errors now") }
    ScenarioCards(session, enabled = mounted, canRun = { id ->
        id !in listOf("videoRear", "videoFront") || (mounted && loadedUrl != null)
    }) { id ->
        when (id) {
            "dismiss" -> { mounted = false; session.event("dismiss", "WebView removal requested; verify native camera teardown") }
            "videoRear", "videoFront" -> session.event("instructions", if (loadedUrl == null) "HTTPS REQUIRED. Load a trusted HTTPS page before recording this scenario." else "Tap the matching in-page getUserMedia button; observe JS readout and native prompt.")
            else -> session.event("instructions", "Follow the scenario checklist and in-page controls; no automatic pass is recorded.")
        }
    }
}

@Composable
private fun CameraWebViewOwner(
    session: VerificationSession,
    url: String?, inline: Boolean, owner: Int,
    onCreated: () -> Unit, onDisposed: () -> Unit,
    onEvaluator: (((String) -> Unit)?) -> Unit,
    setStatus: (String) -> Unit,
) {
    val state = if (url == null) rememberWebViewStateWithHTMLData(cameraDiagnosticHtml) else rememberWebViewState(url)
    val navigator = rememberWebViewNavigator()
    val generation = session.generation
    val alive = remember { mutableStateOf(true) }
    var lastReadout by remember { mutableStateOf<String?>(null) }
    remember(state) {
        state.settings.javaScriptEnabled = true
        state.settings.iosSettings.allowsInlineMediaPlayback = inline
        true
    }
    fun evaluate(script: String) {
        state.evaluateJavascript(script) { result ->
            if (alive.value && generation == session.generation) {
                val value = result ?: "No JS result (page not ready, unsupported bridge or evaluation failed)"
                if (lastReadout != value) {
                    lastReadout = value
                    val readable = summarizeCameraJsReadout(value)
                    session.event("javascript", "owner=$owner $value")
                    setStatus(readable)
                }
            }
        }
    }
    DisposableEffect(state) {
        onEvaluator(::evaluate)
        onDispose { alive.value = false; onEvaluator(null) }
    }
    LaunchedEffect(state) {
        while (isActive) {
            delay(1000)
            evaluate("JSON.stringify(window.__nckCamera ? window.__nckCamera.snapshot() : {error:'No diagnostic panel installed',secureContext:window.isSecureContext})")
        }
    }
    LaunchedEffect(state.errorsForCurrentRequest) {
        state.errorsForCurrentRequest.forEach { session.event("webview-error", "code=${it.code} ${it.description}") }
    }
    WebView(
        state, modifier = Modifier.fillMaxWidth().height(420.dp), navigator = navigator,
        onCreated = {
            onCreated(); session.event("webview", "Created owner=$owner inline=$inline")
        },
        onDispose = { onDisposed(); if (generation == session.generation) session.event("webview", "Disposed owner=$owner") },
    )
    OutlinedButton(onClick = { navigator.reload(); session.event("navigation", "Reload owner=$owner") }) { Text("Reload diagnostic page") }
    Text("JS status/error callback: ${lastReadout?.let(::summarizeCameraJsReadout) ?: "Waiting for document / JS callback"}", style = MaterialTheme.typography.bodySmall)
}

internal fun summarizeCameraJsReadout(raw: String): String {
    val unescaped = unwrapEvaluatedJsonString(raw)
    if (!unescaped.startsWith("{")) return unescaped.take(300)
    val error = Regex(""""error"\s*:\s*"([^"]*)"""").find(unescaped)?.groupValues?.get(1)
    val secure = Regex(""""secureContext"\s*:\s*(true|false)""").find(unescaped)?.groupValues?.get(1)?.toBooleanStrictOrNull()
    val media = Regex(""""getUserMediaAvailable"\s*:\s*(true|false)""").find(unescaped)?.groupValues?.get(1)?.toBooleanStrictOrNull()
    val sequence = Regex(""""sequence"\s*:\s*(\d+)""").find(unescaped)?.groupValues?.get(1)?.toIntOrNull()
    val lastKind = Regex(""""kind"\s*:\s*"([^"]*)"""").findAll(unescaped).lastOrNull()?.groupValues?.get(1)
    val parts = buildList {
        if (!error.isNullOrBlank()) add("Diagnostic panel: $error")
        if (secure != null) add("Secure context: ${if (secure) "Yes" else "No"}")
        if (media != null) add("getUserMedia: ${if (media) "Available" else "Unavailable"}")
        if (sequence != null) {
            val suffix = if (!lastKind.isNullOrBlank()) " ($lastKind)" else ""
            add("$sequence ${if (sequence == 1) "event" else "events"}$suffix")
        }
    }
    return if (parts.isNotEmpty()) parts.joinToString(" · ") else unescaped.take(300)
}

private fun unwrapEvaluatedJsonString(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
        val inner = trimmed.substring(1, trimmed.length - 1)
        val out = StringBuilder(inner.length)
        var i = 0
        while (i < inner.length) {
            val ch = inner[i]
            if (ch == '\\' && i + 1 < inner.length) {
                when (val next = inner[i + 1]) {
                    '"' -> out.append('"')
                    '\\' -> out.append('\\')
                    '/' -> out.append('/')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    else -> {
                        out.append('\\')
                        out.append(next)
                    }
                }
                i += 2
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString().trim()
    }
    return trimmed
}
