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
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Offline screenshot proof of the actual App and native folder bridge at the
 * configured emulator viewport, with synthetic labels from Android 0.0.9.0
 * StyleMatrixScreenshotTest.SampleChats. No account or real message data.
 */
@RunWith(AndroidJUnit4::class)
class CompactChatListProofAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun originalLikeCompactListLightAndRealFolderSelection() = proof("Light")
    @Test fun originalLikeCompactListDarkAndRealFolderSelection() = proof("Dark")

    @OptIn(ExperimentalTestApi::class)
    private fun proof(mode: String): Unit = with(compose) {
        val gateway = OriginalListFixture()
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:$mode:LiquidGlass"
            override fun write(record: String) {}
        }
        setContent { App(gateway, appearanceStore = appearance, enableNotifications = false) }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        waitUntil(timeoutMillis = 8_000) {
            exists("compactChatListTitle") && exists("compactFolderTab-main") && exists("chatListRow-1")
        }
        // A semantics-ready route can precede the submitted display frame.
        // Match the proven compact #61 capture: draw the actual Compose root
        // and copy its rendered pixels, not a stale UiAutomation display frame.
        waitForIdle()
        onNodeWithTag("compactChatListTitle").assertIsDisplayed()
        onNodeWithTag("compactFolderTab-main").assertIsDisplayed()
        onNodeWithTag("chatListRow-1").assertIsDisplayed()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bitmap = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        try {
            File(instrument.targetContext.filesDir, "compact-chat-original-list-${mode.lowercase()}.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }

        onNodeWithTag("compactChatListTitle").assertTextEquals("Сообщения")
        onNodeWithTag("compactFolderTab-main").assertIsSelected()
        onNodeWithTag("compactFolderTab-10").assertIsDisplayed().assertIsNotSelected()
        onNodeWithTag("archiveNav").assertIsDisplayed()
        onNodeWithText("Анна Смирнова").assertIsDisplayed()
        onNodeWithText("12:41").assertIsDisplayed()
        onNodeWithContentDescription("Непрочитанных: 2").assertIsDisplayed()
        onNodeWithTag("chatListRow-1").assertHasClickAction()
        // Original archive action is available on long press rather than taking
        // text width from every row. The real navigation/action test is separate.
        onNodeWithTag("archiveMove-1").assertDoesNotExist()
        val title = onNodeWithTag("compactListTitle-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val time = onNodeWithTag("compactListTime-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val row = onNodeWithTag("chatListRow-1").fetchSemanticsNode().boundsInRoot
        assertTrue("Source-like full row: title is allowed to use actual available text width", title.width >= row.width * .32f)
        assertTrue("Title and time are separate columns", title.right <= time.left)


        onNodeWithTag("compactFolderTab-10").performClick()
        waitUntil(timeoutMillis = 8_000) { gateway.activeChatList.value == ChatListFilterTarget.Folder(10) && exists("chatListRow-2") && !exists("chatListRow-1") }
        onNodeWithTag("compactFolderTab-10").assertIsSelected()
        onNodeWithTag("compactFolderTab-main").assertIsNotSelected()
        onNodeWithTag("compactFolderUnread-10", useUnmergedTree = true).assertTextEquals("3")
        onNodeWithTag("compactFolderTab-main").performClick()
        waitUntil(timeoutMillis = 8_000) { gateway.activeChatList.value == ChatListFilterTarget.Main && exists("chatListRow-1") }
        // Real gateway selection, not an optimistic tab-only change.
        runOnIdle { assertTrue(gateway.selections.contains(ChatListFilterTarget.Folder(10))) }
    }
}

private class OriginalListFixture : Telegram, ChatFoldersGateway, ChatArchiveGateway {
    private val sampleRows = listOf(
        FolderChatItem(1, "Анна Смирнова", lastMessage = "Увидимся завтра в десять?", unreadCount = 2,
            order = 120, isPinned = true, lastMessageTime = "12:41"),
        FolderChatItem(2, "Рабочая группа", lastMessage = "Иван: макеты готовы, смотрите", unreadCount = 128,
            order = 119, isPinned = true, isGroup = true, lastMessageTime = "12:30"),
        FolderChatItem(3, "Максимилиан Александрович Константинопольский", lastMessage = "Очень длинное имя не должно ломать строку",
            order = 118, lastMessageTime = "11:02"),
        FolderChatItem(4, "Новости BeyGram", lastMessage = "Вышло обновление с новыми стилями", unreadCount = 5,
            order = 117, isChannel = true, lastMessageTime = "10:15"),
        FolderChatItem(5, "Мама", lastMessage = "Позвони, когда освободишься", order = 116, lastMessageTime = "09:58"),
        FolderChatItem(6, "Dmitry", lastMessage = "ok, sent the file", order = 115, lastMessageTime = "Вт"),
        FolderChatItem(7, "Семья", lastMessage = "Фото", order = 114, isGroup = true, lastMessageTime = "Пн"),
        FolderChatItem(8, "Книжный клуб", lastMessage = "Ольга: следующая встреча в субботу", order = 113, isGroup = true, unreadCount = 1, lastMessageTime = "Вс"),
    )
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val chatFolders = MutableStateFlow(ChatFoldersSnapshot(true, listOf(ChatFolderSummary(10, "Работа", unreadChats = 3), ChatFolderSummary(20, "Новости", unreadChats = 120))))
    override val activeChatList = MutableStateFlow<ChatListFilterTarget>(ChatListFilterTarget.Main)
    override val activeChats = MutableStateFlow(sampleRows)
    override val mainLoadState = MutableStateFlow(ChatFolderLoadState(hasMore = false, loadedOnce = true))
    override val folderLoadStates = MutableStateFlow(mapOf(10 to ChatFolderLoadState(hasMore = false, loadedOnce = true), 20 to ChatFolderLoadState(hasMore = false, loadedOnce = true)))
    override val archivedChats = MutableStateFlow<List<FolderChatItem>>(emptyList())
    override val archiveLoadState = MutableStateFlow(ChatFolderLoadState(hasMore = false, loadedOnce = true))
    override val archiveIdentityVerified = MutableStateFlow(true)
    override val archiveOwnerRevision = MutableStateFlow(1L)
    override val archivePendingMoves = MutableStateFlow<Set<Long>>(emptySet())
    override val archiveReconciliationError = MutableStateFlow(false)
    val selections = mutableListOf<ChatListFilterTarget>()

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = activeChats.value.map { ChatRow(it.id, it.title) }
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("No real send")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> {
        selections += target
        activeChats.value = when (target) {
            ChatListFilterTarget.Main -> sampleRows
            is ChatListFilterTarget.Folder -> sampleRows.filter { it.id == if (target.folderId == 10) 2L else 4L }
        }
        activeChatList.value = target
        return Result.success(Unit)
    }
    override suspend fun openArchiveSession(ownerRevision: Long): ChatArchiveSession? = null
}
