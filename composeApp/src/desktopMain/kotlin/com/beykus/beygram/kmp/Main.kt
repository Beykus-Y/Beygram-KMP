package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption
import com.beykus.beygram.kmp.ui.AppearanceStore

fun main(args: Array<String>) {
    val report = args.firstOrNull { it.startsWith("--smoke-report=") }?.substringAfter('=')
    val smoke = "--smoke" in args
    require(report == null || smoke)
    var verifiedVersion: String? = null
    val dir = if (smoke) Files.createTempDirectory("beygram-kmp-smoke") else
        Path.of(System.getProperty("user.home"), ".beygram-kmp", "tdlib")
    val gateway = TdGateway(dir.toString())
    val appearance = if (smoke) null else DesktopAppearance(dir.resolveSibling("appearance.txt"))
    try {
        application(exitProcessOnExit = false) {
            Window(title = "BeyGram KMP", onCloseRequest = ::exitApplication) {
                CompositionLocalProvider(AllowEmbeddedTelegramIdentity provides !smoke) {
                    App(gateway, if (smoke) null else DesktopDocuments, appearance)
                }
                if (smoke) LaunchedEffect(Unit) {
                    val version = withTimeout(30_000) { gateway.start() }
                    check(version == "1.8.71") { "Unexpected TDLib version" }
                    withTimeout(30_000) { while (!window.isShowing) delay(50) }
                    verifiedVersion = version
                    println("BeyGram window visible; native TDLib version=" + version)
                    exitApplication()
                }
            }
        }
    } finally {
        try { runBlocking { withTimeout(15_000) { gateway.shutdown() } } }
        finally { if (smoke) dir.toFile().deleteRecursively() }
    }
    if (report != null) Files.writeString(Path.of(report), "window-visible; TDLib=" + checkNotNull(verifiedVersion))
}

internal class DesktopAppearance(private val path: Path) : AppearanceStore {
    override fun read(): String? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        val bytes = try { Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(65) } }
            catch (_: NoSuchFileException) { return null }
        return bytes.takeIf { it.size <= 64 }?.decodeToString(throwOnInvalidSequence = true)
    }
    override fun write(record: String) {
        require(record.length <= 64)
        val parent = path.toAbsolutePath().parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".appearance-", ".tmp")
        try {
            Files.writeString(temp, record)
            try { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }
}
