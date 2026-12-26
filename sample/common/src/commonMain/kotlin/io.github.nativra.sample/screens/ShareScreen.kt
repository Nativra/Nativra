// Modified for nativra migration (2026-10-24): sample identity only.
package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.core.ExperimentalNativraApi
import io.github.nativra.io.KmpFile
import io.github.nativra.io.getName
import io.github.nativra.picker.FilePickerFileType
import io.github.nativra.picker.FilePickerSelectionMode
import io.github.nativra.picker.rememberFilePickerLauncher
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.share.ShareContent
import io.github.nativra.share.ShareResult
import io.github.nativra.share.rememberShareLauncher
import io.github.nativra.ui.button.AdaptiveButton

@OptIn(ExperimentalNativraApi::class)
@Composable
fun ShareScreen(
    navigateBack: () -> Unit,
) {
    var pickedFile by remember { mutableStateOf<KmpFile?>(null) }
    var pickedFiles by remember { mutableStateOf<List<KmpFile>>(emptyList()) }
    var text by remember { mutableStateOf("Hello from Nativra!") }
    var url by remember { mutableStateOf("https://github.com/Nativra/Nativra") }
    var lastResult by remember { mutableStateOf<ShareResult?>(null) }

    val shareLauncher = rememberShareLauncher { result ->
        lastResult = result
    }

    val filePickerLauncher = rememberFilePickerLauncher(
        type = FilePickerFileType.All,
        selectionMode = FilePickerSelectionMode.Single,
        onResult = { files ->
            pickedFile = files.firstOrNull()
        },
    )

    val multipleFilePickerLauncher = rememberFilePickerLauncher(
        type = FilePickerFileType.All,
        selectionMode = FilePickerSelectionMode.Multiple(3),
        onResult = { files ->
            pickedFiles = files
        },
    )

    SampleScreenScaffold(
        title = "Content Sharing",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "Share text, URLs, and files using the platform's native share sheet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Share File
            Text(
                text = "Share File",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { filePickerLauncher.launch() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(pickedFile?.let { "Picked: ${it.getName()}" } ?: "Pick a file")
            }
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    pickedFile?.let { file ->
                        shareLauncher.launch(
                            ShareContent.File(
                                file = file,
                                mimeType = "*/*",
                            )
                        )
                    }
                },
                enabled = pickedFile != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share File")
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { multipleFilePickerLauncher.launch() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (pickedFiles.isEmpty()) "Pick up to 3 files"
                    else "Picked ${pickedFiles.size} files",
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    if (pickedFiles.isNotEmpty()) {
                        shareLauncher.launch(
                            ShareContent.Files(
                                files = pickedFiles,
                                mimeType = "*/*",
                            )
                        )
                    }
                },
                enabled = pickedFiles.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share Multiple Files")
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Share Text
            Text(
                text = "Plain Text",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Text to share") },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    lastResult = null
                    shareLauncher.launch(ShareContent.Text(text = text))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share Text")
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Share URL
            Text(
                text = "Share URL",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("URL to share") },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveButton(
                onClick = {
                    shareLauncher.launch(ShareContent.Url(url = url))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Share URL")
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Result
            lastResult?.let { result ->
                Text(
                    text = "Last result: ${
                        when (result) {
                            ShareResult.Success -> "Success"
                            ShareResult.Dismissed -> "Dismissed"
                            ShareResult.Unavailable -> "Unavailable"
                        }
                    }",
                    style = MaterialTheme.typography.bodyMedium,
                    color = when (result) {
                        ShareResult.Success -> MaterialTheme.colorScheme.primary
                        ShareResult.Dismissed -> MaterialTheme.colorScheme.onSurfaceVariant
                        ShareResult.Unavailable -> MaterialTheme.colorScheme.error
                    },
                )
            }
        }
    }
}
