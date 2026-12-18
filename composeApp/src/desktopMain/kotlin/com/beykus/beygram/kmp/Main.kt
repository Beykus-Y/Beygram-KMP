package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.prefs.Preferences
import com.beykus.beygram.kmp.ui.AppearanceStore

fun main(args: Array<String>) {
    val report = args.firstOrNull { it.startsWith("--smoke-report=") }?.substringAfter('=')
    val smoke = "--smoke" in args
    require(report == null || smoke)
    var verifiedVersion: String? = null
    val dir = if (smoke) Files.createTempDirectory("beygram-kmp-smoke") else
        Path.of(System.getProperty("user.home"), ".beygram-kmp", "tdlib")
    val gateway = TdGateway(dir.toString())
    val appearance = if (smoke) null else DesktopAppearance
    try {
        application(exitProcessOnExit = false) {
            Window(title = "BeyGram KMP", onCloseRequest = ::exitApplication) {
                App(gateway, if (smoke) null else DesktopDocuments, appearance)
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

private object DesktopAppearance : AppearanceStore {
    private val preferences by lazy { Preferences.userRoot().node("/com/beykus/beygram-kmp/appearance") }
    override fun read(): String? = preferences.get("workspace", null)
    override fun write(record: String) { preferences.put("workspace", record); preferences.flush() }
}
