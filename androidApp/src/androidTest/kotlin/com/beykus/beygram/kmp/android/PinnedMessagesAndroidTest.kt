package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.pinned.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PinnedMessagesAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactPinnedPreviewShowsExplicitContextAndDoesNotReplaceComposer(): Unit = with(compose) {
        val fixture = MobilePinFixture()
        setContent { App(fixture, enableNotifications = false) }
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatListRow-42").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedPreview").fetchSemanticsNodes().isNotEmpty() }
        // Pins remain a separate strip below the new compact header; its 320dp
        // geometry, real text layout, full-width feed and action targets survive.
        val header = onNodeWithTag("chatHeader", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val preview = onNodeWithTag("pinnedPreview", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val all = onNodeWithTag("pinnedListOpen", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val feed = onNodeWithTag("chatTimeline", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val root = onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Pin strip must not take width from the chat timeline", feed.width >= root.width * 0.90f)
        assertTrue("Pin content is placed below the chat header", minOf(preview.top,all.top) >= header.bottom - 0.5f)
        assertTrue("Pin actions precede the timeline", maxOf(preview.bottom,all.bottom) <= feed.top + 0.5f)
        val minHitPx = 48f * activity.resources.displayMetrics.density
        for (hit in listOf(preview,all)) assertTrue("Pin action target must remain at least 48dp: $hit",
            hit.width >= minHitPx - 0.5f && hit.height >= minHitPx - 0.5f)
        for (tag in listOf("chatHeaderTitle","chatHeaderStatus")) {
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> check(action(layouts)) }
            assertTrue("Pin strip must not regress compact header label fit: $tag",
                layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        runOnIdle { assertTrue(fixture.contexts.isEmpty()) }
        onNodeWithTag("pinnedPreview").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedContextTarget").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("pinnedContextTarget").assertIsDisplayed()
        onNode(hasText("Earlier pinned fixture") and hasAnyAncestor(hasTestTag("pinnedContextTarget")), useUnmergedTree = true).assertIsDisplayed()
        runOnIdle { assertEquals(listOf(8L), fixture.contexts) }
        onNodeWithTag("pinnedContextClose").performClick()
        onNodeWithText("Latest message fixture").assertIsDisplayed()
        onNodeWithTag("composerField").assertIsDisplayed()
        onNodeWithTag("pinnedListOpen").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedRow-8").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("pinnedRow-8").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedContextTarget").fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { assertEquals(listOf(8L, 8L), fixture.contexts) }
        // Native Back dismisses the explicit read-only context, not the current
        // live chat; the compact root Back handler must not eat modal Back.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedContextTarget").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("composerField").assertIsDisplayed()
        onNodeWithTag("pinnedPreview").assertIsDisplayed()
        onNodeWithTag("pinnedPreview").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedContextTarget").fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { assertEquals(listOf(8L, 8L, 8L), fixture.contexts) }
        // Duplicate Ready / switch: old modal and preview must disappear, independently of numeric chat.
        runOnIdle { fixture.pinnedOwner.value = null; fixture.pinnedOwnerRevision.value++ }
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedContextTarget").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("pinnedPreview").assertDoesNotExist()
    }
}

private class MobilePinFixture : Telegram, PinnedMessagesGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val pinnedOwner = MutableStateFlow<Long?>(99L)
    override val pinnedOwnerRevision = MutableStateFlow(1L)
    val contexts = mutableListOf<Long>()
    private val row = PinnedRow(8, "Earlier pinned fixture", false, true)
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(42, "Fixture chat"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(TextRow(101, "Latest message fixture", false))
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("No send permitted")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun openPinnedMessages(chatId: Long, ownerRevision: Long): PinnedMessagesSession? {
        if (pinnedOwner.value == null || ownerRevision != pinnedOwnerRevision.value) return null
        return object : PinnedMessagesSession {
            override val chatId = chatId
            override val revision = MutableStateFlow(0L)
            private var closed = false
            override fun isCurrent() = !closed && pinnedOwner.value == 99L && pinnedOwnerRevision.value == ownerRevision
            override fun isRevisionCurrent(version: Long) = isCurrent() && revision.value == version
            override suspend fun page(fromId: Long, query: String) = PinnedPage(listOf(row), 0L)
            override suspend fun context(messageId: Long): PinnedContext? {
                if (!isCurrent() || messageId != row.id) return null
                contexts += messageId
                return PinnedContext(messageId, listOf(row, PinnedRow(9, "Nearby message fixture", false, false)))
            }
            override suspend fun inspect(messageId: Long): PinTarget? = null
            override suspend fun setPinned(target: PinTarget) = error("No write permitted")
            override suspend fun close() { closed = true }
        }
    }
}
