package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
class FolderRenameAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactFolderManagerRenamesNativeFolder(): Unit = with(compose) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.noBackupFilesDir, "folder-rename-fixture-" + UUID.randomUUID()).apply { check(mkdir()) }.canonicalFile
        val native = AndroidAccountsNativeFixture()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun openEditor() {
            onNodeWithTag("folderRenameRow-10").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameName") }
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
            waitUntil(timeoutMillis = 8_000) { gateway.folderRenameIdentityVerified.value && exists("chatListRow-42") }
            native.emitRenameFixtureFolder("Work")
            waitUntil(timeoutMillis = 8_000) { exists("compactFolderTab-10") }
            onNodeWithTag("compactFolderTab-10").performTouchInput { longClick() }
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameRow-10") }
            openEditor()
            val name = onNodeWithTag("folderRenameName")
            val save = onNodeWithTag("folderRenameSave")
            assertEquals("Work", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            save.assertIsNotEnabled()
            name.performTextReplacement("Отменено")
            val stale = save.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Сохранить" }.action
            onNodeWithTag("folderRenameCancel").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("folderRenameName") }
            openEditor()
            name.performTextReplacement("Моя работа")
            save.assertIsEnabled()
            runOnIdle { assertFalse(stale.invoke()) }
            assertTrue(native.requestsOf("editChatFolder").isEmpty())
            val bitmap = onNodeWithTag("folderRenameDialog", useUnmergedTree = true).captureToImage().asAndroidBitmap()
            try { File(context.filesDir, "folder-rename-android.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            } } finally { bitmap.recycle() }
            save.performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("folderRenameName") && gateway.chatFolders.value.folders.single().title == "Моя работа"
            }
            onNodeWithTag("folderManagerClose").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("folderManagerDialog") }
            onNodeWithText("Моя работа").assertIsDisplayed()
            val (client, request) = native.requestsOf("editChatFolder").single()
            assertEquals(native.currentClientId, client)
            assertEquals(10, request.getInt("chat_folder_id"))
            val folder = request.getJSONObject("folder")
            assertEquals(4, folder.getInt("color_id"))
            assertEquals(42L, folder.getJSONArray("pinned_chat_ids").getLong(0))
            assertEquals(44L, folder.getJSONArray("included_chat_ids").getLong(0))
            assertEquals(45L, folder.getJSONArray("excluded_chat_ids").getLong(0))
            assertTrue(folder.getBoolean("include_groups"))
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("viewMessages").isEmpty())
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
