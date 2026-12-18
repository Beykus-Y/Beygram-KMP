package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    val report = args.firstOrNull { it.startsWith("--smoke-report=") }?.substringAfter('=')
    val smoke = "--smoke" in args
    val token = args.singleOrNull { it.startsWith("--ota-smoke-token=") }?.substringAfter('=')
    require(report == null || smoke)
    require(token == null || (smoke && report != null && token.matches(Regex("[0-9a-f]{32}"))))
    val dir = if (smoke) Files.createTempDirectory("beygram-kmp-smoke") else
        try { WindowsSession.resolveDefault() } catch (e: Exception) {
            javax.swing.JOptionPane.showMessageDialog(null, e.message ?: "Cannot safely open the TDLib folder.", "BeyGram KMP", javax.swing.JOptionPane.ERROR_MESSAGE)
            return
        }
    val lease = if (smoke) null else try { WindowsSession.lock(dir) } catch (e: Exception) {
        javax.swing.JOptionPane.showMessageDialog(null, "The session is in use or inaccessible. No data was changed.", "BeyGram KMP", javax.swing.JOptionPane.ERROR_MESSAGE)
        return
    }
    try { runBeyGramWindow(dir,smoke,report,token) }
    finally { lease?.close(); if (smoke) dir.toFile().deleteRecursively() }
}

private fun runBeyGramWindow(dir:Path,smoke:Boolean,report:String?,token:String?) {
    var verifiedVersion: String? = null
    val gateway = TdGateway(dir.toString())
    try {
        application(exitProcessOnExit = false) {
            Window(title = "BeyGram KMP", onCloseRequest = ::exitApplication) {
                App(gateway, if (smoke) null else DesktopDocuments)
                if (smoke) LaunchedEffect(Unit) {
                    val version = withTimeout(30_000) { gateway.start() }
                    check(version == "1.8.71") { "Unexpected TDLib version" }
                    withTimeout(30_000) { while (!window.isShowing) delay(50) }
                    verifiedVersion = version
                    println("BeyGram window visible; native TDLib version=" + version)
                    exitApplication()
                }
                val shellScope = rememberCoroutineScope()
                DisposableEffect(window) {
                    WindowsShell.decorate(window)
                    val detach = if (smoke) ({}) else WindowsShell.addUpdateMenu(window, shellScope, ::exitApplication)
                    onDispose { detach() }
                }
            }
        }
    } finally {
        runBlocking { withTimeout(15_000) { gateway.shutdown() } }
    }
    if (report != null) {
        Files.writeString(Path.of(report), "window-visible; TDLib=" + checkNotNull(verifiedVersion))
        if (token != null) {
            // No tag argument, inferred metadata or dev fallback: this value comes from the actual jpackage launcher.
            val packageVersion = checkNotNull(System.getProperty("jpackage.app-version"))
            val proof = Path.of(report).resolveSibling("ota-" + token + ".version")
            Files.writeString(proof, token + "\n" + packageVersion + "\n", java.nio.file.StandardOpenOption.CREATE_NEW)
        }
    }
}
