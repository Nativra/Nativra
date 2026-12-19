// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.sample.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import io.github.nativra.sample.components.sampleImagePreviewRequest
import io.github.nativra.sample.utils.encodeSampleImage
import io.github.nativra.sample.utils.SampleImageException
import io.github.nativra.sample.utils.prepareSampleImage
import io.github.nativra.sample.utils.SampleImageWorkQueue
import io.github.nativra.sample.utils.sampleImageWork
import io.github.nativra.core.ExperimentalNativraApi
import io.github.nativra.core.LocalPlatformContext as LocalFileContext
import io.github.nativra.io.KmpFile
import io.github.nativra.io.releaseTemporaryCopy
import io.github.nativra.picker.FilePickerFileType
import io.github.nativra.picker.FilePickerSelectionMode
import io.github.nativra.picker.FilePickerSettings
import io.github.nativra.picker.FileSaverEvent
import io.github.nativra.picker.ImageRepresentationMode
import io.github.nativra.picker.rememberFilePickerLauncher
import io.github.nativra.picker.rememberFileSaverEventLauncher
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.ui.button.AdaptiveButton
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalNativraApi::class)
@Composable
fun FileSaverScreen(navigateBack: () -> Unit) {
    FileSaverScreen(
        navigateBack = navigateBack,
        rememberPick = { onResult ->
            val launcher = rememberFilePickerLauncher(
                type = FilePickerFileType.Image,
                selectionMode = FilePickerSelectionMode.Single,
                settings = FilePickerSettings(
                    title = "Choose a profile picture",
                    imageRepresentationMode = ImageRepresentationMode.Compatible,
                ),
                onResult = onResult,
            )
            val pick: () -> Unit = { launcher.launch() }
            pick
        },
        rememberSave = { onEvent ->
            val launcher = rememberFileSaverEventLauncher(onEvent = onEvent)
            val save: (ByteArray, String) -> Unit = { bytes, name ->
                launcher.launch(bytes = bytes, baseName = name, extension = "png")
            }
            save
        },
    )
}

