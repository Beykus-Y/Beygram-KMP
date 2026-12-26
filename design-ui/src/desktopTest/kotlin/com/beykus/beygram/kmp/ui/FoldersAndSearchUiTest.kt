package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchLabels
import com.beykus.beygram.kmp.ui.folders.FolderTabsBar
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import com.beykus.beygram.kmp.ui.folders.UiFolderTabLabels
import com.beykus.beygram.kmp.ui.search.GlobalSearchPane
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchActions
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchFilter
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchState
import com.beykus.beygram.kmp.ui.search.UiSearchCategory
import com.beykus.beygram.kmp.ui.search.UiSearchChatResult
import com.beykus.beygram.kmp.ui.search.UiSearchChatType
import com.beykus.beygram.kmp.ui.search.UiSearchMediaKind
import com.beykus.beygram.kmp.ui.search.UiSearchMessageResult
import com.beykus.beygram.kmp.ui.search.UiSearchPeriod
import com.beykus.beygram.kmp.ui.search.UiSearchSourceStatus
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class FoldersAndSearchUiTest {

    @Test
    fun folderTabsBarSwitchesSelectionAndShowsUnreadBadges() = runDesktopComposeUiTest(600, 120) {
        var selected by mutableStateOf<Int?>(null)
        val tabs = listOf(
            UiChatFolderTab(id = null, title = "All", isMain = true),
            UiChatFolderTab(id = 10, title = "Work", unreadCount = 3),
            UiChatFolderTab(id = 20, title = "News", unreadCount = 120),
        )
        setContent {
            BeyGramTheme {
                FolderTabsBar(
                    tabs = tabs,
                    selectedFolderId = selected,
                    onSelectFolder = { selected = it },
                    labels = UiFolderTabLabels.Russian,
                )
            }
        }
        onNodeWithText("All").assertIsDisplayed()
        onNodeWithText("Work").assertIsDisplayed()
        onNodeWithText("3").assertIsDisplayed()
        onNodeWithText("99+").assertIsDisplayed()

        onNodeWithText("Work").performClick()
        runOnIdle { assertEquals(10, selected) }

        onNodeWithText("All").performClick()
        runOnIdle { assertEquals(null, selected) }
    }

    @Test
    fun globalSearchPaneDisplaysSectionsFiltersAndHandlesActions() = runDesktopComposeUiTest(440, 820) {
        var state by mutableStateOf(
            UiGlobalSearchState(
                query = "",
                recentChats = listOf(UiSearchChatResult(1L, "Recent Studio")),
            )
        )
        var openedChat: Long? = null
        var openedMessage: Pair<Long, Long>? = null
        var loadedMoreMessages = 0

        var style by mutableStateOf(BeyGramStyle.Material)
        setContent {
            BeyGramTheme(style = style) {
                GlobalSearchPane(
                    state = state,
                    actions = UiGlobalSearchActions(
                        onQueryChange = { q ->
                            state = state.copy(
                                query = q,
                                chats = listOf(UiSearchChatResult(2L, "Design Team", isGroup = true)),
                                publicChats = listOf(UiSearchChatResult(3L, "BeyGram Channel", isChannel = true, isPublic = true)),
                                messages = listOf(
                                    UiSearchMessageResult(
                                        chatId = 2L,
                                        messageId = 99L,
                                        chatTitle = "Design Team",
                                        senderName = "Alice",
                                        preview = "Hello design world",
                                        mediaLabel = "Photo",
                                    )
                                ),
                                messagesStatus = UiSearchSourceStatus(hasMore = true),
                            )
                        },
                        onSelectCategory = { state = state.copy(category = it) },
                        onFilterChange = { state = state.copy(filter = it) },
                        onToggleFiltersExpanded = { state = state.copy(filtersExpanded = !state.filtersExpanded) },
                        onOpenChat = { openedChat = it.id },
                        onOpenMessage = { cid, mid -> openedMessage = cid to mid },
                        onLoadMoreMessages = { loadedMoreMessages++ },
                    ),
                    labels = UiGlobalSearchLabels.English,
                )
            }
        }

        for (candidate in BeyGramStyle.entries) {
            runOnIdle { style = candidate }
            onNodeWithText("Recent Studio").assertIsDisplayed()
        }
        onNode(hasSetTextAction()).performTextInput("design")
        onAllNodesWithText("Design Team")[0].assertIsDisplayed()
        onNodeWithText("BeyGram Channel").assertIsDisplayed()
        onNodeWithText("Hello design world").assertIsDisplayed()

        onNodeWithText("Filters ▼").performClick()
        onNodeWithText("Files").performClick()
        onNodeWithText("Groups").performClick()
        onNodeWithText("Past week").performClick()
        runOnIdle {
            assertEquals(
                UiGlobalSearchFilter(UiSearchMediaKind.Files, UiSearchChatType.Group, UiSearchPeriod.Week),
                state.filter,
            )
        }

        onNodeWithText("Messages").performClick()
        runOnIdle { assertEquals(UiSearchCategory.Messages, state.category) }

        onNodeWithText("Show more").performClick()
        runOnIdle { assertEquals(1, loadedMoreMessages) }

        onNodeWithText("Hello design world").performClick()
        runOnIdle { assertEquals(2L to 99L, openedMessage) }

        onNodeWithText("All").performClick()
        onAllNodesWithText("Design Team")[0].performClick()
        runOnIdle { assertEquals(2L, openedChat) }
    }

    @Test
    fun searchFieldEnterSubmitsSearchAndEscClearsThenCloses() = runDesktopComposeUiTest(460, 760) {
        var state by mutableStateOf(
            UiGlobalSearchState(
                query = "design",
                chats = listOf(UiSearchChatResult(2L, "Design Team", isGroup = true)),
            )
        )
        var submitted = 0
        var closed = 0
        setContent {
            BeyGramTheme {
                GlobalSearchPane(
                    state = state,
                    actions = UiGlobalSearchActions(
                        onQueryChange = { q -> state = state.copy(query = q) },
                        onSelectCategory = {},
                        onFilterChange = {},
                        onToggleFiltersExpanded = {},
                        onOpenChat = {},
                        onOpenMessage = { _, _ -> },
                        onOpenPublicChat = {},
                        onLoadMoreChats = {},
                        onLoadMoreMessages = {},
                        onRetryChats = {},
                        onRetryPublic = {},
                        onRetryMessages = {},
                        onSubmitSearch = { submitted++ },
                        onClose = { closed++ },
                    ),
                )
            }
        }
        onNodeWithTag("globalSearchField").performTextInput("!")
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Enter) }
        runOnIdle { assertEquals(1, submitted) }

        // First Esc clears the query once it is non-empty.
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Escape) }
        runOnIdle { assertEquals("", state.query) }
        // Second Esc on an empty field closes search.
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Escape) }
        runOnIdle { assertEquals(1, closed) }
    }

    @Test
    fun searchFieldEnterOpensFirstResultWhenNoSubmitHandlerIsProvided() = runDesktopComposeUiTest(460, 760) {
        var openedChat: Long? = null
        var openedMessage: Pair<Long, Long>? = null
        var state by mutableStateOf(
            UiGlobalSearchState(
                query = "design",
                chats = listOf(UiSearchChatResult(2L, "Design Team", isGroup = true)),
                messages = listOf(
                    UiSearchMessageResult(
                        chatId = 9L, messageId = 99L, chatTitle = "Other",
                        senderName = "Alice", preview = "Hello design", mediaLabel = null,
                    ),
                ),
            )
        )
        setContent {
            BeyGramTheme {
                GlobalSearchPane(
                    state = state,
                    actions = UiGlobalSearchActions(
                        onQueryChange = { q -> state = state.copy(query = q) },
                        onSelectCategory = {},
                        onFilterChange = {},
                        onToggleFiltersExpanded = {},
                        onOpenChat = { openedChat = it.id },
                        onOpenMessage = { cid, mid -> openedMessage = cid to mid },
                        onOpenPublicChat = {},
                        onLoadMoreChats = {},
                        onLoadMoreMessages = {},
                        onRetryChats = {},
                        onRetryPublic = {},
                        onRetryMessages = {},
                    ),
                )
            }
        }
        onNodeWithTag("globalSearchField").performTextInput("!")
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Enter) }
        runOnIdle {
            assertEquals(2L, openedChat)
            assertEquals(null, openedMessage)
        }
    }
}
