package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatArchiveAppTest {
    @Test fun archiveNavigationUsesNativeListAndExplicitMoves() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Main chat fixture"
            archivedChatIds.value = listOf(43L)
            chatTitles[43] = "Archived fixture"
            chatHistories[42] = mutableListOf(tdMessageBase(7, 42, tdTextContent("Archived native history")))
            autoArchiveMoveOnRequest = true
        }
        val gateway = TdGateway("fixture-archive-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = softwareArchiveAppearance()
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled(), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "native Main chat and archive navigation", timeoutMillis = 8_000) {
                exists("chatListRow-42") && enabled("archiveNav")
            }
            onNodeWithTag("chatListRow-43").assertDoesNotExist()
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "native archive-only chat loaded", timeoutMillis = 8_000) {
                exists("chatListRow-43") && enabled("archiveMove-43")
            }
            onNodeWithTag("chatListRow-42").assertDoesNotExist()
            onNodeWithTag("archiveMove-43", useUnmergedTree = true).assertIsEnabled().performClick()
            waitUntil(conditionDescription = "server removed chat from archive after unarchive", timeoutMillis = 8_000) {
                !exists("chatListRow-43")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "restored native Main chat visible", timeoutMillis = 8_000) {
                exists("chatListRow-43") && enabled("archiveMove-42")
            }
            onNodeWithTag("archiveMove-42", useUnmergedTree = true).assertIsEnabled().performClick()
            waitUntil(conditionDescription = "server removed explicitly archived chat from Main", timeoutMillis = 8_000) {
                !exists("chatListRow-42")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "newly archived chat visible in native archive", timeoutMillis = 8_000) {
                exists("chatListRow-42") && !exists("chatListRow-43")
            }
            onNodeWithTag("chatListRow-42", useUnmergedTree = true).performClick()
            waitUntil(conditionDescription = "archived chat opens genuine native history", timeoutMillis = 8_000) {
                onAllNodesWithText("Archived native history").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Archived native history").assertIsDisplayed()
            assertTrue(native.requestsOf("openChat").any { it["chat_id"]?.jsonPrimitive?.long == 42L })
            val moves = native.requestsOf("addChatToList")
            assertEquals(listOf(43L, 42L), moves.map { it.getValue("chat_id").jsonPrimitive.long })
            assertEquals(listOf("chatListMain", "chatListArchive"), moves.map {
                it.getValue("chat_list").jsonObject.getValue("@type").jsonPrimitive.content
            })
            assertTrue(native.requestsOf("getChats").any {
                (it["chat_list"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content == "chatListArchive"
            })
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (opened > 0) waitUntil(conditionDescription = "native chat closed before fixture shutdown", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun archiveOverlayPreservesFolderAndHidesRowsWhileIdentityIsHeld() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Folder main fixture"
            archivedChatIds.value = listOf(43L)
            chatTitles[43] = "Held archive fixture"
            archiveFolderPositions[42] = mapOf(10 to 900L)
            autoArchiveMoveOnRequest = true
        }
        val gateway = TdGateway("fixture-archive-folder-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = softwareArchiveAppearance()
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "initial identity and Main ready", timeoutMillis = 8_000) {
                onAllNodes(hasTestTag("archiveNav") and isEnabled(), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() && exists("chatListRow-42") &&
                    native.requestsOf("getMe").size >= 2 && native.requestsOf("getUserFullInfo").isNotEmpty()
            }
            native.emitArchiveFixtureFolder(10, "Archive test folder")
            waitUntil(conditionDescription = "actual folder rail available", timeoutMillis = 8_000) {
                onAllNodesWithText("Archive test folder").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Archive test folder").performClick()
            waitUntil(conditionDescription = "native folder selected", timeoutMillis = 8_000) {
                gateway.activeChatList.value == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10) &&
                    exists("chatListRow-42")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "archive-only row on overlay", timeoutMillis = 8_000) {
                exists("chatListRow-43") && exists("archiveMove-43")
            }
            assertEquals(com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
            val epoch = gateway.authEpoch.value
            native.deferNextGetMe = true
            native.emitAuth("authorizationStateReady")
            waitUntil(conditionDescription = "held account hides archive metadata", timeoutMillis = 8_000) {
                native.deferredGetMe != null && !gateway.archiveIdentityVerified.value &&
                    !exists("chatListRow-43") && !exists("archiveMove-43")
            }
            assertTrue(native.requestsOf("addChatToList").isEmpty())
            native.answerDeferredGetMe()
            waitUntil(conditionDescription = "same account restores authorized archive view", timeoutMillis = 8_000) {
                gateway.archiveIdentityVerified.value && exists("chatListRow-43")
            }
            assertEquals(epoch, gateway.authEpoch.value)
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "exact underlying folder restored", timeoutMillis = 8_000) {
                gateway.activeChatList.value == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10) &&
                    exists("chatListRow-42") && !exists("chatListRow-43")
            }
            assertTrue(native.requestsOf("addChatToList").isEmpty())
        } finally {
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

}

/** Functional archive tests do not measure blur rendering. Hosted Linux software
 * Skiko has documented long native RenderNode stalls; use a real Material
 * appearance store there. Windows/default renderer and dedicated Glass tests
 * retain the real default appearance. No archive assertion is skipped. */
private fun softwareArchiveAppearance(): AppearanceStore? =
    if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
        (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)
    ) object : AppearanceStore {
        private var record = "1:Dark:Material"
        override fun read(): String = record
        override fun write(record: String) { this.record = record }
    } else null
