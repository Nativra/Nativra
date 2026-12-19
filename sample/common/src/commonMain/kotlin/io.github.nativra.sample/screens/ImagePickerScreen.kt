// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.sample.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.nativra.core.LocalPlatformContext
import io.github.nativra.io.KmpFile
import io.github.nativra.io.releaseTemporaryCopy
import io.github.nativra.picker.FilePickerFileType
import io.github.nativra.picker.FilePickerSelectionMode
import io.github.nativra.picker.FilePickerSettings
import io.github.nativra.picker.ImageRepresentationMode
import io.github.nativra.picker.rememberFilePickerLauncher
import io.github.nativra.sample.components.SampleImagePreview
import io.github.nativra.sample.components.SampleScreenScaffold
import io.github.nativra.sample.utils.MAX_PICKED_IMAGES
import io.github.nativra.sample.utils.prepareSampleImage
import io.github.nativra.sample.utils.sampleImageWork
import io.github.nativra.ui.button.AdaptiveButton
import io.github.nativra.ui.toggle.AdaptiveSwitch
import kotlinx.coroutines.CancellationException

@Composable
fun ImagePickerScreen(navigateBack: () -> Unit) {
    ImagePickerScreen(
        navigateBack = navigateBack,
        rememberPick = { multiple, onResult ->
            val single = rememberFilePickerLauncher(
                type = FilePickerFileType.Image,
                selectionMode = FilePickerSelectionMode.Single,
                settings = FilePickerSettings(
                    title = "Pick an image",
                    imageRepresentationMode = ImageRepresentationMode.Compatible,
                ),
                onResult = onResult,
            )
            val many = rememberFilePickerLauncher(
                type = FilePickerFileType.Image,
                selectionMode = FilePickerSelectionMode.Multiple(MAX_PICKED_IMAGES),
                settings = FilePickerSettings(
                    title = "Pick images",
                    imageRepresentationMode = ImageRepresentationMode.Compatible,
                ),
                onResult = onResult,
            )
            val pick: () -> Unit = { if (multiple) many.launch() else single.launch() }
            pick
        },
    )
}

@Composable
internal fun ImagePickerScreen(
    navigateBack: () -> Unit,
    rememberPick: @Composable (Boolean, (List<KmpFile>) -> Unit) -> () -> Unit,
    preparePreview: suspend (KmpFile) -> ByteArray = { file ->
        sampleImageWork.run { prepareSampleImage(file, circleCrop = false) }
    },
    releaseInput: ((KmpFile) -> Unit)? = null,
) {
    val context = LocalPlatformContext.current
    val selection = remember(context) {
        val releaseTemporaryInput: (KmpFile) -> Unit = { it.releaseTemporaryCopy(context) }
        PickedImageSelection(release = releaseInput ?: releaseTemporaryInput)
    }
    DisposableEffect(selection) { onDispose { selection.dispose() } }
    val files = selection.files
    var isMultiple by remember { mutableStateOf(false) }
    var selectionVersion by remember { mutableStateOf(0) }
    val pick = rememberPick(isMultiple) { picked ->
        selection.replace(picked)
        selectionVersion++
    }
    val generation = selectionVersion

    SampleScreenScaffold(
        title = "Image Picker",
        navigateBack = navigateBack,
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 16.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
                start = 16.dp,
                end = 16.dp,
            ),
            modifier = Modifier
                .fillMaxSize()
                .testTag("picked-images"),
        ) {
            item {
                Column {
                    Text(
                        text = "Select up to $MAX_PICKED_IMAGES images. Previews accept up to 8 MiB and 4 megapixels per image.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Select multiple images?",
                            modifier = Modifier.weight(1f),
                        )
                        AdaptiveSwitch(
                            checked = isMultiple,
                            onCheckedChange = { isMultiple = it },
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    AdaptiveButton(
                        onClick = pick,
                    ) {
                        Text("Pick Image")
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    HorizontalDivider()

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = when {
                            files.isEmpty() -> "No images selected"
                            files.size == 1 -> "1 image picked:"
                            else -> "${files.size} images picked:"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            itemsIndexed(files, key = { index, _ -> "$generation/$index" }) { _, file ->
                SampleImagePreview(
                    file = file,
                    load = {
                        if (generation != selectionVersion) throw CancellationException("Image selection changed")
                        selection.read(file) { preparePreview(file) }
                    },
                    contentDescription = "Picked image",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .padding(vertical = 4.dp)
                        .clip(MaterialTheme.shapes.medium),
                )
            }
        }
    }
}

/** All bookkeeping stays on the UI thread; a reader retains its file across suspension. */
internal class PickedImageSelection(
    private val limit: Int = MAX_PICKED_IMAGES,
    private val release: (KmpFile) -> Unit,
) {
    var files by mutableStateOf<List<KmpFile>>(emptyList())
        private set
    private val readers = mutableMapOf<KmpFile, Int>()
    private var disposed = false

    fun replace(picked: List<KmpFile>) {
        val retained = if (disposed) emptyList() else picked.take(limit)
        val discarded = (files + picked).toSet() - retained.toSet()
        files = retained
        discarded.filterNot(readers::containsKey).forEach(release)
    }

    suspend fun <T> read(file: KmpFile, block: suspend () -> T): T {
        check(file in files) { "The image selection has changed." }
        readers[file] = (readers[file] ?: 0) + 1
        try {
            return block()
        } finally {
            val remaining = readers.getValue(file) - 1
            if (remaining == 0) {
                readers.remove(file)
                if (file !in files) release(file)
            } else readers[file] = remaining
        }
    }

    fun dispose() {
        disposed = true
        replace(emptyList())
    }
}
