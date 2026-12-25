package io.github.nativra.share

import io.github.nativra.share.platform.privateShareAcl
import io.github.nativra.share.platform.privateShareCreationAttribute
import io.github.nativra.share.platform.shareProcessFileOwner
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

internal const val RETAINED_DESKTOP_PREVIEWS = 8
internal const val MAX_DESKTOP_PREVIEW_BYTES = 64L * 1024 * 1024

internal class DesktopPreviewStaging(
    private val tempParent: Path? = null,
) : AutoCloseable {
    private var directory: Path? = null
    private val retained = ArrayDeque<Path>()

    @Synchronized
    fun open(source: SeekableByteChannel, extension: String, open: (File) -> Unit) {
        require(source.size() <= MAX_DESKTOP_PREVIEW_BYTES) { "The desktop preview exceeds the 64 MiB copy limit" }

        val parent = directory ?: createDirectory().also { directory = it }
        val staged = parent.resolve("preview-${UUID.randomUUID()}.$extension")
        if (retained.size >= RETAINED_DESKTOP_PREVIEWS) {
            // Windows viewers may hold open handles on older previews; evict the first
            // deletable entry instead of failing all future previews.
            val removableIndex = retained.indexOfFirst { runCatching { Files.deleteIfExists(it) }.isSuccess }
            if (removableIndex >= 0) {
                retained.removeAt(removableIndex)
            }
        }

        val mode = "rw-------"
        val output = Files.newByteChannel(
            staged,
            setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS),
            privateShareCreationAttribute(parent, mode, directory = false),
        )
        try {
            output.use {
                secureFreshPath(staged, mode, directory = false)
                copyPreview(source, it)
            }
            open(staged.toFile())
            retained.addLast(staged)
        } catch (failure: Throwable) {
            deleteAfterFailure(staged, failure)
            throw failure
        }
    }

    @Synchronized
    override fun close() {
        // Some Windows viewers may still hold a file open during JVM shutdown.
        retained.removeAll { runCatching { Files.deleteIfExists(it) }.isSuccess }
        if (retained.isEmpty()) {
            directory?.let { Files.deleteIfExists(it) }
            directory = null
        }
    }

    private fun createDirectory(): Path {
        val configured = tempParent ?: defaultPreviewParent()
        val parent = resolvePreviewMacOsRootLink(configured.toAbsolutePath().normalize())
        verifyTempDirectory(parent)
        val mode = "rwx------"
        val path = Files.createTempDirectory(parent, "nativra-preview-", privateShareCreationAttribute(parent, mode))
        try {
            secureFreshPath(path, mode, directory = true)
            return path
        } catch (failure: Throwable) {
            deleteAfterFailure(path, failure)
            throw failure
        }
    }
}

private fun copyPreview(source: SeekableByteChannel, output: SeekableByteChannel) {
    val buffer = ByteBuffer.allocate(64 * 1024)
    var total = 0L
    while (true) {
        val count = source.read(buffer)
        if (count < 0) return
        total += count
        if (total > MAX_DESKTOP_PREVIEW_BYTES) throw IOException("The desktop preview exceeds the 64 MiB copy limit")
        buffer.flip()
        while (buffer.hasRemaining()) output.write(buffer)
        buffer.clear()
    }
}

private fun verifyTempDirectory(parent: Path) {
    if (isWindowsPreviewFileSystem(parent)) {
        verifyWindowsPreviewDirectories(parent, requireProcessOwner = true)
        return
    }

    val trustedOwners = trustedPosixPreviewOwners(parent)
    val attributes = readProtectedPosixPreviewDirectory(parent, trustedOwners)
    // Staging creates an owner-only child. A trusted sticky parent can protect
    // that child even when other users are allowed to create their own entries.
    verifyPosixPreviewEntry(parent, attributes, shareProcessFileOwner, trustedOwners)
}

private fun defaultPreviewParent(): Path {
    if (!System.getProperty("os.name").startsWith("Windows")) {
        return Path.of(System.getProperty("java.io.tmpdir"))
    }
    val localData = Path.of(System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: System.getProperty("user.home"))
        .toAbsolutePath().normalize()
    verifyWindowsPreviewDirectories(localData, requireProcessOwner = true)
    val appDirectory = ensureWindowsPreviewDirectory(localData, "Nativra")
    return ensureWindowsPreviewDirectory(appDirectory, "preview", requireOwnerOnlyAcl = true)
}

private fun ensureWindowsPreviewDirectory(parent: Path, name: String, requireOwnerOnlyAcl: Boolean = false): Path {
    val path = parent.resolve(name)
    try {
        Files.createDirectory(path, privateShareCreationAttribute(parent))
    } catch (_: FileAlreadyExistsException) {
        verifyWindowsPreviewDirectories(path, requireProcessOwner = true)
        if (requireOwnerOnlyAcl) {
            verifyOwnerOnlyPreviewAcl(previewAclView(path))
            verifyWindowsPreviewSddl(path, requireOwnerOnly = true)
        }
        return path
    }
    try {
        secureFreshPath(path, "rwx------", directory = true)
        return path
    } catch (failure: Throwable) {
        deleteAfterFailure(path, failure)
        throw failure
    }
}

private fun secureFreshPath(path: Path, mode: String, directory: Boolean) {
    check(Files.getOwner(path, NOFOLLOW_LINKS) == shareProcessFileOwner) {
        "The desktop preview staging path belongs to another filesystem owner"
    }
    if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
        check(Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == PosixFilePermissions.fromString(mode)) {
            "The desktop preview staging path must have owner-only permissions"
        }
        if (directory && isMacOsPreviewHost()) verifyMacOsPreviewDirectory(path)
    } else {
        val view = previewAclView(path)
        // Windows creation attributes may inherit ACEs. Harden the fresh entry before writing any data.
        view.acl = privateShareAcl(directory)
        verifyOwnerOnlyPreviewAcl(view)
        verifyWindowsPreviewSddl(path, requireOwnerOnly = true)
    }
}

private fun previewAclView(path: Path): AclFileAttributeView =
    Files.getFileAttributeView(path, AclFileAttributeView::class.java, NOFOLLOW_LINKS)
        ?: throw UnsupportedOperationException("The desktop preview staging filesystem has no verifiable ACL")

private fun verifyOwnerOnlyPreviewAcl(view: AclFileAttributeView) {
    val allowed = view.acl.filter { it.type() == AclEntryType.ALLOW }
    check(allowed.isNotEmpty() && allowed.all { it.principal() == shareProcessFileOwner }) {
        "The desktop preview staging ACL must grant access only to the owner"
    }
}

private fun deleteAfterFailure(path: Path, failure: Throwable) {
    try {
        Files.deleteIfExists(path)
    } catch (cleanup: Exception) {
        failure.addSuppressed(cleanup)
    }
}