@OptIn(ExperimentalNativraApi::class)
@Composable
internal fun FileSaverScreen(
    navigateBack: () -> Unit,
    rememberPick: @Composable ((List<KmpFile>) -> Unit) -> () -> Unit,
    rememberSave: @Composable ((FileSaverEvent) -> Unit) -> (ByteArray, String) -> Unit,
    prepareImage: suspend (KmpFile) -> ByteArray = { prepareSampleImage(it, circleCrop = true) },
    releaseInput: ((KmpFile) -> Unit)? = null,
    imageWork: SampleImageWorkQueue = sampleImageWork,
) {
    val fileContext = LocalFileContext.current
    val selection = remember(fileContext) {
        val releaseTemporaryInput: (KmpFile) -> Unit = { it.releaseTemporaryCopy(fileContext) }
        PickedImageSelection(limit = 1, release = releaseInput ?: releaseTemporaryInput)
    }
    DisposableEffect(selection) { onDispose { selection.dispose() } }
    val selectedFile = selection.files.firstOrNull()
    var selectionVersion by remember { mutableStateOf(0) }
    var preparedImage by remember { mutableStateOf<ByteArray?>(null) }
    val fileNameState = remember { TextFieldState("profile_picture") }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    var isPreparing by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    val isBusy = isPreparing || isSaving

    val pick = rememberPick { files ->
        selection.replace(files)
        isPreparing = selection.files.isNotEmpty()
        selectionVersion++
        preparedImage = null
        saveMessage = null
        saveFailed = false
    }

    val save = rememberSave { event ->
        val feedback = event.toSampleSaverFeedback()
        isSaving = feedback.isSaving
        saveFailed = feedback.failed
        saveMessage = feedback.message
        if (event is FileSaverEvent.Saved) event.file.releaseTemporaryCopy(fileContext)
    }

    // Read/decode only once per selection, before exposing even the preview to Coil.
    // An encoded-size cap alone is insufficient: the encoder also checks
    // header dimensions before allocating pixels. Browser Default is still its
    // event loop; the bounded synchronous decode is not a promise of worker offload.
    val generation = selectionVersion
    LaunchedEffect(selection, generation) {
        if (selectionVersion != generation) return@LaunchedEffect
        val file = selectedFile ?: return@LaunchedEffect
        isPreparing = true
        saveMessage = "Preparing preview…"
        try {
            val image = selection.consumeSaverInput(file) { imageWork.run { prepareImage(file) } }
            if (selectionVersion == generation) {
                preparedImage = image
                saveMessage = "Ready to export"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (selectionVersion == generation) {
                saveFailed = true
                saveMessage = (failure as? SampleImageException)?.message
                    ?: "Image could not be prepared. Choose a valid image within the demo limits."
            }
        } finally {
            if (selectionVersion == generation) isPreparing = false
        }
    }

    SampleScreenScaffold(
        title = "File Saver",
        navigateBack = navigateBack,
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(16.dp),
        ) {
            Text(
                text = "Pick an image up to 8 MiB, 4 megapixels and 4096 pixels per side. Export a circle-cropped PNG up to 512×512 pixels.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Circle avatar preview
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(200.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                val context = LocalPlatformContext.current
                val preparedImageRequest = remember(context, preparedImage) {
                    preparedImage?.let { sampleImagePreviewRequest(context, it) }
                }
                if (preparedImageRequest != null) {
                    AsyncImage(
                        model = preparedImageRequest,
                        contentDescription = "Profile picture",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = "Placeholder",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(80.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                state = fileNameState,
                label = { Text("File name") },
                lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(16.dp))

            AdaptiveButton(
                onClick = { if (!isSaving) pick() },
                enabled = !isSaving,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (!isPreparing && preparedImage == null) "Choose Photo" else "Change Photo")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            AdaptiveButton(
                onClick = {
                    // Preparation owns a bounded PNG; saving never rereads the original.
                    val bytes = preparedImage
                    if (bytes != null && !isPreparing && !isSaving) {
                        isSaving = true
                        saveFailed = false
                        saveMessage = "Waiting for save destination…"
                        try {
                            save(bytes, fileNameState.text.toString().ifBlank { "profile_picture" })
                        } catch (_: Exception) {
                            isSaving = false
                            saveFailed = true
                            saveMessage = "Export could not be started. Try again."
                        }
                    }
                },
                enabled = preparedImage != null && !isBusy,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.SaveAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (isBusy) "Export in progress…" else "Export Photo")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = saveMessage ?: "Export status",
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    saveMessage == null -> Color.Transparent
                    saveFailed -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.alpha(if (saveMessage != null) 1f else 0f),
            )
        }
    }
}

/** Sample UI state only; browser download requests are not terminal download success. */
internal data class SampleSaverFeedback(val isSaving: Boolean, val failed: Boolean, val message: String)

internal fun FileSaverEvent.toSampleSaverFeedback(): SampleSaverFeedback = when (this) {
    is FileSaverEvent.Saved -> SampleSaverFeedback(false, false, "Saved successfully")
    FileSaverEvent.Cancelled -> SampleSaverFeedback(false, false, "Save cancelled")
    is FileSaverEvent.DownloadStarted -> SampleSaverFeedback(
        false, false, "Download requested: $fileName. Check your browser's downloads.",
    )
    // FilePickerException.message is a diagnostic, not user-facing text.
    is FileSaverEvent.Failed -> SampleSaverFeedback(false, true, "Export failed. Try again.")
}

/** Bounded sample transformation, not an unrestricted image editor or decoder API. */
internal fun circleCropSampleImage(bytes: ByteArray): ByteArray = encodeSampleImage(bytes, circleCrop = true)

/** Transfer the sole selected input to its read lease before decode can suspend. */
internal suspend fun <T> PickedImageSelection.consumeSaverInput(file: KmpFile, decode: suspend () -> T): T =
    read(file) {
        replace(emptyList())
        decode()
    }
