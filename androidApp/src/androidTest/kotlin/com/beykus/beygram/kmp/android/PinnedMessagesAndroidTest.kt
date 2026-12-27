package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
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

    @Test fun compactPinnedPreviewShowsExplicitContextAndDoesNotReplaceComposer() = with(compose) {
        val fixture = MobilePinFixture()
        setContent { App(fixture, enableNotifications = false) }
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatListRow-42").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("pinnedPreview").fetchSemanticsNodes().isNotEmpty() }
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
