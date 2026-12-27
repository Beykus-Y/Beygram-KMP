package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.search.GlobalSearchSessionState
import com.beykus.beygram.kmp.search.GlobalSearchWorkspaceHost
import com.beykus.beygram.kmp.ui.AppearanceStore
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class PreviewConcealmentAppTest {
    @Test fun globalSearchAlreadyVisibleHitIsConcealedAndQueryContinues(): Unit = runDesktopComposeUiTest(1280, 800) {
        val raw = "formerly visible global snippet"
        val old = tdMessageBase(100, 42, tdTextContent(raw))
        val native = EngineTdFixture().apply {
            chatTitles[42] = "Global preview"
            musicSearchPages["needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(old), "next")
        }
        val gateway = TdGateway("fixture-global-concealment", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val session = GlobalSearchSessionState("needle")
        val opened = mutableListOf<Pair<Long, Long>>()
        try {
            runBlocking { withTimeout(8_000) { loginEngineGatewayToReady(gateway) } }
            setContent { if (mounted.value) BeyGramTheme {
                GlobalSearchWorkspaceHost(gateway, session = session, onOpenMessage = { chat, message -> opened += chat to message })
            } }
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithText(raw, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(raw).assertIsDisplayed()
            val oldClick = onNodeWithTag("globalMessageResult-42-100", useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .single { it.label == "Открыть найденное сообщение" }.action
            runOnIdle {
                assertTrue(oldClick(), "Current rendered action must invoke actual host navigation")
                assertEquals(listOf(42L to 100L), opened)
                opened.clear()
            }
            // Keep the search fixture's old data deliberately, as a stale
            // native cache; the actual received content edit is the authority.
            native.emitFormattingContent(42, 100, formattingTextContent(raw, listOf(
                formattingEntity(0, raw.length, "textEntityTypeSpoiler"),
            )))
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText(raw, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                    onAllNodesWithText(CONCEALED_MESSAGE_TEXT, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("globalSearchField").assertTextContains("needle")
            onNodeWithTag("globalMessageResult-42-100", useUnmergedTree = true).assertIsNotEnabled()
            runOnIdle {
                assertFalse(oldClick(), "Detached rendered action must reject the revoked publication")
                assertTrue(opened.isEmpty())
                assertEquals("next", session.messagesNextOffset)
            }
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun actualProfileAndScopedSearchMaskCachedFormerlyPlainPreviews(): Unit = runDesktopComposeUiTest(390, 844) {
        val url = "https://old.invalid/secret"
        val snippet = "formerly visible scoped snippet"
        val oldLink = tdMessageBase(100, 42, formattingTextContent(url, listOf(
            formattingEntity(0, url.length, "textEntityTypeUrl"),
        )))
        val oldHit = tdMessageBase(101, 42, tdTextContent(snippet))
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Profile and search"
            contactUsers[42] = Triple("Profile", "fixture", "")
            chatHistories[42] = mutableListOf(oldLink, oldHit)
            chatSearchPages[Triple(42L, "", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(oldLink), 99)
            chatSearchPages[Triple(42L, "needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(oldHit), 99)
        }
        val gateway = TdGateway("fixture-profile-and-scoped-concealment", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hidden(raw: String) = onAllNodesWithText(raw, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
            onAllNodesWithContentDescription(raw, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.chatSearchIdentityVerified.value && exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatHeaderOverflow") && exists("chatTimeline") }
            onNodeWithTag("chatHeaderOverflow").performClick()
            onNodeWithTag("chatOverflowProfile").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("workspaceCompactProfile") && exists("profileMediaTab-Links") }
            onNodeWithTag("profileMediaTab-Links").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("profileMediaRow-100") }
            onNodeWithTag("profileMediaRow-100", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .assert(hasAnyDescendant(hasText(url)))
            fun linkPages() = native.requestsOf("searchChatMessages").count {
                it["filter"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "searchMessagesFilterUrl"
            }
            val pagesBefore = linkPages()
            val concealedLink = formattingTextContent(url, listOf(
                formattingEntity(0, url.length, "textEntityTypeUrl"),
                formattingEntity(0, url.length, "textEntityTypeSpoiler"),
            ))
            native.chatHistories[42] = mutableListOf(tdMessageBase(100, 42, concealedLink), oldHit)
            native.emitFormattingContent(42, 100, concealedLink)
            waitUntil(timeoutMillis = 8_000) { hidden(url) && exists("profileMediaRow-100") }
            assertEquals(pagesBefore, linkPages(),
                "Concealing one cached title must not reload the shared-media tab")
            onNodeWithTag("profileMediaRow-100").assertIsDisplayed()
            onNodeWithContentDescription("Поиск").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchQuery") }
            onNodeWithTag("chatSearchQuery").performTextInput("needle")
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchResult-101") && !hidden(snippet) }
            val concealedHit = formattingTextContent(snippet, listOf(
                formattingEntity(0, snippet.length, "textEntityTypeSpoiler"),
            ))
            native.chatHistories[42] = mutableListOf(tdMessageBase(100, 42, concealedLink), tdMessageBase(101, 42, concealedHit))
            native.emitFormattingContent(42, 101, concealedHit)
            waitUntil(timeoutMillis = 8_000) { hidden(snippet) && exists("chatSearchResult-101") }
            onNodeWithTag("chatSearchQuery").assertTextContains("needle")
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun cachedTimelineMasksEarlyReceiptWithoutTimelineOrHistoryEvents(): Unit = runDesktopComposeUiTest(390, 844) {
        val raw = "formerly visible timeline body"
        val ordinary = "unrelated timeline body"
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Timeline preview"
            chatHistories[42] = mutableListOf(tdMessageBase(100, 42, tdTextContent(raw)),
                tdMessageBase(101, 42, tdTextContent(ordinary)))
        }
        val real = TdGateway("fixture-timeline-concealment", native, GhostModeController())
        // Deliberately drop the ordinary refresh/edit events as can happen
        // while a UI collector is absent. Only actual native receipt state is live.
        val gateway = object : Telegram by real, PreviewConcealmentSource by real {
            override val changedChats = kotlinx.coroutines.flow.emptyFlow<Long>()
            override val changedTimelineRows = kotlinx.coroutines.flow.emptyFlow<TimelineEdited>()
        }
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun hasText(value: String) = onAllNodesWithText(value, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithTag("chatListRow-42", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { hasText(raw) && hasText(ordinary) }
            val requestsBefore = native.requestsOf("getChatHistory").size
            native.emitFormattingContent(42, 100, formattingTextContent(raw, listOf(
                formattingEntity(0, raw.length, "textEntityTypeSpoiler"),
            )))
            waitUntil(timeoutMillis = 8_000) { !hasText(raw) && hasText(CONCEALED_MESSAGE_TEXT) }
            assertTrue(hasText(ordinary))
            assertTrue(onAllNodesWithContentDescription(raw, substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty())
            assertEquals(requestsBefore, native.requestsOf("getChatHistory").size)
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { real.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

}
