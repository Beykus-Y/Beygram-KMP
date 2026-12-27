package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.search.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatSearchAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun compactChatSearchUsesScopedResultsAndRestoresLatest(): Unit = with(compose) {
        val gateway = MobileChatSearchFixture()
        setContent { App(gateway, enableNotifications = false) }
        onNodeWithTag("chatListRow-22").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Latest Android fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Поиск по сообщениям").assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatSearchQuery", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatSearchQuery").performTextInput("needle")
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatSearchResult-7").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatSearchResult-6").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Сообщение недоступно или уже удалено").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatSearchQuery").assertIsDisplayed()
        onNodeWithTag("chatSearchResult-7").performClick()
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("chatSearchLatest").fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithText("Old target in Android").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Old target in Android").assertIsDisplayed()
        onNodeWithText("Latest Android fixture").assertDoesNotExist()
        onNodeWithTag("composerField").assertIsNotEnabled()
        runOnIdle {
            assertEquals(listOf(22L to "needle"), gateway.queries)
            assertEquals(listOf(6L, 7L), gateway.targets)
        }
        onNodeWithTag("chatSearchLatest").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Latest Android fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Latest Android fixture").assertIsDisplayed()
        onNodeWithTag("chatSearchLatest").assertDoesNotExist()
        onNodeWithTag("composerField").assertIsEnabled()

        // Repeat via a media filter (no keyboard); physical Android Back must
        // take the same safe Latest route instead of leaving or exiting.
        onNodeWithContentDescription("Поиск по сообщениям").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatSearchFilter").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatSearchFilter").performClick()
        onNodeWithText("Фото и видео").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("chatSearchResult-7").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("chatSearchResult-7").performClick()
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("chatSearchLatest").fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithText("Old target in Android").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("composerField").assertIsNotEnabled()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Latest Android fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Latest Android fixture").assertIsDisplayed()
        onNodeWithTag("chatSearchLatest").assertDoesNotExist()
        onNodeWithTag("workspaceCompactNavigation").assertDoesNotExist()
        onNodeWithTag("composerField").assertIsEnabled()
    }
}

private class MobileChatSearchFixture : Telegram, ChatSearchGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val chatSearchIdentityVerified = MutableStateFlow(true)
    override val chatSearchOwnerRevision = MutableStateFlow(1L)
    val queries = mutableListOf<Pair<Long, String>>()
    val targets = mutableListOf<Long>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(22, "Selected Android fixture"), ChatRow(33, "Other Android fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(TextRow(100, "Latest Android fixture", false))
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun openChatSearch(chatId: Long): ChatSearchSession {
        val requestedChat = chatId
        return object : ChatSearchSession {
            override val chatId = requestedChat
            override val ownerRevision = chatSearchOwnerRevision.value
            override fun isCurrent() = chatSearchIdentityVerified.value && ownerRevision == chatSearchOwnerRevision.value
            override suspend fun search(criteria: ChatSearchCriteria, fromMessageId: Long): ChatSearchPage {
                queries += chatId to criteria.query
                return ChatSearchPage(listOf(ChatSearchHit(chatId, 6, "Missing result", 0),
                    ChatSearchHit(chatId, 7, "Old target in Android", 0)), 0, 2)
            }
            override suspend fun window(messageId: Long): ChatSearchWindow? {
                targets += messageId
                if (messageId == 6L) return null
                return ChatSearchWindow(chatId, messageId, HistoryPage(listOf(TextRow(5, "Older neighbor", false),
                    TextRow(7, "Old target in Android", false), TextRow(8, "Newer neighbor", false))))
            }
        }
    }
}
