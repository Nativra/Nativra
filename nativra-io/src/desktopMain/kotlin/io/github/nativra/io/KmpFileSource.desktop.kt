package io.github.nativra.io

import io.github.nativra.core.PlatformContext
import kotlinx.io.RawSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

actual suspend fun KmpFile.source(context: PlatformContext): RawSource =
    SystemFileSystem.source(Path(file.absolutePath))

internal actual suspend fun KmpFile.readBoundedBytes(context: PlatformContext, maxBytes: Int): ByteArray =
    source(context).readBounded(maxBytes)
