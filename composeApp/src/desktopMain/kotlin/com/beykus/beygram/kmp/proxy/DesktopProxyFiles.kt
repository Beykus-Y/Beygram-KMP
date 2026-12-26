package com.beykus.beygram.kmp.proxy

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/** Shared application data directory for proxy settings and mihomo (aligned with %APPDATA%\BeyGram-KMP). */
internal fun desktopProxyDataDir(): Path {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    return if (appData != null) Path.of(appData, "BeyGram-KMP") else Path.of(System.getProperty("user.home"), ".beygram-kmp")
}

/** Best-effort owner-only file permissions (POSIX 0600 or a single-user NTFS DACL). */
internal fun restrictFileToOwner(path: Path) {
    runCatching {
        val posix = Files.getFileAttributeView(path, PosixFileAttributeView::class.java)
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rw-------"))
            return
        }
    }
    runCatching {
        val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
        val owner = acl.owner ?: return
        val permissions = setOf(
            AclEntryPermission.READ_DATA,
            AclEntryPermission.WRITE_DATA,
            AclEntryPermission.APPEND_DATA,
            AclEntryPermission.READ_ATTRIBUTES,
            AclEntryPermission.WRITE_ATTRIBUTES,
            AclEntryPermission.READ_NAMED_ATTRS,
            AclEntryPermission.WRITE_NAMED_ATTRS,
            AclEntryPermission.DELETE,
            AclEntryPermission.READ_ACL,
            AclEntryPermission.WRITE_ACL,
            AclEntryPermission.SYNCHRONIZE,
        )
        val entry = AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(owner)
            .setPermissions(permissions)
            .build()
        acl.acl = listOf(entry)
    }
}

/** Writes [content] to a unique temp file in the target directory, syncs it and atomically moves it into place. */
internal fun writeTextFileAtomically(target: Path, content: String, restrictToOwner: Boolean = false) {
    val absolute = target.toAbsolutePath()
    val parent = absolute.parent ?: error("Не найден каталог для $target")
    Files.createDirectories(parent)
    val temp = Files.createTempFile(parent, ".${absolute.fileName}.", ".tmp")
    try {
        if (restrictToOwner) restrictFileToOwner(temp)
        FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
            val buffer = ByteBuffer.wrap(content.toByteArray(Charsets.UTF_8))
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        try {
            Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING)
        }
        if (restrictToOwner) restrictFileToOwner(absolute)
    } finally {
        runCatching { Files.deleteIfExists(temp) }
    }
}

internal fun deleteQuietly(path: Path) {
    runCatching { Files.deleteIfExists(path) }
}
