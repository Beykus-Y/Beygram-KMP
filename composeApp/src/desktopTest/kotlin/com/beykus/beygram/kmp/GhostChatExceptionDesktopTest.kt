package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeConfigCodec
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class GhostChatExceptionDesktopTest {
    @Test fun wideChatEditSettingsFilterResetAndPersistExactOwner() = runDesktopComposeUiTest(1280, 800) {
        val temp = Files.createTempDirectory("beygram-ghost-exception-").toFile()
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42L] = "Ghost fixture"
        }
        val store = temp.resolve("ghost-mode.conf")
        // Actual old file without an owner: restore Block, never promote Allow.
        store.writeText(GhostModeConfigCodec.encode(GhostModeConfig.Normal.copy(chats = mapOf(
            42L to GhostChatException.Block, 987654L to GhostChatException.Block, 123456L to GhostChatException.Allow,
        ))))
        val gateway = TdGateway(temp.resolve("db").absolutePath, native)
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val privacyRpcs = listOf("viewMessages", "sendChatAction", "openMessageContent", "setOption")
        fun signals() = privacyRpcs.map { native.requestsOf(it).size }

        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                gateway.verifiedDocumentOwner.value == 99L && exists("chatListRow-42")
            }
            onNodeWithTag("chatListRow-42").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatGhostSettings") }
            val before = signals()
            onNodeWithTag("chatGhostSettings").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodes(hasTestTag("ghostException-Block") and isEnabled()).fetchSemanticsNodes().size == 1
            }
            onNodeWithTag("ghostException-Block").assertIsSelected()
            onNodeWithTag("ghostException-Inherit").performScrollTo().assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) {
                val saved = runCatching { GhostModeConfigCodec.decode(store.readText()) }.getOrNull()
                saved != null && saved.chatExceptionOwner == 99L && saved.chats == mapOf(987654L to GhostChatException.Block)
            }
            onNodeWithTag("ghostException-Inherit").assertIsSelected()
            onNodeWithTag("ghostException-Block").performScrollTo().assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                val saved = runCatching { GhostModeConfigCodec.decode(store.readText()) }.getOrNull()
                saved?.chatExceptionsFor(99L)?.get(42L) == GhostChatException.Block
            }
            onNodeWithTag("ghostException-Block").assertIsSelected()
            val stored = GhostModeConfigCodec.decode(store.readText())
            assertEquals(GhostModeConfig.Normal, stored.copy(chats = emptyMap(), chatExceptionOwner = null))
            assertTrue(stored.chatExceptionsFor(100L).isEmpty())
            onNodeWithTag("ghostExceptionClose").performClick()

            onNodeWithTag("settingsNavButton").performClick()
            onNodeWithTag("settingsGhostExceptions").performScrollTo().assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("settingsGhostExceptionsPage") }
            onNodeWithTag("ghostExceptionRow-42").assertIsDisplayed()
            onNodeWithTag("ghostExceptionRow-987654").assertDoesNotExist()
            onNodeWithTag("ghostExceptionRow-123456").assertDoesNotExist()
            onNodeWithTag("ghostExceptionsFilter-Allowed").performClick()
            onNodeWithTag("ghostExceptionRow-42").assertDoesNotExist()
            onNodeWithTag("ghostExceptionsFilter-Blocked").performClick()
            onNodeWithTag("ghostExceptionRow-42").assertIsDisplayed()
            onNodeWithTag("ghostExceptionsQuery").performTextInput("not a match")
            onNodeWithTag("ghostExceptionRow-42").assertDoesNotExist()
            onNodeWithTag("ghostExceptionsQuery").performTextClearance()
            onNodeWithTag("ghostExceptionRow-42").assertIsDisplayed().performClick()
            onNodeWithTag("ghostException-Block").assertIsSelected()
            onNodeWithTag("ghostExceptionClose").performClick()

            // The first click must not change policy; the confirmation performs the scoped reset.
            onNodeWithTag("ghostExceptionsReset").performScrollTo().performClick()
            assertEquals(GhostChatException.Block, gateway.ghost.config.chatExceptionsFor(99L)[42L])
            onNodeWithTag("ghostExceptionsConfirmReset").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                runCatching { GhostModeConfigCodec.decode(store.readText()) }.getOrNull() == GhostModeConfig.Normal
            }
            onNodeWithTag("ghostExceptionRow-42").assertDoesNotExist()
            assertEquals(before, signals())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); temp.deleteRecursively() }
            }
        }
    }

    @Test fun openResetConfirmationIsRetiredOnReadyHoldAndAccountReplacement() = runDesktopComposeUiTest(480, 640) {
        val temp = Files.createTempDirectory("beygram-ghost-reset-hold-").toFile()
        val native = EngineTdFixture(autoReadyOnStart = true)
        val configured = GhostModeConfig.Normal.copy(chatExceptionOwner = 99L,
            chats = mapOf(42L to GhostChatException.Block))
        val gateway = TdGateway(temp.resolve("db").absolutePath, native, GhostModeController(configured))
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            runBlocking { withTimeout(8_000) {
                gateway.start()
                gateway.notificationOwner.first { it?.userId == 99L }
            } }
            setContent { if (mounted.value) BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                GhostExceptionsSettings(gateway, onBack = {})
            } }
            onNodeWithTag("ghostExceptionsReset").performScrollTo().performClick()
            onNodeWithTag("ghostExceptionsConfirmReset").assertIsDisplayed()
            native.deferNextGetMe = true
            native.selfUserId = 100L
            native.emitAuth("authorizationStateReady")
            waitUntil(timeoutMillis = 8_000) { native.deferredGetMe != null && !exists("ghostExceptionsConfirmReset") }
            onNodeWithTag("ghostExceptionRow-42").assertDoesNotExist()
            assertEquals(configured, gateway.ghost.config)
            native.answerDeferredGetMe()
            waitUntil(timeoutMillis = 8_000) { gateway.notificationOwner.value?.userId == 100L && exists("ghostExceptionsList") }
            onNodeWithTag("ghostExceptionsConfirmReset").assertDoesNotExist()
            onNodeWithTag("ghostExceptionsReset").assertDoesNotExist()
            assertEquals(configured, gateway.ghost.config)
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); temp.deleteRecursively() }
            }
        }
    }
}
