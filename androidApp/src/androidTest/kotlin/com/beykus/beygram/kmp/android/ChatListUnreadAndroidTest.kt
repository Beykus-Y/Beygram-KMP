package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.folders.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChatListUnreadAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactManualUnreadUsesScopedActionAndIndependentDot() = with(compose) {
        val fixture = MobileUnreadFixture()
        setContent { App(fixture, enableNotifications = false) }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-22") && exists("compactListMarkedUnread-33") }
        onNodeWithTag("compactListMarkedUnread-22", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithContentDescription("Непрочитанных: 3").assertIsDisplayed()
        onNodeWithTag("chatListMarkUnread-22", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("chatListRow-22").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 8_000) { exists("chatListMarkUnread-22") }
        runOnIdle { assertTrue(fixture.writes.isEmpty()) }
        onNodeWithText("Не прочитано").assertIsDisplayed()
        onNodeWithTag("chatListMarkUnread-22", useUnmergedTree = true).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 8_000) { exists("compactListMarkedUnread-22") && !exists("chatListMarkUnread-22") }
        runOnIdle {
            assertEquals(listOf(22L), fixture.writes)
            assertEquals(0, fixture.activeChats.value.first { it.id == 22L }.unreadCount)
            assertEquals(0, fixture.opened)
        }
        onNodeWithTag("compactListMarkedUnread-22", useUnmergedTree = true).assertIsDisplayed()
        val bitmap = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        try {
            File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
                "compact-chat-mark-unread-android.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }

        onNodeWithTag("chatListRow-22").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 8_000) { exists("compactListActions-22") }
        onNodeWithTag("chatListMarkUnread-22", useUnmergedTree = true).assertDoesNotExist()
        runOnIdle { assertEquals(listOf(22L), fixture.writes) }
    }
}

/** UI contract fixture; native protocol/identity is exercised separately by ChatListUnreadNativeTest. */
private class MobileUnreadFixture : Telegram, ChatFoldersGateway, ChatArchiveGateway, ChatListUnreadGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val activeChatList = MutableStateFlow<ChatListFilterTarget>(ChatListFilterTarget.Main)
    override val activeChats = MutableStateFlow(listOf(
        FolderChatItem(22, "Анна Смирнова", lastMessage = "Увидимся завтра?", order = 30L, lastMessageTime = "12:41"),
        FolderChatItem(33, "Работа", lastMessage = "Новые макеты", order = 20L, isMarkedAsUnread = true, lastMessageTime = "12:30"),
        FolderChatItem(44, "Новости", lastMessage = "Новые сообщения", order = 10L, unreadCount = 3, lastMessageTime = "11:00"),
    ))
    override val mainLoadState = MutableStateFlow(ChatFolderLoadState(hasMore = false, loadedOnce = true))
    override val archivedChats = MutableStateFlow<List<FolderChatItem>>(emptyList())
    override val archiveLoadState = MutableStateFlow(ChatFolderLoadState(hasMore = false, loadedOnce = true))
    override val archiveIdentityVerified = MutableStateFlow(true)
    override val archiveOwnerRevision = MutableStateFlow(1L)
    override val archivePendingMoves = MutableStateFlow<Set<Long>>(emptySet())
    override val archiveReconciliationError = MutableStateFlow(false)
    override val chatListUnreadPending = MutableStateFlow<Set<Long>>(emptySet())
    val writes = mutableListOf<Long>()
    var opened = 0

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = activeChats.value.map { ChatRow(it.id, it.title) }
    override suspend fun open(chat: Long) { opened++ }
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> {
        activeChatList.value = target
        return Result.success(Unit)
    }
    override suspend fun openArchiveSession(ownerRevision: Long): ChatArchiveSession? = null
    override suspend fun markChatListUnread(
        ownerRevision: Long, target: ChatListFilterTarget, chatId: Long, canDispatch: () -> Boolean,
    ): Result<Unit> = runCatching {
        check(archiveIdentityVerified.value && ownerRevision == archiveOwnerRevision.value && target == activeChatList.value && canDispatch())
        check(activeChats.value.any { it.id == chatId && it.unreadCount == 0 && !it.isMarkedAsUnread })
        writes += chatId
        activeChats.value = activeChats.value.map { if (it.id == chatId) it.copy(isMarkedAsUnread = true) else it }
    }
}
