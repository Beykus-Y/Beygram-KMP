package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Compact chat overflow and real settings navigation, using synthetic offline TDLib JSON. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class GhostChatExceptionAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactChatSettingsSetsBlockAndSettingsInheritRemovesIt(): Unit = with(compose) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val root = File(instrument.targetContext.noBackupFilesDir, "ghost-chat-" + UUID.randomUUID())
            .apply { check(mkdir()) }.canonicalFile
        val native = AndroidAccountsNativeFixture()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:LiquidGlass"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val privacyRpcs = listOf("viewMessages", "sendChatAction", "openMessageContent", "setOption")
        fun signals() = privacyRpcs.map { native.requestsOf(it).size }

        try {
            setContent { if (mounted) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            runBlocking { withTimeout(12_000) {
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(123, "offline-fixture-key")
                gateway.login.first { it == LoginStep.Phone }
                gateway.authenticate(LoginStep.Phone, "+10000000001")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code, "12345")
                gateway.notificationOwner.first { it?.userId == 900001L }
            } }
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatHeaderOverflow") }
            val before = signals()
            onNodeWithTag("chatHeaderOverflow").performClick()
            onNodeWithTag("chatGhostSettings").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodes(hasTestTag("ghostException-Block") and isEnabled()).fetchSemanticsNodes().size == 1
            }
            onNodeWithTag("ghostException-Inherit").assertIsSelected()
            onNodeWithTag("ghostException-Block").performScrollTo().assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.ghost.config.chatExceptionsFor(900001L)[42L] == GhostChatException.Block
            }
            onNodeWithTag("ghostException-Block").assertIsSelected()
            waitForIdle()
            val bitmap = onNodeWithTag("chatGhostExceptionDialog", useUnmergedTree = true)
                .captureToImage().asAndroidBitmap()
            try {
                File(instrument.targetContext.filesDir, "compact-chat-ghost-android.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }

            onNodeWithTag("ghostExceptionClose").performClick()
            onNodeWithTag("chatBackButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("settingsNavButton") }
            onNodeWithTag("settingsNavButton").performClick()
            onNodeWithTag("settingsGhost").performScrollTo().performClick()
            onNodeWithTag("settingsGhostExceptions").performScrollTo().performClick()
            onNodeWithTag("settingsGhostExceptionsPage").assertIsDisplayed()
            onNodeWithTag("ghostExceptionRow-42").assertIsDisplayed().performClick()
            onNodeWithTag("ghostException-Block").assertIsSelected()
            // Removing an existing explicit choice does not require opening the chat.
            onNodeWithTag("ghostException-Inherit").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { gateway.ghost.config == GhostModeConfig.Normal }
            onNodeWithTag("ghostExceptionRow-42").assertDoesNotExist()
            assertEquals(before, signals())
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
