package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.folders.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatArchiveAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactArchiveViewLoadsAndMovesChatsThroughGateway() = with(compose) {
        val fixture = MobileArchiveFixture()
        setContent { App(fixture, enableNotifications = false) }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        waitUntil(timeoutMillis = 8_000) { exists("archiveNav") && exists("chatListRow-22") }
        onNodeWithTag("chatListRow-33").assertDoesNotExist()
        onNodeWithTag("archiveNav").assertIsDisplayed().performClick()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-33") }
        onNodeWithTag("archiveMove-33").assertDoesNotExist()
        onNodeWithTag("chatListRow-22").assertDoesNotExist()
        // Actual Back on the archive list exits without a native move,
        // new archive page or change to the selected Main list.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && !exists("chatListRow-33") }
        runOnIdle {
            assertEquals(1, fixture.archiveLoads)
            assertEquals(emptyList<Pair<Long, Boolean>>(), fixture.moves)
            assertEquals(ChatListFilterTarget.Main, fixture.activeChatList.value)
        }
        onNodeWithTag("archiveNav").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-33") }
        onNodeWithTag("chatListRow-33").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 8_000) { exists("archiveMove-33") }
        onNodeWithText("Вернуть").assertIsDisplayed()
        // Opening the real action menu must not itself move anything.
        runOnIdle { assertEquals(emptyList<Pair<Long, Boolean>>(), fixture.moves) }
        onNodeWithTag("archiveMove-33", useUnmergedTree = true).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 8_000) { !exists("chatListRow-33") }
        onNodeWithTag("archiveNav").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-33") && exists("chatListRow-22") }
        onNodeWithTag("archiveMove-22").assertDoesNotExist()
        onNodeWithTag("chatListRow-22").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 8_000) { exists("archiveMove-22") }
        onNodeWithText("В архив").assertIsDisplayed()
        onNodeWithTag("archiveMove-22", useUnmergedTree = true).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 8_000) { !exists("chatListRow-22") }
        onNodeWithTag("archiveNav").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && !exists("chatListRow-33") }
        runOnIdle {
            assertEquals(1, fixture.archiveLoads)
            assertEquals(listOf(33L to false, 22L to true), fixture.moves)
            assertEquals(ChatListFilterTarget.Main, fixture.activeChatList.value)
        }
    }
}

private class MobileArchiveFixture : Telegram, ChatFoldersGateway, ChatArchiveGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val activeChatList = MutableStateFlow<ChatListFilterTarget>(ChatListFilterTarget.Main)
    override val activeChats = MutableStateFlow(listOf(FolderChatItem(22, "Main Android fixture", order = 20L)))
    override val mainLoadState = MutableStateFlow(ChatFolderLoadState(hasMore = false, loadedOnce = true))
    override val archivedChats = MutableStateFlow<List<FolderChatItem>>(emptyList())
    override val archiveLoadState = MutableStateFlow(ChatFolderLoadState())
    override val archiveIdentityVerified = MutableStateFlow(true)
    override val archiveOwnerRevision = MutableStateFlow(1L)
    override val archivePendingMoves = MutableStateFlow<Set<Long>>(emptySet())
    override val archiveReconciliationError = MutableStateFlow(false)
    val moves = mutableListOf<Pair<Long, Boolean>>()
    var archiveLoads = 0

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = activeChats.value.map { ChatRow(it.id, it.title) }
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> {
        activeChatList.value = target
        return Result.success(Unit)
    }

    override suspend fun openArchiveSession(ownerRevision: Long): ChatArchiveSession? {
        if (ownerRevision != archiveOwnerRevision.value || !archiveIdentityVerified.value) return null
        return object : ChatArchiveSession {
            override fun isCurrent() = archiveIdentityVerified.value && ownerRevision == archiveOwnerRevision.value
            override suspend fun loadMore(limit: Int): Result<Unit> {
                check(isCurrent())
                archiveLoads++
                archivedChats.value = listOf(FolderChatItem(33, "Archived Android fixture", order = 30L,
                    archivePosition = FolderChatPosition(30L, false)))
                archiveLoadState.value = ChatFolderLoadState(hasMore = false, loadedOnce = true)
                return Result.success(Unit)
            }
            override suspend fun retryPendingMoves() = Result.success(Unit)
            override suspend fun setArchived(chatId: Long, archived: Boolean): Result<Unit> {
                check(isCurrent())
                moves += chatId to archived
                if (archived) {
                    val item = activeChats.value.single { it.id == chatId }
                    activeChats.value = activeChats.value.filterNot { it.id == chatId }
                    archivedChats.value = archivedChats.value + item.copy(archivePosition = FolderChatPosition(40L, false))
                } else {
                    val item = archivedChats.value.single { it.id == chatId }
                    archivedChats.value = archivedChats.value.filterNot { it.id == chatId }
                    activeChats.value = activeChats.value + item.copy(archivePosition = null)
                }
                return Result.success(Unit)
            }
        }
    }
}
