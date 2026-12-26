package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.YandexTokens
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.Properties

/** JNA binding for Windows DPAPI (CryptProtectData / CryptUnprotectData) and LocalFree. */
@Structure.FieldOrder("cbData", "pbData")
internal open class DpapiBlob() : Structure() {
    @JvmField var cbData: Int = 0
    @JvmField var pbData: Pointer? = null
    private var backing: Memory? = null

    constructor(data: ByteArray) : this() {
        val memory = Memory(data.size.toLong().coerceAtLeast(1L))
        memory.write(0, data, 0, data.size)
        backing = memory
        cbData = data.size
        pbData = memory
        write()
    }

    fun bytes(): ByteArray {
        read()
        val ptr = pbData ?: return ByteArray(0)
        return ptr.getByteArray(0, cbData)
    }
}

internal interface DpapiCrypt32 : StdCallLibrary {
    fun CryptProtectData(
        pDataIn: DpapiBlob,
        szDataDescr: WString?,
        pOptionalEntropy: Pointer?,
        pvReserved: Pointer?,
        pPromptStruct: Pointer?,
        dwFlags: Int,
        pDataOut: DpapiBlob,
    ): Boolean

    fun CryptUnprotectData(
        pDataIn: DpapiBlob,
        ppszDataDescr: PointerByReference?,
        pOptionalEntropy: Pointer?,
        pvReserved: Pointer?,
        pPromptStruct: Pointer?,
        dwFlags: Int,
        pDataOut: DpapiBlob,
    ): Boolean
}

/** LocalFree lives in kernel32, not crypt32. */
internal interface DpapiKernel32 : StdCallLibrary {
    fun LocalFree(hMem: Pointer?): Pointer?
}

/** Small DPAPI wrapper used by the desktop store and its unit test. */
internal object DesktopDpapi {
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
    private val api: DpapiCrypt32? by lazy {
        if (!isWindows) null else runCatching { Native.load("crypt32", DpapiCrypt32::class.java) }.getOrNull()
    }
    private val kernel32: DpapiKernel32? by lazy {
        if (!isWindows) null else runCatching { Native.load("kernel32", DpapiKernel32::class.java) }.getOrNull()
    }

    fun protect(plain: ByteArray): ByteArray? {
        val crypt = api ?: return null
        if (plain.isEmpty()) return null
        return runCatching {
            val input = DpapiBlob(plain)
            val output = DpapiBlob()
            if (!crypt.CryptProtectData(input, null, null, null, null, 0x01 /* CRYPTPROTECT_UI_FORBIDDEN */, output)) return null
            try {
                output.bytes()
            } finally {
                output.read()
                kernel32?.LocalFree(output.pbData)
            }
        }.getOrNull()
    }

    fun unprotect(cipher: ByteArray): ByteArray? {
        val crypt = api ?: return null
        if (cipher.isEmpty()) return null
        return runCatching {
            val input = DpapiBlob(cipher)
            val output = DpapiBlob()
            val descr = PointerByReference()
            if (!crypt.CryptUnprotectData(input, descr, null, null, null, 0x01, output)) return null
            try {
                descr.value?.let { p -> kernel32?.LocalFree(p) }
                output.bytes()
            } finally {
                output.read()
                kernel32?.LocalFree(output.pbData)
            }
        }.getOrNull()
    }
}

/**
 * Desktop token storage: Windows DPAPI (per-user); POSIX uses AES-GCM with a random
 * owner-only local key. The POSIX fallback protects the token file alone, not against a
 * process running as the same user or a compromise of both the key and token files.
 * Never write plaintext if encryption or permission checks fail. Legacy plaintext files
 * are accepted for migration on next successful write. Nothing here logs token material.
 */
