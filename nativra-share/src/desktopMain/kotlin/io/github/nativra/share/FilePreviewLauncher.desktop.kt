@file:OptIn(io.github.nativra.core.ExperimentalNativraApi::class)

package io.github.nativra.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.github.nativra.core.ExperimentalNativraApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.AWTError
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.io.File

@ExperimentalNativraApi
@Composable
actual fun rememberFilePreviewLauncher(onResult: (PreviewResult) -> Unit): FilePreviewLauncher {
    val scope = rememberCoroutineScope()
    val currentResult by rememberUpdatedState(onResult)
    return remember(scope) {
        FilePreviewLauncher({ PreviewCapabilities(isAvailable = desktopPreviewAvailable()) }) { content ->
            scope.launch {
                val result = withContext(Dispatchers.IO) { launchDesktopPreview(content) }
                currentCoroutineContext().ensureActive()
                currentResult(result)
            }
        }
    }
}

private fun desktopPreviewAvailable(): Boolean = try {
    !GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported() &&
        Desktop.getDesktop().isSupported(Desktop.Action.OPEN)
} catch (_: Exception) {
    false
} catch (_: AWTError) {
    false
} catch (_: LinkageError) {
    false
}

private val previewExtensions = setOf(
    "pdf", "txt", "md", "csv", "json", "rtf",
    "png", "jpg", "jpeg", "webp", "gif", "bmp", "tif", "tiff", "heic", "heif", "avif",
    "mp3", "wav", "m4a", "ogg", "flac", "mp4", "mov", "webm", "mkv",
    "docx", "xlsx", "pptx", "odt", "ods", "odp",
)

private val forbiddenIntermediateExtensions = setOf(
    "exe", "bat", "cmd", "com", "msi", "msp", "ps1", "psm1", "vbs", "vbe",
    "js", "jse", "wsf", "wsh", "scr", "pif", "lnk", "hta", "cpl", "dll",
    "sh", "bash", "zsh", "csh", "ksh", "command", "app", "jar", "dmg",
    "pkg", "desktop", "run", "bin", "out", "elf", "html", "htm", "svg",
    "py", "pyw", "rb", "pl", "php", "lua", "awk", "tcl", "kts", "groovy",
    "swift", "scpt", "applescript", "reg", "inf", "xhtml", "mhtml", "xml",
    "iso", "img", "vhd", "vhdx",
)

private fun hasAllowedPreviewName(file: File): Boolean {
    val name = file.name
    val parts = name.split('.')
    if (parts.size < 2) return false
    val ext = parts.last().lowercase()
    if (ext !in previewExtensions) return false
    val intermediate = parts.subList(1, parts.lastIndex)
    return intermediate.none { it.lowercase() in forbiddenIntermediateExtensions }
}

private val desktopPreviewStaging by lazy {
    DesktopPreviewStaging().also { staging ->
        Runtime.getRuntime().addShutdownHook(Thread {
            runCatching { staging.close() }
        })
    }
}

internal fun launchDesktopPreview(
    content: PreviewContent,
    isAvailable: () -> Boolean = ::desktopPreviewAvailable,
    staging: () -> DesktopPreviewStaging = { desktopPreviewStaging },
    open: (File) -> Unit = { Desktop.getDesktop().open(it) },
): PreviewResult = try {
    content.validateMimeType()
    val file = content.file.file
    val path = file.toPath()
    if (path.any { it.toString() == ".." }) {
        PreviewResult.Unsupported("The desktop file preview rejects paths containing parent directory traversal segments")
    } else {
        withDesktopPreviewSource(path) { source, sourceName ->
            when {
                !hasAllowedPreviewName(file) || !hasAllowedPreviewName(sourceName.toFile()) ->
                    PreviewResult.Unsupported("The desktop file preview supports only recognized document and media extensions")
                !isAvailable() -> PreviewResult.Unsupported("The desktop environment does not provide a file opener")
                else -> {
                    staging().open(source, file.extension, open)
                    PreviewResult.Opened
                }
            }
        }
    }
} catch (error: UnsupportedOperationException) {
    PreviewResult.Unsupported(error.message ?: "The desktop file opener is unavailable")
} catch (error: Exception) {
    PreviewResult.Error("Could not open the desktop file preview", error)
} catch (error: AWTError) {
    PreviewResult.Error("Could not initialize the desktop file viewer", error)
} catch (error: LinkageError) {
    PreviewResult.Unsupported(error.message ?: "The desktop file opener could not be loaded")
}
