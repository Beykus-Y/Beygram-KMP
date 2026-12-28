package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The actual desktop entry opts into desktop presentation, not a fake responsive layout.
 * The native fixture supplies chats/drafts and the default Telegram music library; no live account
 * or remote audio is needed. Resizing changes layout constraints of the same mounted App. */
@OptIn(ExperimentalTestApi::class)
class DesktopAdaptiveWorkspaceTest {
    private class ProofDeck : MusicDeck {
        override val supportsCatalogStreams = true
        val loads = AtomicInteger()
        val playing = AtomicBoolean()
        private val loaded = AtomicBoolean()
        override suspend fun load(media: MusicMedia) {
            check(media == MusicMedia.Demo)
            loads.incrementAndGet()
            loaded.set(true)
        }
        override fun resume() { playing.set(true) }
        override fun pause() { playing.set(false) }
        override fun snapshot() = DeckState(if (loaded.get()) 1500L else 0L,
            if (loaded.get()) 180_000L else 0L, playing.get())
        override fun clear() { playing.set(false); loaded.set(false) }
    }
    @Test(timeout = 120_000L)
    fun desktopNavigationCatalogAndDraftSurviveWindowResize() = runDesktopComposeUiTest(2048, 900) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 43L)
            chatTitles[42L] = "Native workspace"
            chatTitles[43L] = "Another conversation"
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("Saved desktop draft"))
        }
        val root = Files.createTempDirectory("desktop-adaptive-workspace").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val deck = ProofDeck()
        val mounted = mutableStateOf(true)
        var width by mutableStateOf(640.dp)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun fieldShows(tag: String, value: String) = onAllNodes(hasTestTag(tag) and hasText(value),
            useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun capture(label: String) {
            val file = File("build/reports/chat-media-frames/desktop-adaptive-$label.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onNodeWithTag("desktopViewport", useUnmergedTree = true)
                .captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use {
                    file.writeBytes(it.bytes)
                }
            }
        }
        fun assertRail() {
            onNodeWithTag("workspaceDesktopRail", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("desktopChatsNavButton", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("musicNavButton", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("workspaceCompactNavigation", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("compactChatListTitle", useUnmergedTree = true).assertDoesNotExist()
        }
        fun resize(dp: Int) {
            runOnIdle { width = dp.dp }
            waitForIdle()
            assertRail()
        }
        try {
            setContent {
                if (mounted.value) Box(Modifier.width(width).fillMaxHeight().testTag("desktopViewport")) {
                    CompositionLocalProvider(LocalWorkspaceMusicDeck provides deck) {
                        App(gateway, appearanceStore = appearance, enableNotifications = false, desktopWorkspace = true)
                    }
                }
            }
            waitUntil(timeoutMillis = 10_000) {
                gateway.draftIdentityVerified.value && exists("chatListRow-42") && exists("workspaceDesktopRail")
            }
            assertRail()
            onNodeWithTag("workspaceDesktopChatList").assertIsDisplayed()
            capture("chat-640")

            resize(780)
            onNodeWithTag("workspaceWideChatList").assertIsDisplayed()
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { fieldShows("composerField", "Saved desktop draft") }
            onNodeWithTag("composerField").performTextReplacement("Keep this draft")
            waitUntil(timeoutMillis = 8_000) { fieldShows("composerField", "Keep this draft") }
            val opened = native.requestsOf("openChat").size
            for (viewport in listOf(640, 780, 1024, 1440, 2048, 640)) {
                resize(viewport)
                waitUntil(timeoutMillis = 5_000) { fieldShows("composerField", "Keep this draft") }
                onNodeWithTag("composerField").assertIsDisplayed()
                if (viewport == 640) {
                    onNodeWithTag("chatBackButton").assertIsDisplayed()
                    onNodeWithTag("workspaceWideChatList").assertDoesNotExist()
                } else onNodeWithTag("workspaceWideChatList").assertIsDisplayed()
            }
            assertEquals(opened, native.requestsOf("openChat").size)
            capture("thread-640")

            // No provider switch or online playback: Telegram is the native fixture's
            // actual default library. Authorization alone must not enable its query.
            val musicGateway = gateway.telegramMusicGateway
            onNodeWithTag("musicNavButton").performClick()
            waitUntil(timeoutMillis = 10_000) {
                musicGateway.currentIdentity()?.owner == native.selfUserId &&
                    exists("workspaceDesktopMusicPane") && exists("telegramMusicQuery")
            }
            onNodeWithTag("telegramMusicQuery").assertIsNotEnabled()
            onNodeWithTag("musicPlayAfterglow").performClick()
            waitUntil(timeoutMillis = 8_000) {
                deck.loads.get() == 1 && deck.playing.get() && exists("miniPlayPause")
            }
            onNodeWithTag("miniPlayPause", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 5_000) { !deck.playing.get() }
            // The scripted TDLib does not emit a connection update on authorization.
            // Deliver the real native event and wait for its effect on the catalog UI.
            native.emitConnectionState("connectionStateReady")
            waitUntil(timeoutMillis = 8_000) {
                musicGateway.currentIdentity()?.owner == native.selfUserId && musicGateway.connectedNow() &&
                    onAllNodes(hasTestTag("telegramMusicQuery") and isEnabled()).fetchSemanticsNodes().size == 1
            }
            onNodeWithTag("telegramMusicQuery").performTextReplacement("Local query")
            for (viewport in listOf(640, 780, 1024, 1440, 2048)) {
                resize(viewport)
                onNodeWithTag("workspaceDesktopMusicPane").assertIsDisplayed()
                onNodeWithTag("musicBackToChats").assertIsDisplayed()
                onNodeWithTag("musicTabTelegram").assertIsDisplayed()
                onNodeWithTag("compactMusicHome").assertDoesNotExist()
                waitUntil(timeoutMillis = 5_000) { fieldShows("telegramMusicQuery", "Local query") }
                val rail = onNodeWithTag("workspaceDesktopRail").fetchSemanticsNode().boundsInRoot
                val pane = onNodeWithTag("workspaceDesktopMusicPane").fetchSemanticsNode().boundsInRoot
                assertTrue(pane.left >= rail.right, "The desktop catalog must not cover the rail")
                if (viewport >= 1050) {
                    val list = onNodeWithTag("workspaceWideChatList").fetchSemanticsNode().boundsInRoot
                    assertTrue(pane.left >= list.right)
                } else onNodeWithTag("workspaceWideChatList").assertDoesNotExist()
                if (exists("composerField")) onNodeWithTag("composerField").assertIsNotDisplayed()
                onNodeWithTag("miniPlayer", useUnmergedTree = true).assertIsDisplayed()
                assertEquals(1, deck.loads.get())
                assertTrue(!deck.playing.get())
                assertEquals(1500L, deck.snapshot().positionMs)
                if (viewport in listOf(640, 1024, 2048)) capture("music-$viewport")
            }
            // The optional third pane is hidden when it no longer fits, but its
            // open intent and paused track survive the resize. It never replaces
            // the rail or kicks playback into a new session.
            onNodeWithTag("miniExpand", useUnmergedTree = true).performClick()
            onNodeWithTag("desktopPlayerSidePanel").assertIsDisplayed()
            resize(1024)
            onNodeWithTag("desktopPlayerSidePanel").assertDoesNotExist()
            resize(2048)
            onNodeWithTag("desktopPlayerSidePanel").assertIsDisplayed()
            onNodeWithTag("miniExpand", useUnmergedTree = true).performClick()
            onNodeWithTag("desktopPlayerSidePanel").assertDoesNotExist()
            assertEquals(1, deck.loads.get())
            assertTrue(!deck.playing.get())

            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("workspaceDesktopMusicPane") && fieldShows("composerField", "Keep this draft")
            }
            assertRail()
            onNodeWithTag("composerField").assertIsDisplayed()
            // The same chat stays selected; clicking it from Music does not reopen it.
            assertEquals(opened, native.requestsOf("openChat").size)
            assertTrue(native.requestsOf("sendMessage").isEmpty())

            resize(640)
            onNodeWithTag("musicNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("workspaceDesktopMusicPane") }
            onNodeWithTag("desktopChatsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("workspaceDesktopMusicPane") && fieldShows("composerField", "Keep this draft") }
            onNodeWithTag("composerField").assertIsDisplayed()
            onNodeWithTag("miniPlayer", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(1, deck.loads.get())
            assertTrue(!deck.playing.get())
            assertEquals(opened, native.requestsOf("openChat").size)

            // Narrow desktop drawer destinations must actually replace the
            // primary thread, not select an unplaced chat-list override.
            onNodeWithTag("drawerTrigger").performClick()
            onNodeWithTag("drawerItemContacts").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("workspaceDesktopContactsPane") }
            onNodeWithTag("workspaceDesktopContactsPane").assertIsDisplayed()
            onNodeWithTag("contactsPane").assertIsDisplayed()
            assertRail()
            if (exists("composerField")) onNodeWithTag("composerField").assertIsNotDisplayed()
            onNodeWithTag("contactsSearch").performTextReplacement("Retained query")
            resize(1024)
            onNodeWithTag("contactsPane").assertIsDisplayed()
            waitUntil(timeoutMillis = 5_000) { fieldShows("contactsSearch", "Retained query") }
            resize(640)
            onNodeWithTag("workspaceDesktopContactsPane").assertIsDisplayed()
            waitUntil(timeoutMillis = 5_000) { fieldShows("contactsSearch", "Retained query") }
            capture("contacts-640")
            onNodeWithTag("contactsClose").performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("workspaceDesktopContactsPane") && fieldShows("composerField", "Keep this draft")
            }
            onNodeWithTag("composerField").assertIsDisplayed()

            // The same drawer is reachable over the actual narrow Music route.
            // Switching destination closes Music but preserves the selected thread.
            onNodeWithTag("musicNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("workspaceDesktopMusicPane") }
            onNodeWithTag("drawerTrigger").performClick()
            onNodeWithTag("drawerItemCalls").performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("workspaceDesktopMusicPane") && exists("workspaceDesktopCallsPane")
            }
            onNodeWithTag("workspaceDesktopCallsPane").assertIsDisplayed()
            onNodeWithTag("callHistoryPane").assertIsDisplayed()
            assertRail()
            if (exists("composerField")) onNodeWithTag("composerField").assertIsNotDisplayed()
            capture("calls-640")
            // Widening places Calls in the list beside the same thread.
            resize(1024)
            onNodeWithTag("workspaceDesktopCallsPane").assertDoesNotExist()
            onNodeWithTag("workspaceWideChatList").assertIsDisplayed()
            onNodeWithTag("callHistoryPane").assertIsDisplayed()
            onNodeWithTag("composerField").assertIsDisplayed()
            resize(640)
            onNodeWithTag("workspaceDesktopCallsPane").assertIsDisplayed()
            onNodeWithTag("desktopChatsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("workspaceDesktopCallsPane") && fieldShows("composerField", "Keep this draft")
            }
            onNodeWithTag("composerField").assertIsDisplayed()
            assertEquals(opened, native.requestsOf("openChat").size)
            assertEquals(1, deck.loads.get())
            assertTrue(!deck.playing.get())
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            onNodeWithTag("chatBackButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("workspaceDesktopChatList") && exists("chatListRow-42") }
            assertRail()
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
