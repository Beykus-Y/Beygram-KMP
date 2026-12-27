package com.beykus.beygram.kmp

import java.io.Closeable
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*

internal object WindowsSession {
    private const val LEASE = ".beygram-instance.lock"
    fun resolveDefault():Path {
        val windows=System.getProperty("os.name").startsWith("Windows",true)
        val home=Path.of(System.getProperty("user.home"))
        val roaming=System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        val chosen=resolve(windows,home,roaming)
        if(windows) System.getProperty("jpackage.app-path")?.let { exe ->
            val launcher=Path.of(exe).toAbsolutePath().normalize()
            // Never open/create a real profile inside a portable image, even with custom/redirected APPDATA.
            if(launcher.fileName.toString().equals("BeyGram-KMP.exe",true))
                PortableUpdates.requireDisjointSessions(launcher.parent,home,roaming?.takeIf { it.isAbsolute } ?: home)
        }
        return chosen
    }

    fun resolve(windows: Boolean, home: Path, roaming: Path?): Path {
        require(home.isAbsolute)
        val legacy = home.resolve(".beygram-kmp/tdlib").normalize()
        if (!windows) return legacy
        val oldData = populated(legacy) || DesktopAccountRegistry.hasMetadata(legacy)
        if (roaming == null || !roaming.isAbsolute) {
            check(oldData) { "APPDATA is unavailable. No new Telegram session was created." }
            return legacy
        }
        val fresh = roaming.resolve("BeyGram-KMP/tdlib").normalize()
        val newData = populated(fresh) || DesktopAccountRegistry.hasMetadata(fresh)
        if (fresh == legacy || (newData && oldData && Files.isSameFile(fresh, legacy))) return fresh
        check(!oldData || !newData) {
            "Both the legacy and the AppData TDLib folders contain data. Neither was modified. Close BeyGram and back up both before choosing a session."
        }
        return if (oldData) legacy else fresh
    }
    private fun populated(p: Path): Boolean {
        if (Files.notExists(p, NOFOLLOW_LINKS)) return false
        check(Files.isDirectory(p, NOFOLLOW_LINKS) && Files.isReadable(p)) { "TDLib folder is inaccessible or redirected. No new session was created." }
        return Files.newDirectoryStream(p).use { entries -> entries.any { it.fileName.toString() != LEASE } }
    }
    fun lock(dir: Path): Closeable {
        Files.createDirectories(dir)
        val channel = FileChannel.open(dir.resolve(LEASE), CREATE, WRITE, NOFOLLOW_LINKS)
        try {
            check(channel.tryLock() != null) { "Another instance is using this session." }
            return channel
        } catch (t: Throwable) { channel.close(); throw t }
    }
}
