package io.github.nativra.io

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.IOException
import org.khronos.webgl.ArrayBuffer
import org.w3c.files.Blob
import org.w3c.files.File
import org.w3c.files.FileReader
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Shared JS/Wasm event lifetime. The injected real reader is useful for browser abort tests. */
internal suspend fun readBrowserFile(file: File, reader: FileReader = FileReader()): ByteArray {
    checkedByteArraySize(file.size.toDouble().toULong())
    return readBrowserBlob(blob = file, maxBytes = null, reader = reader)
}

/**
 * Bounded JS/Wasm file read that slices the browser [File]/[Blob] to `maxBytes + 1`
 * before calling `FileReader.readAsArrayBuffer`. This avoids both multi-buffer memory
 * amplification and unbounded reads if the underlying file grows after the initial size check.
 */
internal suspend fun readBrowserFileBounded(
    file: File,
    maxBytes: Int,
    reader: FileReader? = null,
): ByteArray {
    require(maxBytes >= 0) { "maxBytes must not be negative" }
    currentCoroutineContext().ensureActive()
    val limit = maxBytes.toDouble()
    val reportedSize = file.size.toDouble()
    if (reportedSize.isNaN() || reportedSize < 0.0) {
        throw IOException("Browser returned an invalid file size")
    }
    if (reportedSize > limit) {
        throw IOException("File exceeds the $maxBytes byte limit")
    }
    // Use Double arithmetic (`limit + 1.0`) so `maxBytes == Int.MAX_VALUE` never overflows
    // to Int.MIN_VALUE (which W3C Blob.slice interprets as a negative end offset).
    val slice = sliceBrowserBlob(file, limit + 1.0)
    val sliceSize = slice.size.toDouble()
    if (sliceSize.isNaN() || sliceSize < 0.0) {
        throw IOException("Browser returned an invalid file slice size")
    }
    if (sliceSize > limit) {
        throw IOException("File exceeds the $maxBytes byte limit")
    }
    return readBrowserBlob(blob = slice, maxBytes = maxBytes, reader = reader ?: FileReader())
}

private suspend fun readBrowserBlob(blob: Blob, maxBytes: Int?, reader: FileReader): ByteArray =
    suspendCancellableCoroutine { continuation ->
        var finished = false
        fun cleanup() {
            reader.onload = null
            reader.onerror = null
            reader.onabort = null
        }
        fun fail(failure: Throwable) {
            if (finished) return
            finished = true
            cleanup()
            continuation.resumeWithException(failure)
        }
        reader.onload = {
            if (!finished) {
                val result = try {
                    extractBrowserReaderBytes(reader, maxBytes)
                } catch (failure: Throwable) {
                    fail(failure)
                    null
                }
                if (result != null) {
                    finished = true
                    cleanup()
                    continuation.resume(result)
                }
            }
        }
        reader.onerror = {
            fail(IOException("Browser file read failed: ${browserReaderErrorName(reader) ?: "unknown error"}"))
        }
        reader.onabort = { fail(IOException("Browser file read was aborted")) }
        continuation.invokeOnCancellation {
            if (!finished) {
                finished = true
                cleanup()
                if (reader.readyState == FileReader.LOADING) reader.abort()
            }
        }
        if (!finished) {
            try {
                reader.readAsArrayBuffer(blob)
            } catch (failure: Throwable) {
                fail(failure)
            }
        }
    }

private fun extractBrowserReaderBytes(reader: FileReader, maxBytes: Int?): ByteArray {
    val buffer = browserReaderArrayBuffer(reader)
        ?: throw IOException("Browser returned no file-read result")
    val byteLength = arrayBufferByteLength(buffer)
    if (byteLength.isNaN() || byteLength < 0.0) {
        throw IOException("Browser returned an invalid file-read result")
    }
    if (maxBytes != null && byteLength > maxBytes.toDouble()) {
        throw IOException("File exceeds the $maxBytes byte limit")
    }
    checkedByteArraySize(byteLength.toULong())
    return arrayBufferToByteArray(buffer)
}

internal expect fun sliceBrowserBlob(blob: Blob, end: Double): Blob

internal expect fun browserReaderArrayBuffer(reader: FileReader): ArrayBuffer?

internal expect fun arrayBufferByteLength(buffer: ArrayBuffer): Double

internal expect fun arrayBufferToByteArray(buffer: ArrayBuffer): ByteArray

// Wasm exposes FileReader.error as JsAny, unlike the dynamic JS DOM binding.
internal expect fun browserReaderErrorName(reader: FileReader): String?
