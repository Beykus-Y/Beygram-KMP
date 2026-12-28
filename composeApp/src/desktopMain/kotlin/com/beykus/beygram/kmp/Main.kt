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
    val token = args.singleOrNull { it.startsWith("--ota-smoke-token=") }?.substringAfter('=')
    require(report == null || smoke)
    require(token == null || (smoke && report != null && token.matches(Regex("[0-9a-f]{32}"))))
    val dir = if (smoke) Files.createTempDirectory("beygram-kmp-smoke") else
        try { WindowsSession.resolveDefault() } catch (e: Exception) {
            javax.swing.JOptionPane.showMessageDialog(null, e.message ?: "Не удалось безопасно открыть папку TDLib.", "BeyGram KMP", javax.swing.JOptionPane.ERROR_MESSAGE)
            return
        }
    val lease = if (smoke) null else try { WindowsSession.lock(dir) } catch (e: Exception) {
        javax.swing.JOptionPane.showMessageDialog(null, "Сессия уже используется или недоступна. Данные не изменены.", "BeyGram KMP", javax.swing.JOptionPane.ERROR_MESSAGE)
        return
    }
    try { runBeyGramWindow(dir,smoke,report,token) }
    finally { lease?.close(); if (smoke) dir.toFile().deleteRecursively() }
}

private fun runBeyGramWindow(dir:Path,smoke:Boolean,report:String?,token:String?) {
    var verifiedVersion: String? = null
    // Smoke remains on the original disposable single-client path.
    val smokeGateway = if (smoke) TdGateway(dir.toString()) else null
    val accounts = if (smoke) null else try {
        SerialAccountManager(DesktopAccountRegistry(dir))
    } catch (_: Exception) {
        javax.swing.JOptionPane.showMessageDialog(null,
            "Не удалось безопасно открыть список аккаунтов. Существующие данные не изменены.",
            "BeyGram KMP", javax.swing.JOptionPane.ERROR_MESSAGE)
        return
    }
    val appearance = if (smoke) null else DesktopAppearance(dir.resolveSibling("appearance.txt"))
    try {
        application(exitProcessOnExit = false) {
            Window(title = "BeyGram KMP", onCloseRequest = ::exitApplication) {
                val shellScope = rememberCoroutineScope()
                var lightChrome by remember { mutableStateOf(false) }
                LaunchedEffect(lightChrome, window) { WindowsShell.decorate(window, lightChrome) }
                CompositionLocalProvider(AllowEmbeddedTelegramIdentity provides !smoke) {
                    val accountContent: @Composable (TdGateway) -> Unit = { gateway ->
                        val documents = if (smoke) null else remember(gateway) {
                            DesktopDocuments(DesktopAttachmentOutbox(Path.of(gateway.attachmentDatabaseDirectory).toAbsolutePath().normalize().parent)) { window }
                        }
                        LaunchedEffect(gateway, documents) {
                            try { documents?.restore(gateway) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* Fail closed; do not prune unavailable or aliased outbox. */ }
                        }
                        App(
                            gateway = gateway,
                            desktopWorkspace = true,
                            documentChooser = documents,
                            appearanceStore = appearance,
                            onLightChrome = { light, _ -> lightChrome = light },
                            enableNotifications = !smoke,
                            onOpenWindow = {
                                window.isVisible = true
                                window.toFront()
                                window.requestFocus()
                            },
                            onExitApplication = ::exitApplication,
                            onCheckUpdates = if (smoke) null else ({ WindowsShell.checkForUpdates(window, shellScope, ::exitApplication) }),
                        )
                    }
                    if (accounts != null) DesktopAccountWorkspace(accounts, lightChrome, accountContent)
                    else accountContent(checkNotNull(smokeGateway))
                }
                if (smoke) LaunchedEffect(Unit) {
                    val version = withTimeout(30_000) { checkNotNull(smokeGateway).start() }
                    check(version == "1.8.71") { "Unexpected TDLib version" }
                    withTimeout(30_000) { while (!window.isShowing) delay(50) }
                    verifiedVersion = version
                    println("BeyGram window visible; native TDLib version=" + version)
                    exitApplication()
                }
            }
        }
    } finally {
        // Shutdown must never throw TimeoutCancellationException out of finally.
        runCatching {
            runBlocking { withTimeout(15_000) {
                if (accounts != null) accounts.shutdown() else smokeGateway?.shutdown()
            } }
        }
        // The desktop mihomo process must not outlive the window, even if TDLib shutdown times out.
        runCatching { com.beykus.beygram.kmp.proxy.mihomo.DesktopMihomoRuntime.shutdown() }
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
