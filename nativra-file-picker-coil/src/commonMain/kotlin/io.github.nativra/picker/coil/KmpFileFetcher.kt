// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.picker.coil

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import io.github.nativra.io.KmpFile
import io.github.nativra.io.readByteArray
import io.github.nativra.io.source
import io.github.nativra.io.getSize
import io.github.nativra.io.getMimeType
import io.github.nativra.core.PlatformContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.readByteArray
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer

expect fun coil3.PlatformContext.toNativraPlatformContext(): PlatformContext
internal expect val browserFileBuffering: Boolean

/**
 * Streams encoded bytes on native and JVM targets. Coil owns the returned source and closes it
 * when the request finishes, fails or is cancelled. Direct callers must close the returned source.
 *
 * Opening and reading can block. Keep Coil's fetch/decode dispatchers off the main thread, and
 * call [fetch] on a background dispatcher when using the fetcher directly. Set a request size
 * appropriate for the display to limit decoded image memory.
 */
class KmpFileFetcher(
    private val file: KmpFile,
    private val options: Options,
) : Fetcher {
    private var maxInMemoryBytes: Int = DEFAULT_BROWSER_MAX_BYTES
    private var customSourceOpener: (suspend (PlatformContext) -> RawSource)? = null

    private var wrapSource: (BufferedSource) -> ImageSource = { ImageSource(it, options.fileSystem) }

    /** Native/JVM sources stream. Browsers must buffer, so they have an explicit configurable cap. */
    constructor(file: KmpFile, options: Options, maxInMemoryBytes: Int) : this(file, options) {
        require(maxInMemoryBytes >= 0) { "maxInMemoryBytes must not be negative" }
        this.maxInMemoryBytes = maxInMemoryBytes
    }

    private constructor(
        file: KmpFile,
        options: Options,
        maxInMemoryBytes: Int,
        sourceOpener: suspend (PlatformContext) -> RawSource,
        wrapSource: (BufferedSource) -> ImageSource,
    ) : this(file, options, maxInMemoryBytes) {
        this.wrapSource = wrapSource
        this.customSourceOpener = sourceOpener
    }

    override suspend fun fetch(): FetchResult {
        val context = options.context.toNativraPlatformContext()
        currentCoroutineContext().ensureActive()
        if (browserFileBuffering) {
            val size = file.getSize(context)
            if (size == null || size < 0 || size > maxInMemoryBytes) {
                throw IOException("Browser image exceeds the $maxInMemoryBytes byte in-memory limit")
            }
            if (customSourceOpener == null) {
                val bytes = file.readByteArray(context, maxInMemoryBytes)
                currentCoroutineContext().ensureActive()
                val mimeType = file.getMimeType(context)
                currentCoroutineContext().ensureActive()
                val buffered = Buffer().write(bytes)
                var closeOwned: () -> Unit = { buffered.close() }
                try {
                    val image = wrapSource(buffered)
                    closeOwned = { image.close() }
                    currentCoroutineContext().ensureActive()
                    return SourceFetchResult(
                        source = image,
                        mimeType = mimeType,
                        dataSource = DataSource.MEMORY,
                    )
                } catch (failure: Throwable) {
                    try {
                        closeOwned()
                    } catch (cleanup: Throwable) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                    throw failure
                }
            }
        }
        val raw = customSourceOpener?.invoke(context) ?: file.source(context)
        var closeOwned: () -> Unit = { raw.close() }
        try {
            currentCoroutineContext().ensureActive()
            val mimeType = file.getMimeType(context)
            currentCoroutineContext().ensureActive()
            val buffered = KmpFileOkioSource(raw).buffer()
            closeOwned = { buffered.close() }
            val image = wrapSource(buffered)
            closeOwned = { image.close() }
            currentCoroutineContext().ensureActive()
            return SourceFetchResult(
                source = image,
                mimeType = mimeType,
                dataSource = if (browserFileBuffering) DataSource.MEMORY else DataSource.DISK,
            )
        } catch (failure: Throwable) {
            try {
                closeOwned()
            } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    class Factory() : Fetcher.Factory<KmpFile> {
        private var maxInMemoryBytes: Int = DEFAULT_BROWSER_MAX_BYTES

        constructor(maxInMemoryBytes: Int) : this() {
            require(maxInMemoryBytes >= 0) { "maxInMemoryBytes must not be negative" }
            this.maxInMemoryBytes = maxInMemoryBytes
        }
        override fun create(
            data: KmpFile,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher {
            return KmpFileFetcher(data, options, maxInMemoryBytes)
        }
    }

    companion object {
        /** Browsers have no synchronous streaming File source; caller can lower/raise this cap. */
        const val DEFAULT_BROWSER_MAX_BYTES: Int = 64 * 1024 * 1024

        internal fun createForTest(
            file: KmpFile,
            options: Options,
            maxInMemoryBytes: Int = DEFAULT_BROWSER_MAX_BYTES,
            wrapSource: (BufferedSource) -> ImageSource = { ImageSource(it, options.fileSystem) },
            sourceOpener: suspend (PlatformContext) -> RawSource,
        ): KmpFileFetcher = KmpFileFetcher(file, options, maxInMemoryBytes, sourceOpener, wrapSource)
    }
}

/**
 * Adapts a [RawSource] to [okio.Source] for Coil while bounding every underlying read to
 * [READ_BUFFER_SIZE] bytes. Closing this source closes the raw source exactly once, so the
 * successful [SourceFetchResult] can hand ownership to Coil without retaining a second copy.
 *
 * A raw read that appends bytes and then throws leaves those bytes buffered here. The next
 * read delivers them before touching the raw source again, so no successfully read bytes are
 * lost and the returned count always matches the bytes appended to the caller's sink.
 */
internal class KmpFileOkioSource(
    private val rawSource: RawSource,
) : Source {

    private val chunk = kotlinx.io.Buffer()
    private var closed = false

    override fun read(sink: Buffer, byteCount: Long): Long {
        check(!closed) { "closed" }
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        if (byteCount == 0L) return 0L

        if (chunk.size > 0L) {
            // Deliver bytes retained by a previous raw read that appended them and then threw.
            val retainedCount = minOf(byteCount, chunk.size, READ_BUFFER_SIZE.toLong())
            val retained = chunk.readByteArray(retainedCount.toInt())
            sink.write(retained)
            return retained.size.toLong()
        }

        val requested = minOf(byteCount, READ_BUFFER_SIZE.toLong())
        val read = rawSource.readAtMostTo(chunk, requested)
        if (read == -1L && chunk.size == 0L) return -1L
        if (read !in 1L..requested || chunk.size != read) {
            val appended = chunk.size
            chunk.clear()
            throw IOException("RawSource returned $read for a request of $requested and appended $appended")
        }
        sink.write(chunk.readByteArray(read.toInt()))
        return read
    }

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() {
        if (closed) return
        closed = true
        rawSource.close()
    }

    internal companion object {
        internal const val READ_BUFFER_SIZE: Int = 8 * 1024
    }
}
