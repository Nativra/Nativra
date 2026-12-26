package io.github.nativra.io

import io.github.nativra.core.PlatformContext
import kotlinx.io.RawSource
import kotlinx.io.asSource
import java.io.FileNotFoundException

actual suspend fun KmpFile.source(context: PlatformContext): RawSource =
    context.contentResolver.openInputStream(uri)?.asSource()
        ?: throw FileNotFoundException("Unable to open $uri")

internal actual suspend fun KmpFile.readBoundedBytes(context: PlatformContext, maxBytes: Int): ByteArray =
    source(context).readBounded(maxBytes)
