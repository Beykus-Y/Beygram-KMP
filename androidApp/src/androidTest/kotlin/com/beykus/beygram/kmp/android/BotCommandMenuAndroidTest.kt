package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class BotCommandMenuAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactBotCommandsInsertWithoutSending(): Unit = with(compose) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.noBackupFilesDir, "bot-command-" + UUID.randomUUID()).apply { check(mkdir()) }.canonicalFile
        val native = AndroidAccountsNativeFixture().apply { botCommandFixture = true }
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun composerShows(text: String) = onAllNodes(hasTestTag("composerField") and isEnabled(),
            useUnmergedTree = true).fetchSemanticsNodes().any {
            it.config.getOrNull(SemanticsProperties.EditableText)?.text == text
        }
        fun command(name: String) = onNodeWithTag("botCommand-$name", useUnmergedTree = true)
        try {
            setContent { if (mounted) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            runBlocking {
                withTimeout(12_000) {
                    gateway.login.first { it == LoginStep.AppKeys }
                    gateway.configure(123, "offline-fixture-key")
                    gateway.login.first { it == LoginStep.Phone }
                    gateway.authenticate(LoginStep.Phone, "+10000000001")
                    gateway.login.first { it == LoginStep.Code }
                    gateway.authenticate(LoginStep.Code, "12345")
                    gateway.login.first { it == LoginStep.Ready }
                    gateway.verifiedDocumentOwner.first { it == 900001L }
                }
            }
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommandsOpen") && composerShows("") }
            onNodeWithTag("botCommandsOpen").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") }
            command("start").assertIsDisplayed()
            command("temp").assertDoesNotExist()
            val bitmap = onNodeWithTag("botCommandDialog", useUnmergedTree = true).captureToImage().asAndroidBitmap()
            try { File(context.filesDir, "bot-command-android.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            } } finally { bitmap.recycle() }
            val stale = command("help").fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action
            onNodeWithTag("botCommandDismiss").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("botCommandDialog") }
            runOnIdle { assertFalse(stale.invoke()) }
            assertTrue(composerShows(""))
            onNodeWithTag("botCommandsOpen").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") }
            onNodeWithTag("botCommandSearch").performTextReplacement("assistance")
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") && !exists("botCommand-start") }
            command("help").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("botCommandDialog") && composerShows("/help ") }
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            onNodeWithTag("composerSend").assertIsEnabled()
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
