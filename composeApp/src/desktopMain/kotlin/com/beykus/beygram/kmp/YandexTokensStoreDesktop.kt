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
 * Desktop token storage: tokens are encrypted with Windows DPAPI (per-user) and written
 * atomically with owner-only permissions. Legacy plaintext properties files are still read once
 * for migration. Nothing here logs token material.
 */
internal class DesktopYandexTokensStore(private val path: Path) : YandexTokensStore {
    @Synchronized
    override fun read(): YandexTokens? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val raw = runCatching { Files.readAllBytes(path) }.getOrNull() ?: return null
        if (raw.size > MAGIC.size && raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            val payload = raw.copyOfRange(MAGIC.size, raw.size)
            val plain = DesktopDpapi.unprotect(payload) ?: return null
            val props = Properties()
            runCatching { props.load(ByteArrayInputStream(plain)) }.onFailure { return null }
            return parseProps(props)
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
            val props = Properties().apply {
                setProperty(KEY_ACCESS, tokens.accessToken)
                if (!tokens.refreshToken.isNullOrBlank()) setProperty(KEY_REFRESH, tokens.refreshToken)
                setProperty(KEY_EXPIRES_AT, tokens.expiresAtMs.toString())
            }
            val plainOut = ByteArrayOutputStream()
            props.store(plainOut, null)
            val plain = plainOut.toByteArray()
            val encrypted = DesktopDpapi.protect(plain)
            val bytes = if (encrypted != null) {
                MAGIC + encrypted
            } else {
                // Non-Windows or DPAPI unavailable: fall back to a plaintext properties file but
                // still atomic + owner-only (POSIX 0600).
                plain
            }
            val temp = Files.createTempFile(parent, ".yandex-tokens-", ".tmp")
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
        val MAGIC = "BGTOK2|".encodeToByteArray()
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES_AT = "expires_at_ms"
    }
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
