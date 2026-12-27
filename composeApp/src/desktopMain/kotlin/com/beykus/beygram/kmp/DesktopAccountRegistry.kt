package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.accounts.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/**
 * Metadata-only migration: the existing legacy database directory and its sibling
 * Ghost Mode config remain exactly where WindowsSession found them. Each new slot
 * gets its own parent directory and TDLib subtree; no DB copying or deletion.
 * The caller holds the existing WindowsSession process lease for this root.
 */
internal class DesktopAccountRegistry(private val legacy: Path) : SerialAccountStorage {
    private val parent = legacy.toAbsolutePath().normalize().parent
    private val root = parent.resolve(ROOT)
    private val record = root.resolve(RECORD)
    private val ownerOnly = PosixFilePermissions.fromString("rwx------")

    private fun safeDirectory(path: Path, realParent: Path, create: Boolean) {
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            if (!create) return
            if (Files.getFileStore(path.parent).supportsFileAttributeView("posix"))
                Files.createDirectory(path, PosixFilePermissions.asFileAttribute(ownerOnly))
            else Files.createDirectory(path)
        }
        require(Files.isDirectory(path, NOFOLLOW_LINKS) && !Files.isSymbolicLink(path) &&
            path.toRealPath() == realParent.resolve(path.fileName)) { "Account directory alias refused" }
    }
    private fun checkRoot() {
        require(Files.isDirectory(legacy, NOFOLLOW_LINKS) && !Files.isSymbolicLink(legacy) &&
            legacy.toRealPath() == parent.toRealPath().resolve(legacy.fileName))
        safeDirectory(root, parent.toRealPath(), create = true)
        require(Files.notExists(record, NOFOLLOW_LINKS) || Files.isRegularFile(record, NOFOLLOW_LINKS))
    }

    /** Reject a corrupt committed registry; never silently replace it with a single-slot default. */
    override fun load(): AccountRegistry {
        checkRoot()
        if (Files.notExists(record, NOFOLLOW_LINKS)) {
            // Do not silently drop preexisting secondary data if committed metadata is missing.
            require(Files.newDirectoryStream(root).use { entries ->
                entries.none { child -> !child.fileName.toString().startsWith(".accounts-") ||
                    !Files.isRegularFile(child, NOFOLLOW_LINKS) }
            }) { "Account metadata missing beside existing account data" }
            return AccountRegistry.initial().also(::save)
        }
        val bytes = Files.newInputStream(record, READ, NOFOLLOW_LINKS).use { it.readNBytes(2049) }
        require(bytes.size <= 2048)
        return AccountRegistry.decode(bytes.decodeToString(throwOnInvalidSequence = true)).also { state ->
            state.slots.forEach { directory(it, create = false) }
        }
    }

    override fun save(state: AccountRegistry) {
        checkRoot()
        state.slots.forEach { directory(it, create = false) }
        val posix = Files.getFileStore(root).supportsFileAttributeView("posix")
        val temp = if (posix) Files.createTempFile(root, ".accounts-", ".tmp",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            else Files.createTempFile(root, ".accounts-", ".tmp")
        try {
            FileChannel.open(temp, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(state.encode().encodeToByteArray())
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            // Fail closed on a filesystem without atomic rename; never truncate live metadata.
            Files.move(temp, record, ATOMIC_MOVE, REPLACE_EXISTING)
            if (posix) FileChannel.open(root, READ).use { it.force(true) }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun allocate(state: AccountRegistry): String {
        require(state.slots.size < MAX_ACCOUNT_SLOTS)
        checkRoot()
        repeat(32) {
            val id = "a-" + UUID.randomUUID().toString()
            if (id !in state.slots && Files.notExists(root.resolve(id), NOFOLLOW_LINKS)) return id
        }
        error("Unable to allocate an unambiguous account directory")
    }

    override fun databaseDirectory(id: String): String = directory(id).toString()

    fun directory(id: String, create: Boolean = true): Path {
        checkRoot()
        if (id == LEGACY_ACCOUNT_ID) return legacy
        require(validSecondaryAccountId(id))
        val slot = root.resolve(id)
        safeDirectory(slot, root.toRealPath(), create)
        val db = slot.resolve("tdlib")
        if (Files.exists(slot, NOFOLLOW_LINKS))
            safeDirectory(db, slot.toRealPath(), create)
        return db
    }

    companion object {
        private const val ROOT = "tdlib-accounts"
        private const val RECORD = ".registry-v1"
        // A metadata-only installation still pins its original location even if
        // the legacy session was later logged out. Treat inaccessible as present.
        fun hasMetadata(legacy: Path): Boolean = !Files.notExists(
            legacy.toAbsolutePath().normalize().parent.resolve(ROOT), NOFOLLOW_LINKS)
    }
}
