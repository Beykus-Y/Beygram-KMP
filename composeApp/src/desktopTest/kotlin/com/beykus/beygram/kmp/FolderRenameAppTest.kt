package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
class FolderRenameAppTest {
    @Test fun compactFolderManagerRenamesNativeFolder() = verify(430)
    @Test fun wideFolderManagerRenamesNativeFolder() = verify(1280)

    private fun verify(width: Int) = runDesktopComposeUiTest(width, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            archiveFolderPositions[42L] = mapOf(10 to 900L)
            renameFolders.value = mapOf(10 to tdFolderRenameRecord("Work"))
        }
        val root = Files.createTempDirectory("folder-rename-app").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        val prefix = if (width < 600) "compact" else "wide"
        val tab = if (width < 600) "compactFolderTab-10" else "railFolderTab-10"
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun capture(tag: String, label: String) {
            val file = File("build/reports/chat-media-frames/folder-rename-$prefix-$label.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(
                onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asSkiaBitmap()
            ).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use {
                    file.writeBytes(it.bytes)
                }
            }
        }
        fun openEditor() {
            onNodeWithTag("folderRenameRow-10").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameName") }
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.folderRenameIdentityVerified.value && exists("chatListRow-42") }
            native.emitRenameFolders()
            waitUntil(timeoutMillis = 8_000) { exists(tab) }
            onNodeWithTag(tab).performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameRow-10") }
            capture("folderManagerDialog", "manager")
            openEditor()
            val name = onNodeWithTag("folderRenameName")
            val save = onNodeWithTag("folderRenameSave")
            assertEquals("Work", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            save.assertIsNotEnabled()
            name.performTextReplacement("😀".repeat(13))
            save.assertIsNotEnabled()
            name.performTextReplacement("Discarded")
            save.assertIsEnabled()
            val stale = save.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Сохранить" }.action
            onNodeWithTag("folderRenameCancel").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("folderRenameName") }
            openEditor()
            name.performTextReplacement("Новая папка")
            save.assertIsEnabled()
            runOnIdle { assertFalse(stale.invoke(), "Discarded editor cannot send the reopened draft") }
            assertTrue(native.requestsOf("editChatFolder").isEmpty())
            assertEquals("Новая папка", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            capture("folderRenameDialog", "editor")
            native.applyFolderRename = false
            save.performClick()
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameCheck") && exists("folderRenameError") }
            name.assertIsNotEnabled()
            assertEquals("Новая папка", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(1, native.requestsOf("editChatFolder").size)
            onNodeWithTag("folderRenameCheck").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("folderRenameSave") && !exists("folderRenameCheck") }
            save.assertIsEnabled()
            assertEquals(1, native.requestsOf("editChatFolder").size, "Read-only reconciliation must not resend")
            native.applyFolderRename = true
            save.performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("folderRenameName") && gateway.chatFolders.value.folders.single().title == "Новая папка"
            }
            onNodeWithTag("folderManagerClose").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("folderManagerDialog") }
            onNodeWithText("Новая папка").assertIsDisplayed()
            assertEquals(2, native.requestsOf("editChatFolder").size)
            val request = native.requestsOf("editChatFolder").last()
            assertEquals(10, request.getValue("chat_folder_id").jsonPrimitive.int)
            val actual = request.getValue("folder").jsonObject
            assertEquals(4, actual.getValue("color_id").jsonPrimitive.int)
            assertEquals(listOf(44L,42L), actual.getValue("pinned_chat_ids").jsonArray.map { it.jsonPrimitive.long })
            assertTrue(actual.getValue("exclude_read").jsonPrimitive.boolean)
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("viewMessages").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
