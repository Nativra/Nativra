package io.github.nativra.io

import io.github.nativra.core.PlatformContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import org.w3c.dom.events.Event
import org.w3c.files.FileReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Browser-native bounded read tests verifying Blob.slice(0, maxBytes + 1) and bulk transfer. */
class BrowserBoundedReadTest {
    @Test
    fun negativeMaxBytesThrowsIllegalArgumentWithoutSlicingOrReading() = runTest {
        val raw = browserFixtureFile("neg", "hello")
        installBrowserSliceSpy(raw)
        val file = KmpFile(raw)
        for (limit in listOf(-1, Int.MIN_VALUE)) {
            val error = assertFailsWith<IllegalArgumentException> {
                file.readByteArray(PlatformContext.INSTANCE, limit)
            }
            assertEquals("maxBytes must not be negative", error.message)
        }
        assertEquals(0, browserSliceCallCount(raw))
    }

    @Test
    fun maxBytesZeroReadsEmptyFileAndRejectsNonEmptyFile() = runTest {
        val emptyRaw = browserBinaryFixtureFile("empty", byteArrayOf())
        installBrowserSliceSpy(emptyRaw)
        assertContentEquals(byteArrayOf(), KmpFile(emptyRaw).readByteArray(PlatformContext.INSTANCE, 0))
        assertEquals(1, browserSliceCallCount(emptyRaw))
        assertEquals(1.0, browserLastSliceEnd(emptyRaw))

        val nonEmptyRaw = browserBinaryFixtureFile("one", byteArrayOf(42))
        installBrowserSliceSpy(nonEmptyRaw)
        val error = assertFailsWith<IOException> {
            KmpFile(nonEmptyRaw).readByteArray(PlatformContext.INSTANCE, 0)
        }
        assertEquals("File exceeds the 0 byte limit", error.message)
        assertEquals(0, browserSliceCallCount(nonEmptyRaw))
    }

    @Test
    fun maxBytesIntMaxValueSlicesWithoutSignedOverflowAndRejectsOversizedMetadata() = runTest {
        val payload = byteArrayOf(0x01, 0x7F, 0x80.toByte(), 0xFF.toByte())
        val raw = browserBinaryFixtureFile("maxint", payload)
        installBrowserSliceSpy(raw)
        assertContentEquals(payload, KmpFile(raw).readByteArray(PlatformContext.INSTANCE, Int.MAX_VALUE))
        assertEquals(1, browserSliceCallCount(raw))
        assertEquals(Int.MAX_VALUE.toDouble() + 1.0, browserLastSliceEnd(raw))

        val hugeRaw = browserSpoofedSizeFile(
            name = "huge",
            bytes = payload,
            reportedSize = Int.MAX_VALUE.toDouble() + 1.0,
            spoofSliceSize = false,
        )
        val error = assertFailsWith<IOException> {
            readBrowserFileBounded(hugeRaw, Int.MAX_VALUE)
        }
        assertEquals("File exceeds the ${Int.MAX_VALUE} byte limit", error.message)
        assertEquals(0, browserSliceCallCount(hugeRaw))
    }

    @Test
    fun exactLimitReturnsAllBytesAndOneOverLimitThrowsWithoutReading() = runTest {
        for (size in listOf(4, 65_537)) {
            val payload = ByteArray(size) { (it and 0xFF).toByte() }
            val raw = browserBinaryFixtureFile("exact-$size", payload)
            installBrowserSliceSpy(raw)
            assertContentEquals(payload, KmpFile(raw).readByteArray(size))
            assertEquals(1, browserSliceCallCount(raw))
            assertEquals(size.toDouble() + 1.0, browserLastSliceEnd(raw))

            val overRaw = browserBinaryFixtureFile("over-$size", ByteArray(size + 1) { (it and 0xFF).toByte() })
            installBrowserSliceSpy(overRaw)
            val error = assertFailsWith<IOException> {
                KmpFile(overRaw).readByteArray(PlatformContext.INSTANCE, size)
            }
            assertEquals("File exceeds the $size byte limit", error.message)
            assertEquals(0, browserSliceCallCount(overRaw))
        }
    }

