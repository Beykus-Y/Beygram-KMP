package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class BotCommandMenuAppTest {
    @Test fun compactBotCommandsEditOnlyOrdinaryDraft() = verify(430)
    @Test fun wideBotCommandsEditOnlyOrdinaryDraft() = verify(1280)

    private fun verify(width: Int) = runDesktopComposeUiTest(width, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 43L)
            chatTitles[42L] = "Native bot"
            chatTitles[43L] = "Other chat"
            botUsers.value = setOf(42L)
            failNextBotFullInfoCode = 503
            botFullInfo.value = mapOf(42L to botCommandFullInfo(
                Triple("help", "Find assistance", false), Triple("start", "Start bot", false),
                Triple("temp", "Ephemeral", true)))
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("Previous text"),
                43L to tdPlainDraftFixture("Other draft"))
        }
        val root = Files.createTempDirectory("bot-command-fixture").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun composerShows(text: String) = onAllNodes(hasTestTag("composerField") and isEnabled(),
            useUnmergedTree = true).fetchSemanticsNodes().any {
            it.config.getOrNull(SemanticsProperties.EditableText)?.text == text
        }
        fun botFullReads() = native.requestsOf("getUserFullInfo").count { it["user_id"]?.jsonPrimitive?.long == 42L }
        fun command(name: String) = onNodeWithTag("botCommand-$name", useUnmergedTree = true)
        fun capture() {
            val prefix = if (width < 600) "compact" else "wide"
            val path = File("build/reports/chat-media-frames/bot-command-$prefix.png")
            path.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onNodeWithTag("botCommandDialog", useUnmergedTree = true)
                .captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { path.writeBytes(it.bytes) }
            }
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.draftIdentityVerified.value && exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { composerShows("Previous text") && exists("botCommandsOpen") }
            assertEquals(2, botFullReads(), "One transient RPC retry")
            val readsBefore = native.requestsOf("viewMessages").size
            val downloadsBefore = native.requestsOf("downloadFile").size
            onNodeWithTag("botCommandsOpen").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") }
            command("start").assertIsDisplayed()
            command("temp").assertDoesNotExist()
            capture()
            val old = command("help").fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action
            onNodeWithTag("botCommandDismiss").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("botCommandDialog") }
            runOnIdle { assertFalse(old.invoke(), "Dismissed menu must never edit draft") }
            assertTrue(composerShows("Previous text"))
            onNodeWithTag("botCommandsOpen").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") }
            runOnIdle { assertFalse(old.invoke(), "Reopened menu is a different scope") }
            val oldRevision = command("start").fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action
            val refreshed = botCommandFullInfo(
                Triple("help", "Find assistance (updated)", false), Triple("status", "New status command", false))
            // Do not update the RPC fixture cache: an older positive response
            // must not erase the exact newer UpdateUserFullInfo receipt.
            native.emitBotFullInfo(42L, refreshed)
            waitUntil(timeoutMillis = 8_000) {
                !exists("botCommandDialog") && exists("botCommandsOpen") &&
                    botFullReads() == 3
            }
            runOnIdle { assertFalse(oldRevision.invoke(), "Changed command revision retires the old row") }
            assertTrue(composerShows("Previous text"))
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            onNodeWithTag("botCommandsOpen").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-status") }
            command("start").assertDoesNotExist()
            capture()
            onNodeWithTag("botCommandSearch").performTextReplacement("assistance")
            waitUntil(timeoutMillis = 8_000) { exists("botCommand-help") && !exists("botCommand-start") }
            val selected = command("help").fetchSemanticsNode().config[SemanticsActions.CustomActions].single().action
            command("help").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("botCommandDialog") && composerShows("/help ") }
            assertTrue(native.requestsOf("sendMessage").isEmpty(), "Command is draft-only")
            runOnIdle { assertFalse(selected.invoke()) }
            assertEquals(readsBefore, native.requestsOf("viewMessages").size)
            assertEquals(downloadsBefore, native.requestsOf("downloadFile").size)
            onNodeWithTag("composerSend").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { native.requestsOf("sendMessage").size == 1 }
            val send = native.requestsOf("sendMessage").single()
            assertEquals(42L, send.getValue("chat_id").jsonPrimitive.long)
            assertEquals("/help ", send.getValue("input_message_content").jsonObject
                .getValue("text").jsonObject.getValue("text").jsonPrimitive.content)
            if (width < 600) {
                onNodeWithTag("chatBackButton").performClick()
                waitUntil(timeoutMillis = 8_000) { exists("chatListRow-43") }
            }
            onNodeWithTag("chatListRow-43").performClick()
            waitUntil(timeoutMillis = 8_000) { composerShows("Other draft") && !exists("botCommandsOpen") }
            runOnIdle { assertFalse(selected.invoke(), "Previous bot cannot edit the other chat") }
            assertTrue(composerShows("Other draft"))
            assertEquals(1, native.requestsOf("sendMessage").size)
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
