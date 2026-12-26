package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.search.ChatSearchGateway
import com.beykus.beygram.kmp.search.ChatSearchSession
import com.beykus.beygram.kmp.search.ChatSearchCriteria
import com.beykus.beygram.kmp.search.ChatSearchPage
import com.beykus.beygram.kmp.search.ChatSearchHit
import com.beykus.beygram.kmp.search.ChatSearchWindow

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.search.GlobalMessageSearchPage
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchPage
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DesktopDrawerSearchTest {

    @Test
    fun readyToReadyEpochChangeDropsOldProfileAndLoadsNewIdentity() = runDesktopComposeUiTest(1280, 800) {
        val gateway = DrawerSearchFixture()
        setContent { App(gateway) }
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithText("Inbox fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        onNodeWithText("Алексей Смирнов").assertIsDisplayed()
        onNodeWithText("@alex_smirnov").assertIsDisplayed()

        // Same native Ready login; only the identity generation changes.
        val next = CompletableDeferred<SelfProfile>()
        runOnIdle {
            gateway.profileGate = next
            gateway.authEpoch.value++
            assertEquals(LoginStep.Ready, gateway.login.value)
        }
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithTag("sideDrawer").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        onNodeWithTag("sideDrawer").assertIsDisplayed()
        onNodeWithText("Алексей Смирнов").assertDoesNotExist()
        onNodeWithText("@alex_smirnov").assertDoesNotExist()

        next.complete(SelfProfile("Новая сессия", phone = "+70000000002"))
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithText("Новая сессия").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Новая сессия").assertIsDisplayed()
        onNodeWithText("+70000000002").assertIsDisplayed()
        onNodeWithText("@alex_smirnov").assertDoesNotExist()
    }

    @Test
    fun burgerOpens280dpDrawerWithProfileMenuAndNightSwitchWhileGearOpensSettings() = runDesktopComposeUiTest(1280, 800) {
        val gateway = DrawerSearchFixture()
        val store = object : AppearanceStore {
            var record: String? = "1:Dark:Material"
            override fun read(): String? = record
            override fun write(record: String) { this.record = record }
        }
        setContent { App(gateway, appearanceStore = store) }
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithText("Inbox fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("sideDrawer").assertDoesNotExist()

        // Top burger opens the navigation drawer, not Settings.
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("sideDrawer").assertIsDisplayed()
        val drawerBounds = onNodeWithTag("sideDrawer").fetchSemanticsNode().boundsInRoot
        assertEquals(280f, drawerBounds.width, 1f, "Side drawer must be 280dp wide")
        assertEquals(0f, drawerBounds.left, 1f, "Side drawer must slide from the left edge")
        onNodeWithText("Алексей Смирнов").assertIsDisplayed()
        onNodeWithText("@alex_smirnov").assertIsDisplayed()
        listOf("Избранное", "Контакты", "Музыка", "Оформление", "Настройки").forEach {
            onNodeWithText(it).assertIsDisplayed()
        }
        onNodeWithTag("drawerNightTheme").assertIsDisplayed()
        assertTrue(onAllNodesWithText("Ghost Mode & Chat Memory").fetchSemanticsNodes().isEmpty())

        // Quick night-theme switch persists the light mode and back.
        onNodeWithTag("drawerNightTheme").performClick()
        waitForIdle()
        runOnIdle { assertEquals("1:Light:Material", store.record) }
        onNodeWithText("Светлое оформление").assertIsDisplayed()
        onNodeWithTag("drawerNightTheme").performClick()
        waitForIdle()
        runOnIdle { assertEquals("1:Dark:Material", store.record) }

        // Contacts item opens the contacts pane; selecting a contact opens its chat.
        onNodeWithTag("drawerItemContacts").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("sideDrawer").assertDoesNotExist()
        onNodeWithTag("contactsPane").assertIsDisplayed()
        onNodeWithText("Контакты").assertIsDisplayed()
        onNodeWithText("Мама").performClick()
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithText("История чата Мама").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("contactsPane").assertDoesNotExist()

        // Saved item selects the Saved Messages chat.
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("drawerItemSaved").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithText("История избранного").fetchSemanticsNodes().isNotEmpty()
        }

        // Bottom gear still opens Settings (not the drawer).
        onNodeWithContentDescription("Настройки").performClick()
        waitForIdle()
        onNodeWithTag("sideDrawer").assertDoesNotExist()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithText("Уведомления").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Готово").performClick()
        waitForIdle()
    }

    @Test
    fun enterInGlobalListSearchAndScopedChatSearchNavigateAndEscClearsGlobalSearch() = runDesktopComposeUiTest(1280, 800) {
        val gateway = DrawerSearchFixture()
        setContent { App(gateway) }
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithText("Inbox fixture").fetchSemanticsNodes().isNotEmpty() }

        // List search: type + Enter runs the search immediately and opens the first result.
        onNodeWithContentDescription("Поиск").performClick()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("globalSearchField").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("globalSearchField").performTextInput("result")
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithText("Enter opened the first result").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("globalSearchField").assertDoesNotExist()
        runOnIdle {
            assertTrue("result" in gateway.chatQueries)
            assertTrue(77L in gateway.opened)
        }

        // Chat-header search is scoped to the currently opened chat, not a second
        // global query. Selecting the result loads the real historical window.
        onNodeWithContentDescription("Поиск по сообщениям").assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("chatSearchQuery").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("chatSearchQuery").performTextInput("again")
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithTag("chatSearchResult-771").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("chatSearchResult-771").performClick()
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithTag("chatSearchPane").fetchSemanticsNodes().isEmpty() &&
                onAllNodesWithText("Scoped search context").fetchSemanticsNodes().isNotEmpty()
        }
        runOnIdle {
            assertEquals(listOf(77L to "again"), gateway.inChatQueries)
            assertTrue(gateway.chatQueries.none { it.contains("again") }, "chat lookup must not invoke global search")
        }
        onNodeWithTag("chatSearchLatest").performClick()
        waitUntil(timeoutMillis = 4_000) {
            onAllNodesWithText("Enter opened the first result").fetchSemanticsNodes().isNotEmpty()
        }

        // Esc clears a non-empty global search query, then a second Esc closes search.
        onNodeWithContentDescription("Поиск").performClick()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("globalSearchField").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("globalSearchField").performTextInput("draft")
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertTrue(onAllNodesWithText("draft").fetchSemanticsNodes().isEmpty(), "Esc must clear the search query")
        onNodeWithTag("globalSearchField").assertIsDisplayed()
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("globalSearchField").assertDoesNotExist()
        onNodeWithContentDescription("Поиск").assertIsDisplayed()
    }
}

