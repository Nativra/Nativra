// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.sample.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.nativra.io.KmpFile
import io.github.nativra.io.getName
import io.github.nativra.io.getPath
import io.github.nativra.io.source
import io.github.nativra.picker.FilePickerFileType
import io.github.nativra.picker.FilePickerSelectionMode
import io.github.nativra.picker.FilePickerSettings
import io.github.nativra.picker.ImageRepresentationMode
import io.github.nativra.picker.rememberFilePickerLauncher
import io.github.nativra.picker.rememberFilePickerSettings
import io.github.nativra.sample.Platform
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.sample.currentPlatform
import io.github.nativra.sample.utils.SAMPLE_STREAM_CHUNK_SIZE
import io.github.nativra.sample.utils.consumeByteCount
import io.github.nativra.sample.utils.rememberSampleStreamingOwner
import io.github.nativra.ui.button.AdaptiveButton
import io.github.nativra.ui.toggle.AdaptiveSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class FileTypeOption(
    val label: String,
    val type: FilePickerFileType,
)

private val fileTypeOptions = listOf(
    FileTypeOption("All", FilePickerFileType.All),
    FileTypeOption("Image", FilePickerFileType.Image),
    FileTypeOption("Video", FilePickerFileType.Video),
    FileTypeOption("Audio", FilePickerFileType.Audio),
    FileTypeOption("PDF", FilePickerFileType.Pdf),
    FileTypeOption("Document", FilePickerFileType.Document),
    FileTypeOption("Text", FilePickerFileType.Text),
    FileTypeOption("Custom text/plain", FilePickerFileType.Custom(listOf("text/plain"))),
    FileTypeOption("TXT extension", FilePickerFileType.Extension(listOf("txt"))),
)

private const val STREAMING_IN_PROGRESS = "Streaming with kotlinx-io…"
private const val DIRECTORY_NOT_STREAMED = "Directory, not streamed"

private data class PickedFileInfo(
    val file: KmpFile,
    val name: String,
    val path: String,
    val streamingSummary: String,
)

