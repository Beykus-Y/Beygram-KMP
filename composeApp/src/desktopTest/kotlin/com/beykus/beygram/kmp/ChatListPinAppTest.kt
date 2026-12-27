package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class ChatListPinAppTest {
    @Test fun wideActualNativeRowMenuPinsOnlyAfterExplicitAction() = verifyMenu(1280)
    @Test fun compactActualNativeRowMenuPinsOnlyAfterExplicitAction() = verifyMenu(430)

    private fun verifyMenu(width: Int) = runDesktopComposeUiTest(width, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 44L)
            chatTitles[42L] = "Native first"
            chatTitles[44L] = "Native second"
            archivedChatIds.value = listOf(43L)
            archiveFolderPositions[42L] = mapOf(10 to 900L)
            archiveFolderPositions[44L] = mapOf(10 to 800L)
            autoChatPinOnRequest = true
        }
        val root = Files.createTempDirectory("chat-list-pin").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun openMenu(id: Long) {
            val row = onNodeWithTag("chatListRow-$id")
            if (width < 600) row.performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            else row.performMouseInput { rightClick() }
        }
        fun writes() = native.requestsOf("toggleChatIsPinned")
        fun pinAction(id: Long) = onNodeWithTag("chatListPin-$id", useUnmergedTree = true)
        fun capture(node: SemanticsNodeInteraction, label: String) {
            val kind = if (width < 600) "compact" else "wide"
            val file = File("build/reports/chat-media-frames/chat-list-pin-$kind-$label.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(node.captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use {
                    file.writeBytes(it.bytes)
                }
            }
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                gateway.archiveIdentityVerified.value && exists("chatListRow-42") && exists("chatListRow-44")
            }
            pinAction(44L).assertDoesNotExist()
            val openedBeforeMenu = native.requestsOf("openChat").size
            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListPin-44") }
            pinAction(44L).assertIsEnabled().assertIsDisplayed()
            assertTrue(writes().isEmpty())
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size, "Context menu does not open a chat")
            capture(onNodeWithTag(if (width < 600) "compactListActions-44" else "wideListActions-44", useUnmergedTree = true), "menu")
            val staleMainAction = pinAction(44L).fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Закрепить чат" }.action
            pinAction(44L).performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.activeChats.value.firstOrNull()?.id == 44L &&
                    gateway.activeChats.value.first().isPinned && gateway.chatListPinPending.value.isEmpty()
            }
            pinAction(44L).assertDoesNotExist()
            runOnIdle { assertFalse(staleMainAction.invoke(), "Closed popup cannot dispatch another action") }
            assertEquals(1, writes().size)
            assertEquals("chatListMain", writes().single().getValue("chat_list").jsonObject.getValue("@type").jsonPrimitive.content)

            native.emitArchiveFixtureFolder(10, "Pin folder")
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Pin folder").fetchSemanticsNodes().isNotEmpty() }
            // Capture a new still-open Main action, then change list scope.
            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListPin-44") }
            val heldMainAction = pinAction(44L).fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Открепить чат" }.action
            // Actual list switch via gateway while the popup is open models a
            // server-driven navigation/route change without fake UI state.
            runBlocking { withTimeout(5_000) { gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow() } }
            waitUntil(timeoutMillis = 8_000) {
                !exists("chatListPin-44") && gateway.activeChats.value.firstOrNull()?.id == 42L
            }
            runOnIdle { assertFalse(heldMainAction.invoke(), "Old list popup is retired") }
            assertEquals(1, writes().size)
            assertFalse(gateway.activeChats.value.any { it.isPinned })

            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListPin-44") }
            onNodeWithTag("archiveMove-44", useUnmergedTree = true).assertDoesNotExist()
            pinAction(44L).performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.activeChats.value.firstOrNull()?.id == 44L &&
                    gateway.activeChats.value.first().isPinned && gateway.chatListPinPending.value.isEmpty()
            }
            assertEquals(2, writes().size)
            val folderRequest = writes().last().getValue("chat_list").jsonObject
            assertEquals("chatListFolder", folderRequest.getValue("@type").jsonPrimitive.content)
            assertEquals(10, folderRequest.getValue("chat_folder_id").jsonPrimitive.int)
            capture(onRoot(useUnmergedTree = true), "pinned")
            // The original archive screen exposes unarchive/read only, not pin.
            onNodeWithTag("archiveNav").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-43") }
            openMenu(43L)
            waitUntil(timeoutMillis = 8_000) { exists("archiveMove-43") }
            pinAction(43L).assertDoesNotExist()
            assertEquals(2, writes().size)
            assertTrue(native.requestsOf("addChatToList").isEmpty())
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size, "Pin and Archive navigation did not open a chat")
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
