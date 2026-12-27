package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class ChatListPagingAppTest {
    @Test fun unchangedNativePageStopsAutomaticLoopButManualLoadStillUsesRealGateway(): Unit = runDesktopComposeUiTest(430, 760) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42L] = "Synthetic one-row Main"
            archiveFolderPositions[42L] = mapOf(10 to 900L)
            archiveFolderPositions[43L] = mapOf(10 to 800L)
        }
        val gateway = TdGateway("fixture-page-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun loads() = native.requestsOf("loadChats").count {
            it["chat_list"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "chatListMain"
        }
        fun folderLoads() = native.requestsOf("loadChats").count {
            it["chat_list"]?.jsonObject?.get("chat_folder_id")?.jsonPrimitive?.int == 10
        }
        fun manualVisible() = onAllNodesWithText("Загрузить ещё").fetchSemanticsNodes().isNotEmpty()
        try {
            setContent {
                if (mounted.value) App(gateway, appearanceStore = object : AppearanceStore {
                    override fun read() = "1:Light:LiquidGlass"
                    override fun write(record: String) {}
                }, enableNotifications = false)
            }
            // Initial page plus exactly one automatic request at the end of the
            // list. Every synthetic native LoadChats returns OK with one row.
            // Old code continuously re-armed after loading toggled back to idle.
            waitUntil(timeoutMillis = 12_000) {
                manualVisible() && gateway.mainLoadState.value.loadedOnce && !gateway.mainLoadState.value.loading
            }
            onNodeWithText("Synthetic one-row Main").assertIsDisplayed()
            onNodeWithText("Загрузить ещё").assertIsDisplayed()
            assertTrue(gateway.mainLoadState.value.hasMore, "an unchanged page is not terminal")
            val stalled = loads()
            assertTrue(stalled >= 2)
            waitForIdle()
            assertEquals(stalled, loads())
            onNodeWithText("Загрузить ещё").performClick()
            waitUntil(timeoutMillis = 8_000) { loads() == stalled + 1 && manualVisible() && !gateway.mainLoadState.value.loading }
            waitForIdle()
            assertEquals(stalled + 1, loads(), "manual continuation dispatches once, without rearming the same row count")
            assertTrue(gateway.mainLoadState.value.hasMore)
            onNodeWithText("Synthetic one-row Main").assertIsDisplayed()

            // The next successful page introduces a real native chat row.
            // Growth must re-arm automatic prefetch once before another stall.
            runOnIdle { native.chatIds += 43L }
            onNodeWithText("Загрузить ещё").performClick()
            waitUntil(timeoutMillis = 8_000) {
                loads() == stalled + 3 && manualVisible() && !gateway.mainLoadState.value.loading &&
                    gateway.activeChats.value.any { it.id == 43L }
            }
            onNodeWithTag("chatListRow-43").assertIsDisplayed()
            waitForIdle()
            assertEquals(stalled + 3, loads())

            // The folder has the same two known rows, but a separate native
            // cursor and automatic-request scope. Main must not be reloaded.
            native.emitArchiveFixtureFolder(10, "Работа")
            waitUntil(timeoutMillis = 8_000) {
                gateway.folderLoadStates.value[10]?.let { it.loadedOnce && !it.loading } == true &&
                    onAllNodesWithText("Работа").fetchSemanticsNodes().isNotEmpty()
            }
            val beforeFolder = folderLoads()
            onNodeWithText("Работа").performClick()
            waitUntil(timeoutMillis = 8_000) {
                gateway.activeChatList.value == ChatListFilterTarget.Folder(10) &&
                    folderLoads() == beforeFolder + 1 && manualVisible() &&
                    gateway.folderLoadStates.value[10]?.loading == false
            }
            waitForIdle()
            assertEquals(stalled + 3, loads())
            assertEquals(beforeFolder + 1, folderLoads())

            // A same-gateway Ready identity hold hides the paging action and
            // fences stale callbacks. The fresh verified probe owns its own guard.
            native.deferNextGetMe = true
            val previousProbe = gateway.archiveOwnerRevision.value
            native.emitAuth("authorizationStateReady")
            waitUntil(timeoutMillis = 8_000) {
                !gateway.archiveIdentityVerified.value && native.deferredGetMe != null && !manualVisible()
            }
            assertEquals(beforeFolder + 1, folderLoads())
            native.answerDeferredGetMe()
            waitUntil(timeoutMillis = 8_000) {
                gateway.archiveIdentityVerified.value && gateway.archiveOwnerRevision.value != previousProbe &&
                    manualVisible() && folderLoads() == beforeFolder + 2 &&
                    gateway.folderLoadStates.value[10]?.loading == false
            }
            waitForIdle()
            assertEquals(beforeFolder + 2, folderLoads())
            assertEquals(stalled + 3, loads())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }
}