@Composable
fun FilePickerScreen(navigateBack: () -> Unit) {
    var pickedFiles by remember { mutableStateOf<List<PickedFileInfo>>(emptyList()) }
    var isMultiple by remember { mutableStateOf(false) }
    var dialogTitle by remember { mutableStateOf("Pick a file") }
    var initialDirectory by remember { mutableStateOf<String?>(null) }
    var selectedTypeIndex by remember { mutableStateOf(0) }

    val selectedFileType = fileTypeOptions[selectedTypeIndex].type

    val streaming = rememberSampleStreamingOwner()

    val onFilesPicked: (List<KmpFile>) -> Unit = { files ->
        val selection = files.map { file -> file.toPickedFileInfo(STREAMING_IN_PROGRESS) }
        pickedFiles = selection
        streaming.replace(selection,
            describe = { info -> info.copy(streamingSummary = info.file.describeStreaming()) },
            publish = { results -> pickedFiles = results })
    }

    val onDirectoryPicked: (List<KmpFile>) -> Unit = { files ->
        streaming.cancel()
        pickedFiles = files.map { file -> file.toPickedFileInfo(DIRECTORY_NOT_STREAMED) }
    }

    val settings = rememberFilePickerSettings(
        title = dialogTitle,
        initialDirectory = initialDirectory,
        imageRepresentationMode = ImageRepresentationMode.Current,
    )

    val singlePickerLauncher = rememberFilePickerLauncher(
        type = selectedFileType,
        selectionMode = FilePickerSelectionMode.Single,
        settings = settings,
        onResult = onFilesPicked,
    )

    val multiplePickerLauncher = rememberFilePickerLauncher(
        type = selectedFileType,
        selectionMode = FilePickerSelectionMode.Multiple,
        settings = settings,
        onResult = onFilesPicked,
    )

    val directoryPickerLauncher = rememberFilePickerLauncher(
        type = FilePickerFileType.Folder,
        selectionMode = FilePickerSelectionMode.Single,
        settings = FilePickerSettings(title = "Pick a directory"),
        onResult = onDirectoryPicked,
    )

    val initialDirectoryPickerLauncher = rememberFilePickerLauncher(
        type = FilePickerFileType.Folder,
        selectionMode = FilePickerSelectionMode.Single,
        settings = FilePickerSettings(title = "Choose initial directory"),
        onResult = { files ->
            val dir = files.firstOrNull()
            if (dir != null) {
                initialDirectory = dir.getPath()
            }
        },
    )

    SampleScreenScaffold(
        title = "File Picker",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(vertical = 16.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text = "File selection using platform-native file pickers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Dialog title field
                OutlinedTextField(
                    value = dialogTitle,
                    onValueChange = { dialogTitle = it },
                    label = { Text("Dialog title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Initial directory section
                Text(
                    text = "Initial directory",
                    style = MaterialTheme.typography.labelLarge,
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = initialDirectory ?: "System default",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row {
                    TextButton(
                        onClick = { initialDirectoryPickerLauncher.launch() },
                        enabled = currentPlatform != Platform.Web,
                        contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Text("Change")
                    }

                    if (initialDirectory != null) {
                        TextButton(
                            onClick = { initialDirectory = null },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text("Reset")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // File type selector
                Text(
                    text = "File type",
                    style = MaterialTheme.typography.labelLarge,
                )

                Spacer(modifier = Modifier.height(4.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Spacer(modifier = Modifier.width(16.dp))
                fileTypeOptions.forEachIndexed { index, option ->
                    FilterChip(
                        selected = selectedTypeIndex == index,
                        onClick = { selectedTypeIndex = index },
                        label = { Text(option.label) },
                    )
                    if (index < fileTypeOptions.lastIndex) {
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                }
                Spacer(modifier = Modifier.width(16.dp))
            }

            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Spacer(modifier = Modifier.height(12.dp))

                // Single/multiple toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Select multiple files?",
                        modifier = Modifier.weight(1f),
                    )
                    AdaptiveSwitch(
                        checked = isMultiple,
                        onCheckedChange = { isMultiple = it },
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Action buttons
                AdaptiveButton(
                    onClick = {
                        if (isMultiple) {
                            multiplePickerLauncher.launch()
                        } else {
                            singlePickerLauncher.launch()
                        }
                    },
                ) {
                    Text("Pick Files")
                }

                Spacer(modifier = Modifier.height(8.dp))

                AdaptiveButton(
                    onClick = { directoryPickerLauncher.launch() },
                    enabled = currentPlatform != Platform.Web,
                ) {
                    Text(
                        text = "Pick Directory" +
                            if (currentPlatform == Platform.Web) " (Not supported on Web)" else "",
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                HorizontalDivider()

                Spacer(modifier = Modifier.height(16.dp))

                // Results section
                Text(
                    text = if (pickedFiles.isEmpty()) {
                        "No files selected"
                    } else {
                        "Files picked (${pickedFiles.size}):"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Spacer(modifier = Modifier.height(8.dp))

                pickedFiles.forEach { fileInfo ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(
                            text = fileInfo.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = fileInfo.path,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = fileInfo.streamingSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Counts cancellable chunks after opening [source]. Native/JVM sources stream;
 * a platform source implementation may buffer when opening (notably browser Blob
 * adapters), so this sample does not claim end-to-end constant-memory behavior.
 */
private suspend fun KmpFile.describeStreaming(): String = withContext(Dispatchers.Default) {
    try {
        val bytes = source().consumeByteCount()
        "$bytes bytes read in ${SAMPLE_STREAM_CHUNK_SIZE / 1024} KB chunks with kotlinx-io"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Not streamable: ${e.message}"
    }
}

private fun KmpFile.toPickedFileInfo(streamingSummary: String): PickedFileInfo =
    PickedFileInfo(
        file = this,
        name = getName().orEmpty(),
        path = getPath() ?: "Unknown path",
        streamingSummary = streamingSummary,
    )
