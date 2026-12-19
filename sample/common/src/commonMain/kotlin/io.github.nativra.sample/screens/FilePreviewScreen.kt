@file:OptIn(io.github.nativra.core.ExperimentalNativraApi::class)

package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nativra.io.KmpFile
import io.github.nativra.io.getName
import io.github.nativra.picker.rememberFilePickerLauncher
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.share.PreviewResult
import io.github.nativra.share.rememberFilePreviewLauncher

@Composable
internal fun FilePreviewScreen(navigateBack: () -> Unit) {
    var pickedFile by remember { mutableStateOf<KmpFile?>(null) }
    var selectionStatus by remember { mutableStateOf("No file selected") }
    val picker = rememberFilePickerLauncher(
        onError = { error ->
            pickedFile = null
            selectionStatus = "File selection error: ${error.message}"
        },
        onResult = { files ->
            val file = files.firstOrNull()
            pickedFile = file
            selectionStatus = if (file == null) {
                "File selection cancelled"
            } else {
                "Selected: ${file.getName() ?: "File"}"
            }
        },
    )

    SampleScreenScaffold(title = "Native File Preview", navigateBack = navigateBack) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilePreviewDemo(pickedFile, selectionStatus, picker::launch)
        }
    }
}

@Composable
internal fun FilePreviewDemo(file: KmpFile?, selectionStatus: String, onPickFile: () -> Unit) {
    var previewing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PreviewResult?>(null) }
    val launcher = rememberFilePreviewLauncher {
        result = it
        previewing = false
    }
    val capabilities = launcher.capabilities

    Text(
        "Preview available: ${capabilities.isAvailable}\n" +
            "Observes dismissal: ${capabilities.observesDismissal}\n" +
            "Requires user gesture: ${capabilities.requiresUserGesture}",
        modifier = Modifier.testTag("file-preview.capabilities"),
    )
    OutlinedButton(onClick = onPickFile, enabled = !previewing) { Text("Pick a file") }
    Text(selectionStatus)
    Button(
        onClick = {
            file?.let {
                result = null
                previewing = true
                // Launch from the button click so browsers can open a preview tab.
                launcher.launch(it)
            }
        },
        enabled = file != null && !previewing,
        modifier = Modifier.testTag("file-preview.launch"),
    ) { Text("Preview file") }
    if (capabilities.observesDismissal && previewing) {
        OutlinedButton(onClick = launcher::cancel) { Text("Cancel preview") }
    }
    val resultLabel = when (val current = result) {
        PreviewResult.Opened -> "Opened"
        PreviewResult.Dismissed -> "Dismissed"
        PreviewResult.Cancelled -> "Cancelled"
        is PreviewResult.Unsupported -> "Unsupported — ${current.reason}"
        is PreviewResult.Error -> "Error — ${current.message}"
        null -> if (previewing) "Waiting for preview" else "No result yet"
    }
    Text("Preview result: $resultLabel", modifier = Modifier.testTag("file-preview.result"))
}
