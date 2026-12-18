package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    val smoke = "--smoke" in args
    val dir = if (smoke) Files.createTempDirectory("beygram-kmp-smoke") else
        Path.of(System.getProperty("user.home"), ".beygram-kmp", "tdlib")
    val gateway = TdGateway(dir.toString())
    try {
        application {
            Window(title = "BeyGram KMP", onCloseRequest = ::exitApplication) {
                App(gateway)
                if (smoke) LaunchedEffect(Unit) {
                    val version = withTimeout(30_000) { gateway.start() }
                    check(version == "1.8.71") { "Unexpected TDLib version" }
                    withTimeout(30_000) { while (!window.isShowing) delay(50) }
                    println("BeyGram window visible; native TDLib version=" + version)
                    exitApplication()
                }
            }
        }
    } finally { runBlocking { withTimeout(15_000) { gateway.shutdown() } } }
}
