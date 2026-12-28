package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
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

/** Actual Android chat-list action, typed TDLib adapter and synthetic native receipt. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ChatMuteAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun inheritedMutedRowAndExplicitUnmuteAreNative(): Unit = with(compose) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val root = File(context.noBackupFilesDir, "chat-mute-fixture-" + UUID.randomUUID()).apply { check(mkdir()) }.canonicalFile
        val native = AndroidAccountsNativeFixture().apply { muteFixture = true }
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun shot(node: SemanticsNodeInteraction, name: String) {
            val bitmap = node.captureToImage().asAndroidBitmap()
            try { File(context.filesDir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
        }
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
            waitUntil(timeoutMillis = 10_000) { exists("chatListRow-42") && exists("chatMuted-42") &&
                gateway.chatMuteSnapshot.value.chats[42L]?.muted == true }
            val row = onNodeWithTag("chatListRow-42")
            shot(row, "chat-mute-android-inherited.png")
            assertTrue(native.requestsOf("setChatNotificationSettings").isEmpty())
            row.performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            waitUntil(timeoutMillis = 8_000) { exists("chatListMute-42") }
            val action = onNodeWithTag("chatListMute-42", useUnmergedTree = true)
            action.assertIsEnabled().assertIsDisplayed()
            shot(onNodeWithTag("compactListActions-42", useUnmergedTree = true), "chat-mute-android-menu.png")
            action.performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.chatMuteSnapshot.value.chats[42L]?.muted == false &&
                    gateway.chatMuteSnapshot.value.pending.isEmpty() && !exists("chatMuted-42")
            }
            val (client, request) = native.requestsOf("setChatNotificationSettings").single()
            assertEquals(native.currentClientId, client)
            val settings = request.getJSONObject("notification_settings")
            assertFalse(settings.optBoolean("use_default_mute_for", false))
            assertEquals(0, settings.optInt("mute_for", 0))
            assertEquals(721L, settings.getLong("sound_id"))
            assertTrue(settings.getBoolean("show_preview"))
            assertTrue(native.requestsOf("setScopeNotificationSettings").isEmpty())
            assertTrue(native.requestsOf("viewMessages").isEmpty())
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
