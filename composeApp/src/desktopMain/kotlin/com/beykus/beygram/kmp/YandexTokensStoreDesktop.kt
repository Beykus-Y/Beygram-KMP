package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.YandexTokens
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties

internal class DesktopYandexTokensStore(private val path: Path) : YandexTokensStore {
    @Synchronized
    override fun read(): YandexTokens? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val props = Properties()
        runCatching { Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { props.load(it) } }
            .onFailure { return null }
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
            val temp = Files.createTempFile(parent, ".yandex-tokens-", ".tmp")
            try {
                temp.toFile().apply {
                    setReadable(false, false)
                    setReadable(true, true)
                    setWritable(false, false)
                    setWritable(true, true)
                }
                Files.newOutputStream(temp).use { props.store(it, null) }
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
