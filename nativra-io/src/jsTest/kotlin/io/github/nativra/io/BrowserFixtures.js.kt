package io.github.nativra.io

import org.khronos.webgl.Int8Array
import org.khronos.webgl.toInt8Array
import org.w3c.files.File
import org.w3c.files.FileReader

internal actual fun browserFixtureFile(name: String, content: String): File = js("new File([content], name)")

internal actual fun browserBinaryFixtureFile(name: String, bytes: ByteArray): File =
    createBinaryFixtureFile(name, bytes.toInt8Array())

private fun createBinaryFixtureFile(name: String, data: Int8Array): File =
    js("new File([data], name, { type: 'application/octet-stream' })")

internal actual fun browserSpoofedSizeFile(
    name: String,
    bytes: ByteArray,
    reportedSize: Double,
    spoofSliceSize: Boolean,
): File = createSpoofedSizeFile(
    createBinaryFixtureFile(name, bytes.toInt8Array()),
    reportedSize,
    spoofSliceSize,
)

private fun createSpoofedSizeFile(file: File, reportedSize: Double, spoofSliceSize: Boolean): File = js(
    """(function () {
        Object.defineProperty(file, 'size', { configurable: true, get: function () { return reportedSize; } });
        var origSlice = file.slice.bind(file);
        file.__sliceCalls = 0;
        file.__lastSliceStart = -1;
        file.__lastSliceEnd = -1;
        file.slice = function (start, end, contentType) {
            file.__sliceCalls += 1;
            file.__lastSliceStart = start;
            file.__lastSliceEnd = end;
            var sliced = origSlice(start, end, contentType);
            if (spoofSliceSize) {
                Object.defineProperty(sliced, 'size', { configurable: true, get: function () { return reportedSize; } });
            }
            return sliced;
        };
        return file;
    })()""",
)

internal actual fun installBrowserSliceSpy(file: File): Unit = js(
    """(function () {
        var origSlice = file.slice.bind(file);
        file.__sliceCalls = 0;
        file.__lastSliceStart = -1;
        file.__lastSliceEnd = -1;
        file.slice = function (start, end, contentType) {
            file.__sliceCalls += 1;
            file.__lastSliceStart = start;
            file.__lastSliceEnd = end;
            return origSlice(start, end, contentType);
        };
    })()""",
)

internal actual fun browserSliceCallCount(file: File): Int = js("file.__sliceCalls || 0")

internal actual fun browserLastSliceEnd(file: File): Double = js("typeof file.__lastSliceEnd === 'number' ? file.__lastSliceEnd : -1")

internal actual fun browserReaderResultByteLength(reader: FileReader): Double =
    js("reader.result instanceof ArrayBuffer ? reader.result.byteLength : -1")

internal actual fun installBrowserReaderErrorFixture(reader: FileReader, nonStringName: Boolean): Unit = js(
    """(function () {
        if (Object.prototype.hasOwnProperty.call(reader, 'error')) {
            throw new Error('Expected a fresh FileReader without an own error property');
        }
        var error = nonStringName ? { name: 17 } : new DOMException('ignored native message', 'NotReadableError');
        var accessed = false;
        Object.defineProperty(reader, 'error', {
            configurable: true,
            get: function () {
                if (accessed) throw new Error('FileReader.error was read more than once');
                accessed = true;
                return error;
            }
        });
    })()""",
)

internal actual fun removeBrowserReaderErrorFixture(reader: FileReader): Boolean = js("delete reader.error")
