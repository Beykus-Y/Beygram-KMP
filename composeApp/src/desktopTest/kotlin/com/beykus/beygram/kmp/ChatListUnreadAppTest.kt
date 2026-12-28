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
import java.nio.file.Files
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class ChatListUnreadAppTest {
    @Test fun wideActualNativeRowMenuMarksUnread() = verifyMenu(1280)
    @Test fun compactActualNativeRowMenuMarksUnread() = verifyMenu(430)

    private fun verifyMenu(width: Int) = runDesktopComposeUiTest(width, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 44L, 45L)
            chatTitles[42L] = "Native first"
            chatTitles[44L] = "Native second"
            chatTitles[45L] = "Messages unread"
            chatUnreadCounts[45L] = 5
            chatMarkedUnread.value = setOf(42L)
            archivedChatIds.value = listOf(43L)
            archiveFolderPositions[42L] = mapOf(10 to 900L)
            archiveFolderPositions[44L] = mapOf(10 to 800L)
            autoMarkUnreadOnRequest = true
        }
        val root = Files.createTempDirectory("chat-list-unread").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val prefix = if (width < 600) "compact" else "wide"
        fun openMenu(id: Long) {
            val row = onNodeWithTag("chatListRow-$id")
            if (width < 600) row.performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            else row.performMouseInput { rightClick() }
        }
        fun action(id: Long) = onNodeWithTag("chatListMarkUnread-$id", useUnmergedTree = true)
        fun marker(id: Long) = onNodeWithTag("${prefix}ListMarkedUnread-$id", useUnmergedTree = true)
        fun capture(node: SemanticsNodeInteraction, label: String) {
            val file = File("build/reports/chat-media-frames/chat-list-unread-$prefix-$label.png")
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
                gateway.archiveIdentityVerified.value && exists("chatListRow-44") && exists("${prefix}ListMarkedUnread-42")
            }
            marker(42L).assertIsDisplayed()
            marker(44L).assertDoesNotExist()
            marker(45L).assertDoesNotExist()
            action(44L).assertDoesNotExist()
            val openedBeforeMenu = native.requestsOf("openChat").size
            val readsBeforeMenu = native.requestsOf("viewMessages").size
            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListMarkUnread-44") }
            action(44L).assertIsEnabled().assertIsDisplayed()
            assertTrue(native.requestsOf("toggleChatIsMarkedAsUnread").isEmpty())
            capture(onNodeWithTag("${prefix}ListActions-44", useUnmergedTree = true), "menu")
            val stale = action(44L).fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Не прочитано" }.action
            action(44L).performClick()
            waitUntil(timeoutMillis = 8_000) { exists("${prefix}ListMarkedUnread-44") && gateway.chatListUnreadPending.value.isEmpty() }
            action(44L).assertDoesNotExist()
            marker(44L).assertIsDisplayed()
            runOnIdle { assertFalse(stale.invoke(), "Closed menu cannot dispatch") }
            assertEquals(1, native.requestsOf("toggleChatIsMarkedAsUnread").size)
            capture(onNodeWithTag("chatListRow-44"), "marked")
            native.setFixtureMarkedUnread(44L, false)
            waitUntil(timeoutMillis = 8_000) { !exists("${prefix}ListMarkedUnread-44") }

            native.emitArchiveFixtureFolder(10, "Unread folder")
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Unread folder").fetchSemanticsNodes().isNotEmpty() }
            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListMarkUnread-44") }
            val oldAction = action(44L).fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Не прочитано" }.action
            runBlocking { withTimeout(5_000) { gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow() } }
            waitUntil(timeoutMillis = 8_000) { !exists("chatListMarkUnread-44") && !exists("chatListRow-45") }
            runOnIdle { assertFalse(oldAction.invoke()) }
            assertEquals(1, native.requestsOf("toggleChatIsMarkedAsUnread").size)
            openMenu(44L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListMarkUnread-44") }
            action(44L).performClick()
            waitUntil(timeoutMillis = 8_000) { exists("${prefix}ListMarkedUnread-44") && gateway.chatListUnreadPending.value.isEmpty() }
            assertEquals(2, native.requestsOf("toggleChatIsMarkedAsUnread").size)
            onNodeWithTag("archiveNav").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-43") }
            openMenu(43L)
            waitUntil(timeoutMillis = 8_000) { exists("archiveMove-43") }
            action(43L).assertDoesNotExist()
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size)
            assertEquals(readsBeforeMenu, native.requestsOf("viewMessages").size)
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