internal class DesktopYandexTokensStore(private val path: Path) : YandexTokensStore {
    @Synchronized
    override fun read(): YandexTokens? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val raw = runCatching {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_STORE_BYTES + 1) }
        }.getOrNull() ?: return null
        if (raw.size > MAX_STORE_BYTES) return null
        val plain = when {
            raw.startsWith(DPAPI_MAGIC) -> DesktopDpapi.unprotect(raw.copyOfRange(DPAPI_MAGIC.size, raw.size)) ?: return null
            raw.startsWith(POSIX_MAGIC) -> PosixTokenCipher.decrypt(path, raw.copyOfRange(POSIX_MAGIC.size, raw.size)) ?: return null
            else -> null
        }
        if (plain != null) {
            val props = Properties()
            try {
                props.load(ByteArrayInputStream(plain))
                return parseProps(props)
            } catch (_: Exception) {
                return null
            } finally {
                plain.fill(0)
            }
        }
        // Legacy (pre-DPAPI) plaintext properties: allow reading, next write migrates.
        val props = Properties()
        runCatching { Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { props.load(it) } }
            .onFailure { return null }
        return parseProps(props)
    }

    private fun parseProps(props: Properties): YandexTokens? {
        val access = props.getProperty(KEY_ACCESS)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = props.getProperty(KEY_REFRESH)?.takeIf { it.isNotBlank() }
        val expiresAtMs = props.getProperty(KEY_EXPIRES_AT)?.toLongOrNull() ?: 0L
        return YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAtMs)
    }

    @Synchronized
    override fun write(tokens: YandexTokens?) {
        if (tokens == null || tokens.accessToken.isBlank()) {
            runCatching { Files.deleteIfExists(path) }
            return
        }
        runCatching {
            val parent = path.toAbsolutePath().parent
            Files.createDirectories(parent)
            if (Files.isSymbolicLink(path)) return@runCatching
            val props = Properties().apply {
                setProperty(KEY_ACCESS, tokens.accessToken)
                if (!tokens.refreshToken.isNullOrBlank()) setProperty(KEY_REFRESH, tokens.refreshToken)
                setProperty(KEY_EXPIRES_AT, tokens.expiresAtMs.toString())
            }
            val plainOut = ByteArrayOutputStream()
            props.store(plainOut, null)
            val plain = plainOut.toByteArray()
            if (plain.size > MAX_STORE_BYTES - 1024) { plain.fill(0); return@runCatching }
            val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
            val bytes = try {
                if (windows) {
                    DPAPI_MAGIC + (DesktopDpapi.protect(plain) ?: return@runCatching)
                } else {
                    POSIX_MAGIC + (PosixTokenCipher.encrypt(path, plain) ?: return@runCatching)
                }
            } finally {
                plain.fill(0)
            }
            val temp = if (windows) Files.createTempFile(parent, ".yandex-tokens-", ".tmp")
                else Files.createTempFile(parent, ".yandex-tokens-", ".tmp", PosixTokenCipher.privatePermissions)
            try {
                runCatching {
                    temp.toFile().apply {
                        setReadable(false, false)
                        setReadable(true, true)
                        setWritable(false, false)
                        setWritable(true, true)
                    }
                }
                Files.write(temp, bytes)
                try {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }

    private companion object {
        const val MAX_STORE_BYTES = 64 * 1024
        val DPAPI_MAGIC = "BGTOK2|".encodeToByteArray()
        val POSIX_MAGIC = "BGTOK3|".encodeToByteArray()
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES_AT = "expires_at_ms"
    }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

/** A bounded POSIX-only file key; no embedded key, no plaintext fallback. */
private object PosixTokenCipher {
    private val random = SecureRandom()
    private val permissions = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
    val privatePermissions = PosixFilePermissions.asFileAttribute(permissions)
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val aad = "BeyGram KMP Yandex token store BGTOK3".encodeToByteArray()

    private fun keyPath(path: Path) = path.resolveSibling(path.fileName.toString() + ".key")

    private fun readKey(path: Path): ByteArray? {
        val parent = path.toAbsolutePath().parent
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        if (Files.getOwner(path, LinkOption.NOFOLLOW_LINKS) != Files.getOwner(parent, LinkOption.NOFOLLOW_LINKS)) return null
        if (Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS) != permissions) return null
        return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            input.readNBytes(KEY_BYTES + 1).takeIf { it.size == KEY_BYTES }
        }
    }

    // Serialize creation inside this JVM. Publish a fully-written key with an atomic hard link
    // (CREATE_NEW semantics), so another instance never sees a partially-written key or replaces it.
    @Synchronized
    private fun key(path: Path, create: Boolean): ByteArray? {
        val target = keyPath(path)
        val parent = target.toAbsolutePath().parent
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return null
        val user = parent.fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))
        if (Files.getOwner(parent, LinkOption.NOFOLLOW_LINKS) != user) return null
        // Prevent another local user from swapping the file between permission check and open.
        val parentPermissions = Files.getPosixFilePermissions(parent, LinkOption.NOFOLLOW_LINKS)
        if (PosixFilePermission.GROUP_WRITE in parentPermissions || PosixFilePermission.OTHERS_WRITE in parentPermissions) return null
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return readKey(target)
        if (!create) return null
        val temp = Files.createTempFile(parent, ".yandex-key-", ".tmp", privatePermissions)
        val fresh = ByteArray(KEY_BYTES).also(random::nextBytes)
        try {
            Files.write(temp, fresh, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
            try {
                Files.createLink(target, temp)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                // Another store won creation; decrypt/overwrite only with its existing private key.
            }
            return readKey(target)
        } finally {
            fresh.fill(0)
            Files.deleteIfExists(temp)
        }
    }

    fun encrypt(path: Path, plain: ByteArray): ByteArray? = runCatching {
        val key = key(path, create = true) ?: return null
        try {
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            nonce + cipher.doFinal(plain)
        } finally {
            key.fill(0)
        }
    }.getOrNull()

    fun decrypt(path: Path, payload: ByteArray): ByteArray? = runCatching {
        if (payload.size < NONCE_BYTES + TAG_BITS / 8) return null
        val key = key(path, create = false) ?: return null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, payload, 0, NONCE_BYTES))
            cipher.updateAAD(aad)
            cipher.doFinal(payload, NONCE_BYTES, payload.size - NONCE_BYTES)
        } finally {
            key.fill(0)
        }
    }.getOrNull()
}

private fun defaultYandexTokensPath(): Path {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    val base = if (appData != null) Path.of(appData, "BeyGram-KMP")
    else Path.of(System.getProperty("user.home"), ".beygram-kmp")
    return base.resolve("yandex-tokens.properties")
}

@Composable
internal actual fun rememberPlatformYandexTokensStore(): YandexTokensStore =
    remember { DesktopYandexTokensStore(defaultYandexTokensPath()) }
