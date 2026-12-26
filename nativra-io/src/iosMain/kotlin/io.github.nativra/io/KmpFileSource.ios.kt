// Modified for nativra (2026-10-24): correctness, lifecycle, testing and build hardening.
package io.github.nativra.io

import io.github.nativra.core.InternalNativraApi
import io.github.nativra.core.PlatformContext
import kotlinx.io.RawSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** The returned stream owns its security-scope lease until close, including failure/cancellation cleanup. */
@OptIn(InternalNativraApi::class)
actual suspend fun KmpFile.source(context: PlatformContext): RawSource {
    val path = requireFilePath(context)
    return openIosFileSource(path, url.acquireSecurityScopedAccess())
}

internal fun openIosFileSource(path: String, access: AutoCloseable): RawSource =
    openScopedSource(access) { SystemFileSystem.source(Path(path)) }

internal actual suspend fun KmpFile.readBoundedBytes(context: PlatformContext, maxBytes: Int): ByteArray =
    source(context).readBounded(maxBytes)
