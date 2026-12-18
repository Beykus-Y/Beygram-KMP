package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

internal class DesktopProxySettingsStore(
    private val path: Path = Path.of(System.getProperty("user.home"), ".beygram-kmp", "proxy-settings.properties"),
) : ProxySettingsStore {
    private val properties: Properties = load()

    private fun load(): Properties {
        val props = Properties()
        runCatching {
            if (Files.isRegularFile(path)) Files.newInputStream(path).use { props.load(it) }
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
            Files.createDirectories(path.parent)
            val temp = path.resolveSibling(".proxy-settings.tmp")
            Files.newOutputStream(temp).use { properties.store(it, "BeyGram KMP proxy settings") }
            Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

@Composable
actual fun rememberPlatformProxySettingsStore(): ProxySettingsStore =
    remember { DesktopProxySettingsStore() }
