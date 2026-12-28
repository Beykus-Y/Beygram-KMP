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
class ChatMuteAppTest {
    @Test fun wideNativeMuteMenuAndProfile() = exercise(1280)
    @Test fun compactNativeMuteMenuAndProfile() = exercise(430)

    private fun exercise(width: Int) = runDesktopComposeUiTest(width, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 44L)
            chatTitles[42L] = "Native muted"
            chatTitles[44L] = "Native ordinary"
            chatUnreadCounts[42L] = 3
            chatUnreadCounts[44L] = 4
            chatLastMessages[42L] = tdMessageBase(100L, 42L, tdTextContent("Muted preview"))
            chatLastMessages[44L] = tdMessageBase(101L, 44L, tdTextContent("Ordinary preview"))
            contactUsers[42L] = Triple("Native", "muted", "")
            archivedChatIds.value = listOf(43L)
            archiveFolderPositions[42L] = mapOf(10 to 900L)
            archiveFolderPositions[44L] = mapOf(10 to 800L)
            setFixtureMuteSettings(42L, muteFixtureSettings(true, 0), emit = false)
            setFixtureMuteSettings(43L, muteFixtureSettings(false, 600), emit = false)
            setFixtureMuteSettings(44L, muteFixtureSettings(false, 0), emit = false)
            setFixtureMuteScope("notificationSettingsScopePrivateChats", 600, emit = false)
            applyMuteOnRequest = true
        }
        val root = Files.createTempDirectory("chat-mute-app").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun menu(id: Long) {
            val row = onNodeWithTag("chatListRow-$id")
            if (width < 600) row.performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            else row.performMouseInput { rightClick() }
        }
        fun action(id: Long) = onNodeWithTag("chatListMute-$id", useUnmergedTree = true)
        fun writes() = native.requestsOf("setChatNotificationSettings")
        fun bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun inkDistance(a: Int, b: Int): Int = listOf(16, 8, 0).sumOf { shift ->
            val delta = ((a ushr shift) and 255) - ((b ushr shift) and 255)
            delta * delta
        }
        fun timeInk(tag: String): Int {
            val image = onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed().captureToImage()
            val pixels = IntArray(image.width * image.height)
            image.readPixels(pixels)
            val bg = pixels.toList().groupingBy { it }.eachCount().maxBy { it.value }.key
            val ink = pixels.maxBy { inkDistance(it, bg) }
            assertTrue(inkDistance(ink, bg) > 400, "Timestamp must contain visible ink")
            return ink
        }
        fun capture(node: SemanticsNodeInteraction, label: String) {
            val style = if (width < 600) "compact" else "wide"
            val file = File("build/reports/chat-media-frames/chat-mute-$style-$label.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(node.captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use {
                    file.writeBytes(it.bytes)
                }
            }
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 10_000) {
                gateway.archiveIdentityVerified.value && exists("chatListRow-42") &&
                    exists("chatMuted-42") && gateway.chatMuteSnapshot.value.chats[44L]?.muted == false
            }
            onNodeWithTag("chatMuted-42", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("chatMuted-44", useUnmergedTree = true).assertDoesNotExist()
            val prefix = if (width < 600) "compactList" else "wideList"
            val icon = bounds("chatMuted-42")
            val title = bounds("$prefix" + "Title-42")
            val preview = bounds("$prefix" + "Preview-42")
            assertTrue(icon.top >= title.bottom - 1f, "Original mute icon belongs to the preview row")
            assertTrue(icon.right <= preview.left + 1f, "Bell precedes preview text")
            assertTrue(kotlin.math.abs(icon.left - title.left) < 8f, "Bell starts preview row")
            // Both native rows are unread with the same timestamp. Muting
            // changes the badge and bell, never the accent of that timestamp.
            val mutedTime = timeInk("$prefix" + "Time-42")
            val ordinaryTime = timeInk("$prefix" + "Time-44")
            assertTrue(inkDistance(mutedTime, ordinaryTime) < 1_200,
                "Unread muted and unmuted timestamp colors should agree")
            capture(onRoot(useUnmergedTree = true), "inherited")
            action(42L).assertDoesNotExist()
            val openedBeforeMenu = native.requestsOf("openChat").size
            menu(42L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListMute-42") }
            action(42L).assertIsEnabled().assertIsDisplayed()
            assertTrue(writes().isEmpty())
            capture(onNodeWithTag(if (width < 600) "compactListActions-42" else "wideListActions-42", useUnmergedTree = true), "menu")
            val stale = action(42L).fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Включить звук" }.action
            action(42L).performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.chatMuteSnapshot.value.chats[42L]?.muted == false && gateway.chatMuteSnapshot.value.pending.isEmpty() &&
                    !exists("chatMuted-42") && !exists("chatListMute-42")
            }
            runOnIdle { assertFalse(stale.invoke(), "Closed mute menu must not write again") }
            assertEquals(1, writes().size)
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size)
            assertTrue(native.requestsOf("viewMessages").isEmpty())

            native.emitArchiveFixtureFolder(10, "Mute folder")
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Mute folder").fetchSemanticsNodes().isNotEmpty() }
            runBlocking { withTimeout(5_000) { gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow() } }
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") &&
                gateway.activeChatList.value == ChatListFilterTarget.Folder(10) }
            menu(42L)
            waitUntil(timeoutMillis = 8_000) { exists("chatListMute-42") }
            action(42L).performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.chatMuteSnapshot.value.chats[42L]?.muted == true && gateway.chatMuteSnapshot.value.pending.isEmpty() &&
                    exists("chatMuted-42") && !exists("chatListMute-42")
            }
            assertEquals(2, writes().size)
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size)

            // Profile uses the same native state, never an initial false or
            // destructive all-default settings mutation.
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatHeaderProfile") }
            onNodeWithTag("chatHeaderProfile").performClick()
            waitUntil(timeoutMillis = 10_000) { exists("profileMute") }
            val profile = onNodeWithTag("profileMute", useUnmergedTree = true)
            profile.assertIsEnabled().assertIsDisplayed()
            onNodeWithContentDescription("Включить звук", useUnmergedTree = true).assertExists()
            capture(onRoot(useUnmergedTree = true), "profile")
            profile.performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.chatMuteSnapshot.value.chats[42L]?.muted == false &&
                    gateway.chatMuteSnapshot.value.pending.isEmpty() &&
                    onAllNodesWithContentDescription("Выключить звук", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(3, writes().size)
            assertTrue(native.requestsOf("setScopeNotificationSettings").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