private class DrawerSearchFixture : Telegram, GlobalSearchGateway, ChatSearchGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val authEpoch = MutableStateFlow(0L)
    var profileGate: CompletableDeferred<SelfProfile>? = null
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val opened = mutableListOf<Long>()
    val chatQueries = mutableListOf<String>()
    val inChatQueries = mutableListOf<Pair<Long, String>>()
    override val chatSearchIdentityVerified = MutableStateFlow(true)
    override val chatSearchOwnerRevision = authEpoch

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(
        ChatRow(22, "Inbox fixture"),
        ChatRow(33, "Saved Messages fixture"),
        ChatRow(44, "Мама"),
    )
    override suspend fun selfProfile() = profileGate?.await() ?: SelfProfile("Алексей Смирнов", "alex_smirnov", "+7 900 123-45-67")
    override suspend fun open(chat: Long) { opened += chat }
    override suspend fun history(chat: Long): List<TextRow> = when (chat) {
        33L -> listOf(TextRow(330, "История избранного", false))
        44L -> listOf(TextRow(440, "История чата Мама", false))
        77L -> listOf(TextRow(770, "Enter opened the first result", false))
        else -> listOf(TextRow(220, "Inbox history fixture", false))
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}

    override suspend fun openChatSearch(chatId: Long): ChatSearchSession {
        val requestedChat = chatId
        val owner = authEpoch.value
        return object : ChatSearchSession {
            override val chatId = requestedChat
            override val ownerRevision = owner
            override fun isCurrent() = owner == authEpoch.value
            override suspend fun search(criteria: ChatSearchCriteria, fromMessageId: Long): ChatSearchPage {
                inChatQueries += requestedChat to criteria.query
                return ChatSearchPage(listOf(ChatSearchHit(requestedChat, 771, "Scoped result", 0)), 0, 1)
            }
            override suspend fun window(messageId: Long): ChatSearchWindow? =
                if (requestedChat == 77L && messageId == 771L)
                    ChatSearchWindow(requestedChat, messageId, HistoryPage(listOf(TextRow(771, "Scoped search context", false))))
                else null
        }
    }

    override suspend fun searchGlobalChats(
        query: String,
        limit: Int,
    ): Result<GlobalSearchPage<GlobalSearchChatItem>> {
        chatQueries += query
        return Result.success(
            GlobalSearchPage(
                items = listOf(GlobalSearchChatItem(77, "Найденный чат", subtitle = "@found_chat")),
                totalCount = 1,
            ),
        )
    }

    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> = Result.success(GlobalMessageSearchPage(emptyList(), emptyMap(), ""))

    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        Result.success(GlobalSearchPage(emptyList(), 0))
}
