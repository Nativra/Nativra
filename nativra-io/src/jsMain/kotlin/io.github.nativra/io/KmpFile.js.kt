// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.io

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.w3c.files.Blob
import org.w3c.files.File
import org.w3c.files.FileReader

internal actual suspend fun readFileAsBytes(file: File): ByteArray = readBrowserFile(file)

internal actual fun sliceBrowserBlob(blob: Blob, end: Double): Blob = js("blob.slice(0, end)")

internal actual fun browserReaderArrayBuffer(reader: FileReader): ArrayBuffer? =
    js("reader.result instanceof ArrayBuffer ? reader.result : null")

internal actual fun arrayBufferByteLength(buffer: ArrayBuffer): Double = js("buffer.byteLength")

// Kotlin/JS represents ByteArray directly as Int8Array, so wrapping the freshly allocated
// FileReader ArrayBuffer avoids an extra copy (1x steady & peak memory).
internal actual fun arrayBufferToByteArray(buffer: ArrayBuffer): ByteArray =
    Int8Array(buffer).unsafeCast<ByteArray>()

internal actual fun browserReaderErrorName(reader: FileReader): String? = js(
    """(function () {
        var error = reader.error;
        var name = error == null ? null : error.name;
        return typeof name === 'string' ? name : null;
    })()""",
)
