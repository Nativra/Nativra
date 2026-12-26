@file:OptIn(io.github.nativra.core.ExperimentalNativraApi::class)
@file:Suppress("DEPRECATION")

package io.github.nativra.sample.screens.physical

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.nativra.core.LocalPlatformContext as LocalFileContext
import io.github.nativra.io.releaseTemporaryCopy
import io.github.nativra.picker.rememberFileSaverLauncher
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.sample.currentPlatform
import io.github.nativra.share.ShareContent
import io.github.nativra.share.rememberShareLauncher

internal data class PhysicalEnvironment(val description: String, val hardwareEligible: Boolean)
internal expect fun physicalEnvironment(): PhysicalEnvironment
@Composable internal expect fun ObservePhysicalLifecycle(onEvent: (String) -> Unit)

@Composable
internal fun rememberVerificationSession(issue: Int, title: String, scenarios: List<VerificationScenario>): VerificationSession = remember {
    val environment = physicalEnvironment()
    VerificationSession(issue, title, scenarios, environment.description, environment.hardwareEligible && (issue !in listOf(112, 168) || currentPlatform.isIOS))
}

@Composable
internal fun PhysicalDeviceHarness(
    session: VerificationSession,
    setup: String,
    status: String,
    navigateBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val fileContext = LocalFileContext.current
    val saver = rememberFileSaverLauncher(
        onError = { session.event("export-error", it.message ?: "File saver failed") },
        onResult = { file ->
            session.event("export", if (file == null) "Save cancelled/no terminal result" else "Save callback received; verify destination (browser download is not completion)")
            file?.releaseTemporaryCopy(fileContext)
        },
    )
    val share = rememberShareLauncher { session.event("share", "$it (presentation is not delivery confirmation)") }
    var exportJson by remember { mutableStateOf(true) }
    var resetConfirmation by remember { mutableStateOf(false) }
    var showSetup by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    ObservePhysicalLifecycle { session.event("lifecycle", it) }
    LaunchedEffect(session) { session.event("environment", session.platform) }
    SampleScreenScaffold(title = session.title, navigateBack = navigateBack) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Issue #${session.issue} · Physical Device Verification", style = MaterialTheme.typography.titleMedium)
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                Text(status, Modifier.fillMaxWidth().padding(12.dp).testTag("physical.status"))
            }
            Text(session.platform, style = MaterialTheme.typography.bodySmall)
            TextButton(
                onClick = { showSetup = !showSetup },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            ) {
                Text(if (showSetup) "Hide setup instructions" else "Show setup instructions")
            }
            AnimatedVisibility(visible = showSetup) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionContainer { Text(setup, style = MaterialTheme.typography.bodySmall) }
                    Text(
                        "Results are tester observations, not automatic issue acceptance. Export before leaving this screen; session state is held in memory. Reset does not reset OS permission decisions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row {
                Checkbox(
                    checked = session.hardwareConfirmed,
                    onCheckedChange = session::confirmHardware,
                    enabled = session.hardwareEligible,
                    modifier = Modifier.testTag("physical.hardware-confirmation"),
                )
                Text("I am running on a real physical device (not a simulator/emulator).", Modifier.weight(1f))
            }
            if (!session.hardwareEligible) Text("This runtime cannot record physical-device evidence. Scenarios and exports remain available as unexecuted templates.")
            OutlinedTextField(
                value = session.deviceNotes, onValueChange = session::updateDeviceNotes,
                label = { Text("Device model / OS / tester / external evidence reference") }, modifier = Modifier.fillMaxWidth(),
            )
            Text("Evidence: ${session.evidenceLevel}; verifiedOnPhysicalDevice=${session.verifiedOnPhysicalDevice}", Modifier.testTag("physical.evidence"))
            OutlinedButton(onClick = { resetConfirmation = true }) { Text("Reset session") }
            if (resetConfirmation) {
                AlertDialog(
                    onDismissRequest = { resetConfirmation = false },
                    title = { Text("Discard this session's results?") },
                    text = { Text("Export first to preserve results. Permissions in Settings will not be reset.") },
                    confirmButton = { TextButton(onClick = { session.reset(); resetConfirmation = false }) { Text("Reset") } },
                    dismissButton = { TextButton(onClick = { resetConfirmation = false }) { Text("Keep results") } },
                )
            }
            key(session.generation) { content() }
            HorizontalDivider()
            TextButton(
                onClick = { showDiagnostics = !showDiagnostics },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                modifier = Modifier.testTag("physical.toggle-diagnostics"),
            ) {
                val count = session.events.size
                Text(if (showDiagnostics) "Hide diagnostic report & log ($count events)" else "Show diagnostic report & log ($count events)")
            }
            AnimatedVisibility(visible = showDiagnostics) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Diagnostic report", style = MaterialTheme.typography.titleMedium)
                    Row {
                        FilterChip(selected = exportJson, onClick = { exportJson = true }, label = { Text("JSON") })
                        Spacer(Modifier.width(8.dp))
                        FilterChip(selected = !exportJson, onClick = { exportJson = false }, label = { Text("Markdown") })
                    }
                    fun report() = if (exportJson) session.json() else session.markdown()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            try { saver.launch(report().encodeToByteArray(), "physical-issue-${session.issue}", if (exportJson) "json" else "md") }
                            catch (error: Exception) { session.event("export-error", error.message ?: "Save failed") }
                        }) { Text("Save") }
                        OutlinedButton(onClick = {
                            try { share.launch(ShareContent.Text(report(), "Physical issue #${session.issue}")) }
                            catch (error: Exception) { session.event("share-error", error.message ?: "Share failed") }
                        }) { Text("Share") }
                        OutlinedButton(onClick = {
                            try { clipboard.setText(AnnotatedString(report())); session.event("clipboard", "Report copied") }
                            catch (error: Exception) { session.event("clipboard-error", error.message ?: "Copy failed") }
                        }) { Text("Copy") }
                    }
                    Text("Chronological diagnostic log (${session.droppedEvents} older entries dropped)", style = MaterialTheme.typography.titleMedium)
                    SelectionContainer {
                        Text(session.events.joinToString("\n") { "${it.sequence}. ${it.timestamp} [${it.kind}] ${it.message}" }.ifEmpty { "No events yet" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("physical.log"))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScenarioCards(session: VerificationSession, enabled: Boolean = true, canRun: (String) -> Boolean = { true }, run: (String) -> Unit) {
    fun execute(id: String) {
        session.begin(id)
        try { run(id) } catch (error: Exception) { session.event("error", error.message ?: "Scenario action failed") }
    }
    session.activeScenario?.let { id ->
        OutlinedButton(onClick = { execute(id) }, enabled = enabled && canRun(id)) { Text("Retry ${session.scenarios.first { it.id == id }.title}") }
    }
    session.scenarios.forEach { scenario ->
        val record = session.records.getValue(scenario.id)
        Card(Modifier.fillMaxWidth().testTag("physical.scenario.${scenario.id}")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(scenario.title, style = MaterialTheme.typography.titleMedium)
                Text(scenario.instructions)
                Text("Expected: ${scenario.expected}")
                Button(onClick = { execute(scenario.id) }, enabled = enabled && canRun(scenario.id), modifier = Modifier.testTag("physical.run.${scenario.id}")) { Text("Run: ${scenario.title}") }
                Text("${record.verdict} · ${record.attempts} attempt(s)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Verdict.entries.forEach { verdict ->
                        FilterChip(
                            selected = record.verdict == verdict,
                            onClick = { session.record(scenario.id, verdict) },
                            enabled = verdict == Verdict.Untested || (session.hardwareConfirmed && record.attempts > 0),
                            label = { Text(verdict.name) },
                        )
                    }
                }
                OutlinedTextField(
                    value = record.notes, onValueChange = { session.note(scenario.id, it) },
                    label = { Text("Tester notes / observed result") }, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
