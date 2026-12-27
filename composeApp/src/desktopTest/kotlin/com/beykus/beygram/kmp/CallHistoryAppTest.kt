package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class CallHistoryAppTest {
    private fun fixture(): EngineTdFixture = EngineTdFixture(autoReadyOnStart = true).apply {
        chatIds += 22L
        chatTitles[22L] = "Loaded synthetic chat"
        chatTitles[42L] = "Synthetic caller"
        chatTitles[43L] = "Synthetic second caller"
        val first = callFixtureRow(8, 42, outgoing = true, video = true, duration = 65)
        val second = callFixtureRow(7, 43)
        chatHistories[42L] = mutableListOf(first)
        chatHistories[43L] = mutableListOf(second)
        callSearchPages.value = mapOf(
            "" to EngineTdFixture.CallSearchFixturePage(listOf(first), "more"),
            "more" to EngineTdFixture.CallSearchFixturePage(listOf(second)),
        )
    }

    private fun appearance(): AppearanceStore = object : AppearanceStore {
        override fun read() = "1:Light:Material"
        override fun write(record: String) {}
    }

    @Test fun compactCallTabUsesNativePagesAndRevokesDeletedSnapshot(): Unit = runDesktopComposeUiTest(430, 760) {
        val native = fixture()
        val gateway = TdGateway("fixture-call-ui-compact", native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance(), enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                exists("callsNavButton") && gateway.callHistoryOwner.value == 99L
            }
            assertTrue(native.requestsOf("searchCallMessages").isEmpty())
            onNodeWithTag("callsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("callHistoryMore") }
            onNodeWithTag("callsNavButton").assertIsSelected()
            onNodeWithTag("compactChatsTab").assertIsNotSelected()
            onNodeWithText("Synthetic caller").assertIsDisplayed()
            onNodeWithText("Исходящий · видеозвонок · 1:05").assertIsDisplayed()
            onNodeWithTag("callHistoryRow").assertHasNoClickAction()
            native.failNextCallSearch = true
            onNodeWithTag("callHistoryMore").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("callHistoryRetry") }
            onNodeWithText("Synthetic caller").assertIsDisplayed()
            onNodeWithTag("callHistoryRetry").performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Synthetic second caller").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Входящий · Пропущенный · звонок").assertIsDisplayed()
            val stableRevision = gateway.callHistoryRevision.value
            runBlocking {
                val receipt = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 88L } }
                native.emitContent(88, 8, "Unrelated synthetic update")
                withTimeout(3_000) { receipt.await() }
            }
            waitForIdle()
            assertEquals(stableRevision, gateway.callHistoryRevision.value)
            onNodeWithText("Synthetic caller").assertIsDisplayed()
            onNodeWithText("Synthetic second caller").assertIsDisplayed()
            onNodeWithTag("callHistoryRefresh").assertDoesNotExist()
            native.emitDelete(42, listOf(8))
            waitUntil(timeoutMillis = 8_000) { exists("callHistoryRefresh") && !exists("callHistoryRow") }
            onNodeWithText("Synthetic caller").assertDoesNotExist()
            onNodeWithTag("callHistoryRefresh").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("callHistoryMore") }
            onNodeWithText("Synthetic caller").assertDoesNotExist()
            onNodeWithTag("compactChatsTab").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && !exists("callHistoryPane") }
            assertTrue(native.requestsOf("createCall").isEmpty())
            assertTrue(native.requestsOf("downloadFile").isEmpty())
            assertTrue(native.requestsOf("viewMessages").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun musicChatPrivacyRevokesCallHistoryButNotNonAudioDenial(): Unit = runBlocking {
        withTimeout(15_000) {
            val native = fixture()
            val gateway = TdGateway("fixture-call-music-privacy", native, GhostModeController())
            try {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                gateway.callHistoryOwner.first { it == 99L }
                val session = assertNotNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
                try {
                    session.loadMore()
                    assertEquals(listOf(8L), session.state.value.rows.map { it.messageId })
                    val revision = gateway.callHistoryRevision.value
                    // Same MessageCall is intentionally not an audio track.
                    // A row-specific media type denial is not call privacy.
                    assertEquals(TelegramMusicLookup.Denied,
                        source.inspect(TelegramMusicOrigin(99, 42, 8), identity))
                    assertTrue(session.isCurrent())
                    assertEquals(revision, gateway.callHistoryRevision.value)
                    native.chatProtected += 88L
                    assertEquals(TelegramMusicLookup.Denied,
                        source.inspect(TelegramMusicOrigin(99, 88, 8), identity))
                    assertTrue(session.isCurrent())
                    assertEquals(revision, gateway.callHistoryRevision.value)
                    // Fresh native GetChat, no protective update dispatched.
                    native.chatProtected += 42L
                    assertEquals(TelegramMusicLookup.Denied,
                        source.inspect(TelegramMusicOrigin(99, 42, 8), identity))
                    assertFalse(session.isCurrent())
                    assertTrue(gateway.callHistoryRevision.value > revision)
                    assertTrue(native.requestsOf("downloadFile").isEmpty())
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        }
    }

    @Test fun desktopDrawerOpensReadOnlyCallsWithoutReplacingThread(): Unit = runDesktopComposeUiTest(1280, 800) {
        val native = fixture().apply {
            chatHistories[22L] = mutableListOf(tdMessageBase(100, 22, tdTextContent("Synthetic live history")))
        }
        val gateway = TdGateway("fixture-call-ui-desktop", native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance(), enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && gateway.callHistoryOwner.value == 99L }
            onNodeWithTag("chatListRow-22").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("composerField") }
            onNodeWithTag("drawerTrigger").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("drawerItemCalls") }
            onNodeWithTag("drawerItemCalls").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("callHistoryMore") }
            onNodeWithText("Synthetic caller").assertIsDisplayed()
            onNodeWithTag("composerField").assertIsDisplayed()
            onNodeWithTag("callHistoryClose").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && !exists("callHistoryPane") }
            onNodeWithTag("composerField").assertIsDisplayed()
            assertTrue(native.requestsOf("createCall").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }
}