    @Test
    fun binaryNonUtf8BytesRoundTripExactly() = runTest {
        val allBytes = ByteArray(256) { it.toByte() } + byteArrayOf(
            0x00, 0x80.toByte(), 0xC0.toByte(), 0xAF.toByte(), 0xFE.toByte(), 0xFF.toByte(),
        )
        val file = KmpFile(browserBinaryFixtureFile("binary-all", allBytes))
        assertContentEquals(allBytes, file.readByteArray(PlatformContext.INSTANCE, allBytes.size))
        assertContentEquals(allBytes, file.readByteArray(allBytes.size))
    }

    @Test
    fun growingFileDetectedAtSliceSizeThrowsBeforeReading() = runTest {
        val largeBytes = ByteArray(100_000) { (it % 251).toByte() }
        val growing = browserSpoofedSizeFile(
            name = "growing-slice",
            bytes = largeBytes,
            reportedSize = 16.0,
            spoofSliceSize = false,
        )
        val reader = FileReader()
        val error = assertFailsWith<IOException> {
            readBrowserFileBounded(growing, maxBytes = 16, reader = reader)
        }
        assertEquals("File exceeds the 16 byte limit", error.message)
        assertEquals(1, browserSliceCallCount(growing))
        assertEquals(17.0, browserLastSliceEnd(growing))
        assertEquals(FileReader.EMPTY, reader.readyState)
        assertDetached(reader)
    }

    @Test
    fun growingFileWithStaleSliceSizeReadsOnlyMaxBytesPlusOneAndThrows() = runTest {
        val largeBytes = ByteArray(100_000) { (it % 251).toByte() }
        val growing = browserSpoofedSizeFile(
            name = "growing-reader",
            bytes = largeBytes,
            reportedSize = 16.0,
            spoofSliceSize = true,
        )
        val reader = FileReader()
        val error = assertFailsWith<IOException> {
            readBrowserFileBounded(growing, maxBytes = 16, reader = reader)
        }
        assertEquals("File exceeds the 16 byte limit", error.message)
        assertEquals(1, browserSliceCallCount(growing))
        assertEquals(17.0, browserLastSliceEnd(growing))
        assertEquals(17.0, browserReaderResultByteLength(reader))
        assertDetached(reader)
    }

    @Test
    fun boundedReadRespectsCancellationAbortAndErrors() = runTest {
        val preCancelledRaw = browserFixtureFile("cancelled", "abc")
        installBrowserSliceSpy(preCancelledRaw)
        val cancelledJob = Job().apply { cancel() }
        assertFailsWith<CancellationException> {
            withContext(cancelledJob) {
                KmpFile(preCancelledRaw).readByteArray(PlatformContext.INSTANCE, 10)
            }
        }
        assertEquals(0, browserSliceCallCount(preCancelledRaw))

        val cancelReader = FileReader()
        val cancelRead = async(start = CoroutineStart.UNDISPATCHED) {
            readBrowserFileBounded(browserFixtureFile("large", "a".repeat(100_000)), 100_000, cancelReader)
        }
        cancelRead.cancel()
        cancelRead.join()
        assertTrue(cancelReader.readyState != FileReader.LOADING)
        assertDetached(cancelReader)

        supervisorScope {
            val abortReader = FileReader()
            val abortRead = async(start = CoroutineStart.UNDISPATCHED) {
                readBrowserFileBounded(browserFixtureFile("abort", "abc"), 10, abortReader)
            }
            abortReader.abort()
            assertEquals("Browser file read was aborted", assertFailsWith<IOException> { abortRead.await() }.message)
            assertDetached(abortReader)
        }

        val errorReader = FileReader()
        installBrowserReaderErrorFixture(errorReader, nonStringName = false)
        try {
            supervisorScope {
                val read = async(start = CoroutineStart.UNDISPATCHED) {
                    readBrowserFileBounded(browserFixtureFile("err", "abc"), 10, errorReader)
                }
                try {
                    errorReader.dispatchEvent(Event("error"))
                    assertDetached(errorReader)
                    assertEquals(
                        "Browser file read failed: NotReadableError",
                        assertFailsWith<IOException> { read.await() }.message,
                    )
                } finally {
                    read.cancel()
                    errorReader.abort()
                }
            }
        } finally {
            assertTrue(removeBrowserReaderErrorFixture(errorReader))
        }
    }

    private fun assertDetached(reader: FileReader) {
        assertNull(reader.onload)
        assertNull(reader.onerror)
        assertNull(reader.onabort)
    }
}
