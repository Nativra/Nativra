package io.github.nativra.io

import io.github.nativra.core.PlatformContext
import kotlinx.io.Buffer
import kotlinx.io.RawSource

actual suspend fun KmpFile.source(context: PlatformContext): RawSource =
    Buffer().apply { write(readFileAsBytes(file)) }

internal actual suspend fun KmpFile.readBoundedBytes(context: PlatformContext, maxBytes: Int): ByteArray =
    readBrowserFileBounded(file, maxBytes)
