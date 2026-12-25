@file:OptIn(io.github.nativra.core.ExperimentalNativraApi::class)

package io.github.nativra.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import io.github.nativra.core.ExperimentalNativraApi
import kotlinx.browser.window
import org.w3c.dom.url.URL
import org.w3c.files.Blob

internal expect fun hasBrowserPreviewApis(): Boolean

@ExperimentalNativraApi
@Composable
actual fun rememberFilePreviewLauncher(onResult: (PreviewResult) -> Unit): FilePreviewLauncher {
    val currentResult by rememberUpdatedState(onResult)
    val owner = remember { BrowserPreviewOwner { currentResult(it) } }
    DisposableEffect(owner) { onDispose { owner.dispose() } }
    return remember(owner) {
        FilePreviewLauncher(
            { PreviewCapabilities(isAvailable = hasBrowserPreviewApis(), requiresUserGesture = true) },
            onLaunch = owner::launch,
        )
    }
}

private class BrowserPreviewOwner(private var onResult: ((PreviewResult) -> Unit)?) {
    fun launch(content: PreviewContent) {
        val result = onResult ?: return
        // Keep window.open on the gesture's call stack.
        result(launchBrowserPreview(content))
    }

    fun dispose() {
        onResult = null
    }
}

internal class BrowserPreviewTab(val navigate: (String) -> Unit, val close: () -> Unit)

private fun openBrowserPreviewTab(): BrowserPreviewTab? {
    val tab = window.open("", "_blank") ?: return null
    if (tab.closed) return null
    try {
        tab.opener = null
        return BrowserPreviewTab({ tab.location.replace(it) }, { tab.close() })
    } catch (error: Exception) {
        tab.close()
        throw error
    }
}

// Blob navigations inherit the application's origin. Never navigate to HTML, SVG,
// XML or unspecified data that could be interpreted as an active document.
private val browserPreviewTypesByExtension = mapOf(
    "pdf" to "application/pdf", "txt" to "text/plain",
    "avif" to "image/avif", "bmp" to "image/bmp", "gif" to "image/gif", "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
    "flac" to "audio/flac", "m4a" to "audio/mp4", "mp3" to "audio/mpeg", "ogg" to "audio/ogg",
    "wav" to "audio/wav", "weba" to "audio/webm",
    "mp4" to "video/mp4", "ogv" to "video/ogg", "webm" to "video/webm",
)
private val browserPreviewTypes = browserPreviewTypesByExtension.values.toSet()
private const val previewUrlLifetimeMs = 60_000
private const val maxPendingPreviewUrls = 32
private val pendingPreviewUrls = mutableSetOf<String>()

internal fun launchBrowserPreview(
    content: PreviewContent,
    isAvailable: () -> Boolean = ::hasBrowserPreviewApis,
    openTab: () -> BrowserPreviewTab? = ::openBrowserPreviewTab,
    scheduleRevoke: (() -> Unit) -> Unit = { release ->
        window.setTimeout({ release(); null }, previewUrlLifetimeMs)
    },
    createUrl: (Blob) -> String = { URL.createObjectURL(it) },
    revokeUrl: (String) -> Unit = { URL.revokeObjectURL(it) },
): PreviewResult {
    val file = content.file.file
    return try {
        content.validateMimeType()
        val mime = when {
            content.mimeType != null -> previewMimeType(content.mimeType)
            file.type.isBlank() || file.type == "application/octet-stream" ->
                browserPreviewTypesByExtension[file.name.substringAfterLast('.', "").lowercase()]
            // Strip optional MIME parameters (e.g. ";charset=utf-8", ";codecs=vp9") from browser-supplied File.type.
            else -> previewMimeType(file.type.substringBefore(';').trim())
        }
        when {
            mime == null || mime !in browserPreviewTypes ->
                PreviewResult.Unsupported("This file type cannot be previewed in the browser")
            !isAvailable() -> PreviewResult.Unsupported("This browser does not support file preview tabs")
            pendingPreviewUrls.size >= maxPendingPreviewUrls ->
                PreviewResult.Error("Too many browser previews are awaiting URL cleanup")
            else -> {
                val tab = openTab() ?: return PreviewResult.Error("The browser blocked the file preview tab")
                var releaseUrl: (() -> Unit)? = null
                try {
                    val url = createUrl(if (file.type == mime) file else file.slice(contentType = mime))
                    pendingPreviewUrls.add(url)
                    releaseUrl = { if (pendingPreviewUrls.remove(url)) revokeUrl(url) }
                    tab.navigate(url)
                    scheduleRevoke(releaseUrl)
                    PreviewResult.Opened
                } catch (error: Throwable) {
                    try {
                        releaseUrl?.invoke()
                    } finally {
                        tab.close()
                    }
                    throw error
                }
            }
        }
    } catch (error: Throwable) {
        PreviewResult.Error("Could not open the browser file preview", error)
    }
}
