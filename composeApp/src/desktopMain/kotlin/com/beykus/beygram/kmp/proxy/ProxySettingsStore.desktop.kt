package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Properties

internal class DesktopProxySettingsStore(
    private val path: Path = desktopProxyDataDir().resolve("proxy-settings.properties"),
) : ProxySettingsStore {
    private val properties: Properties = load()

    private fun load(): Properties {
        val props = Properties()
        runCatching {
            if (Files.isSymbolicLink(path)) return@runCatching
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { props.load(it) }
            }
        }
        return props
    }

    @Synchronized
    override fun read(key: String): String? = properties.getProperty(key)

    @Synchronized
    override fun write(key: String, value: String) {
        properties.setProperty(key, value)
        persist()
    }

    @Synchronized
    override fun remove(key: String) {
        properties.remove(key)
        persist()
    }

    private fun persist() {
        runCatching {
            val writer = StringWriter()
            properties.store(writer, "BeyGram KMP proxy settings")
            writeTextFileAtomically(path, writer.toString(), restrictToOwner = true)
        }
    }
}

@Composable
actual fun rememberPlatformProxySettingsStore(): ProxySettingsStore =
    remember { DesktopProxySettingsStore() }
