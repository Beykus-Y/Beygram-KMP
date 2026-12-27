package com.beykus.beygram.kmp.accounts

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.beykus.beygram.kmp.SerialAccountStorage
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Metadata-only Android slot registry. The original noBackupFilesDir/tdlib-kmp
 * remains the primary database. The secondary slot's TDLib directory and its
 * sibling data are independent. Never move, copy, or delete a native database.
 * API 24 compatible: no java.nio.file requirement.
 */
internal class AndroidAccountRegistry(private val home: File) : SerialAccountStorage {
    private val legacy = File(home, "tdlib-kmp")
    private val root = File(home, "tdlib-accounts")
    private val record = File(root, ".registry-v1")
    // Outside the registry directory: loss of that directory cannot masquerade
    // as a previous single-account installation after a successful initialization.
    private val established = File(home,".account-registry-established-v1")

    private fun stat(file: File) = try { Os.lstat(file.path) }
        catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) null else throw e
        }

    private fun safeDirectory(file: File, parent: File, create: Boolean) {
        if (stat(file) == null) {
            check(create) { "Registered account directory missing" }
            check(file.mkdir()) { "Account directory unavailable" }
        }
        val mode = checkNotNull(stat(file)).st_mode
        require(OsConstants.S_ISDIR(mode) && !OsConstants.S_ISLNK(mode) &&
            file.canonicalFile == File(parent.canonicalFile,file.name)) { "Account directory alias refused" }
    }

    private fun checkRoot() {
        require(home.isDirectory && home.canonicalFile == home.absoluteFile &&
            OsConstants.S_ISDIR(checkNotNull(stat(home)).st_mode)) { "Account root unavailable" }
        if (stat(established) != null) {
            requireMarker()
            require(stat(root) != null && stat(record) != null) { "Established account registry missing" }
        }
        // An existing registry root cannot silently acquire a new empty primary DB.
        if (stat(root) != null && stat(legacy) == null) error("Legacy account directory missing")
        safeDirectory(legacy,home,create = true)
        safeDirectory(root,home,create = true)
        stat(record)?.let { require(OsConstants.S_ISREG(it.st_mode) && !OsConstants.S_ISLNK(it.st_mode)) }
    }

    private fun readCommitted(): AccountRegistry {
        val bytes = record.inputStream().use { input ->
            val buffer = ByteArray(2049)
            var used = 0
            while (used < buffer.size) {
                val count = input.read(buffer,used,buffer.size-used)
                if (count < 0) break
                used += count
            }
            require(used <= 2048)
            buffer.copyOf(used)
        }
        // Every registered path must already exist. Missing native data is not
        // a new login. No directory creation can repair an established record.
        return AccountRegistry.decode(bytes.decodeToString(throwOnInvalidSequence = true)).also { state ->
            state.slots.forEach { directory(it) }
        }
    }

    private fun requireUninitializedRoot() {
        val children = checkNotNull(root.listFiles())
        require(children.all { child ->
            child.name.startsWith(".accounts-") && stat(child)?.let { OsConstants.S_ISREG(it.st_mode) } == true
        }) { "Account metadata missing beside existing account data" }
    }

    override fun load(): AccountRegistry {
        checkRoot()
        if (stat(record) == null) {
            requireUninitializedRoot()
            return AccountRegistry.initial().also(::save)
        }
        return readCommitted().also { ensureMarker() }
    }

    private fun requireMarker() {
        val mode = checkNotNull(stat(established)).st_mode
        require(OsConstants.S_ISREG(mode) && !OsConstants.S_ISLNK(mode) && established.length() == 3L &&
            established.readText() == "v1\n") { "Account registry marker invalid" }
    }

    private fun ensureMarker() {
        if (stat(established) != null) { requireMarker(); return }
        val temp = File.createTempFile(".account-marker-", ".tmp",home)
        try {
            FileOutputStream(temp).use { output -> output.write("v1\n".encodeToByteArray()); output.fd.sync() }
            Os.rename(temp.path,established.path)
            syncDirectory(home)
        } finally { if (stat(temp) != null) temp.delete() }
    }

    private fun syncDirectory(dir: File) {
        // Android's public API exposes O_NOFOLLOW but not O_DIRECTORY.
        // Match the opened descriptor to the checked directory before syncing;
        // never fsync a symlink target or a path replaced with another inode.
        val expected = checkNotNull(stat(dir))
        require(OsConstants.S_ISDIR(expected.st_mode) && dir.canonicalFile == dir.absoluteFile)
        val fd = Os.open(dir.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK,0)
        try {
            val actual = Os.fstat(fd)
            require(OsConstants.S_ISDIR(actual.st_mode) && actual.st_dev == expected.st_dev &&
                actual.st_ino == expected.st_ino) { "Account directory changed before sync" }
            Os.fsync(fd)
            val current = checkNotNull(stat(dir))
            require(OsConstants.S_ISDIR(current.st_mode) && current.st_dev == actual.st_dev &&
                current.st_ino == actual.st_ino && dir.canonicalFile == dir.absoluteFile) {
                "Account directory changed during sync"
            }
        } finally { Os.close(fd) }
    }

    override fun save(state: AccountRegistry) {
        checkRoot()
        val previous = if (stat(record) != null) readCommitted() else {
            requireUninitializedRoot()
            require(state == AccountRegistry.initial()) { "Cannot initialize secondary slots without a committed registry" }
            AccountRegistry.initial()
        }
        // Allocate only a genuinely new opaque slot; precreate and sync both
        // directories BEFORE the durable record can name it. A failure leaves
        // an unregistered orphan intact, never a referenced empty replacement.
        for (id in state.slots) {
            if (id !in previous.slots) {
                require(validSecondaryAccountId(id))
                val slot = File(root,id)
                require(stat(slot) == null) { "Unregistered account directory already exists" }
                safeDirectory(slot,root,create = true)
                safeDirectory(File(slot,"tdlib"),slot,create = true)
                syncDirectory(slot)
                syncDirectory(root)
            }
            directory(id)
        }
        // First-run home entries must be durable before committing the record.
        syncDirectory(home)
        val temp = File.createTempFile(".accounts-", ".tmp", root)
        try {
            FileOutputStream(temp).use { output ->
                output.write(state.encode().encodeToByteArray())
                output.fd.sync()
            }
            // Same-directory POSIX rename is atomic. Never truncate committed metadata.
            Os.rename(temp.path,record.path)
            syncDirectory(root)
            ensureMarker()
        } finally { if (stat(temp) != null) temp.delete() }
    }

    override fun allocate(state: AccountRegistry): String {
        require(state.slots.size < MAX_ACCOUNT_SLOTS)
        checkRoot()
        repeat(32) {
            val id = "a-" + UUID.randomUUID().toString()
            if (id !in state.slots && stat(File(root,id)) == null) return id
        }
        error("Unable to allocate an unambiguous account directory")
    }

    override fun databaseDirectory(id: String): String = directory(id).absolutePath

    fun directory(id: String): File {
        checkRoot()
        if (id == LEGACY_ACCOUNT_ID) return legacy
        require(validSecondaryAccountId(id))
        val slot = File(root,id)
        safeDirectory(slot,root,create = false)
        val db = File(slot,"tdlib")
        safeDirectory(db,slot,create = false)
        return db
    }

    /** Existing KMP sibling settings/outbox paths for primary; secondary owns its sibling root. */
    fun accountHome(id: String): File = checkNotNull(directory(id).parentFile)
}
