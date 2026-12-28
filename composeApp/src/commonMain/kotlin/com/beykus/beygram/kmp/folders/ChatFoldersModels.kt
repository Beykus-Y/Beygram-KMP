package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** TDLib's position and pinned flag belong to a specific chat list, not to a chat globally. */
data class FolderChatPosition(val order: Long, val pinned: Boolean)

/** User-created server folder returned by TDLib `updateChatFolders`. */
data class ChatFolderSummary(
    val id: Int,
    val title: String,
    val iconName: String = "",
    val unreadChats: Int? = null,
    val colorId: Int = -1,
    val isShareable: Boolean = false,
)

/**
 * Authoritative snapshot of TDLib chat folders and Main list position.
 * [initialized] prevents treating an uninitialized session as having zero folders.
 */
data class ChatFoldersSnapshot(
    val initialized: Boolean = false,
    val folders: List<ChatFolderSummary> = emptyList(),
    val mainChatListPosition: Int = 0,
)

data class ChatFolderLoadState(
    val loading: Boolean = false,
    val hasMore: Boolean = true,
    val error: Boolean = false,
    val loadedOnce: Boolean = false,
)

/** Active chat list filter target: Main list or a specific TDLib folder. */
sealed interface ChatListFilterTarget {
    data object Main : ChatListFilterTarget
    data class Folder(val folderId: Int) : ChatListFilterTarget
}

sealed interface ChatFolderTab {
    data object Main : ChatFolderTab
    data class Folder(val id: Int) : ChatFolderTab
}

/** Chat summary carrying per-list ordering and folder positions. */
data class FolderChatItem(
    val id: Long,
    val title: String,
    val avatar: ChatMediaRef? = null,
    val lastMessage: String = "",
    val unreadCount: Int = 0,
    val order: Long = 0L,
    val isPinned: Boolean = false,
    val folderPositions: Map<Int, FolderChatPosition> = emptyMap(),
    val isGroup: Boolean = false,
    val isChannel: Boolean = false,
    val isSecret: Boolean = false,
    val lastMessageTime: String = "",
    val statusText: String = "",
    val isOnline: Boolean = false,
    val lastMessageOutgoing: Boolean = false,
    val lastMessageRead: Boolean = false,
    /** Native Archive position is independent of Main and custom folder positions. */
    val archivePosition: FolderChatPosition? = null,
    val lastMessageId: Long? = null,
    val previewVersion: Long = 0L,
    /** Native manual unread marker; independent of the unread message count. */
    val isMarkedAsUnread: Boolean = false,
)

val telegramChatListOrder: Comparator<FolderChatItem> =
    compareByDescending<FolderChatItem> { it.isPinned }
        .thenByDescending { it.order }
        .thenByDescending { it.id }

fun orderedFolderTabs(state: ChatFoldersSnapshot): List<ChatFolderTab> {
    val folders: MutableList<ChatFolderTab> =
        state.folders.map<ChatFolderSummary, ChatFolderTab> { ChatFolderTab.Folder(it.id) }.toMutableList()
    val mainIndex = state.mainChatListPosition.coerceIn(0, folders.size)
    return folders.apply { add(mainIndex, ChatFolderTab.Main) }
}

fun validFolderSelection(state: ChatFoldersSnapshot, folderId: Int?): Int? =
    folderId?.takeIf { id -> state.initialized && state.folders.any { it.id == id } }

fun FolderChatItem.isInFolder(folderId: Int): Boolean =
    (folderPositions[folderId]?.order ?: 0L) > 0L

fun folderRowFor(chat: FolderChatItem, folderId: Int): FolderChatItem? {
    val position = chat.folderPositions[folderId]?.takeIf { it.order > 0L } ?: return null
    return chat.copy(isPinned = position.pinned, order = position.order)
}

fun orderedFolderChats(chats: Collection<FolderChatItem>, folderId: Int): List<FolderChatItem> =
    chats.mapNotNull { folderRowFor(it, folderId) }.sortedWith(telegramChatListOrder)

fun orderedMainChats(chats: Collection<FolderChatItem>): List<FolderChatItem> =
    chats.filter { it.order > 0L }.sortedWith(telegramChatListOrder)

fun FolderChatItem.isArchived(): Boolean = (archivePosition?.order ?: 0L) > 0L

internal fun archiveRowFor(chat: FolderChatItem): FolderChatItem? {
    val position = chat.archivePosition?.takeIf { it.order > 0L } ?: return null
    return chat.copy(order = position.order, isPinned = position.pinned)
}

/**
 * Isolated gateway contract for TDLib chat folders and active chat list filtering.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface ChatFoldersGateway {
    val chatFolders: StateFlow<ChatFoldersSnapshot>
        get() = MutableStateFlow(ChatFoldersSnapshot())
    val activeChatList: StateFlow<ChatListFilterTarget>
        get() = MutableStateFlow(ChatListFilterTarget.Main)
    val folderChats: StateFlow<Map<Int, List<FolderChatItem>>>
        get() = MutableStateFlow(emptyMap())
    val activeChats: StateFlow<List<FolderChatItem>>
        get() = MutableStateFlow(emptyList())
    val folderLoadStates: StateFlow<Map<Int, ChatFolderLoadState>>
        get() = MutableStateFlow(emptyMap())

    /** Pagination state of the Main ("All") chat list; folders use [folderLoadStates]. */
    val mainLoadState: StateFlow<ChatFolderLoadState>
        get() = MutableStateFlow(ChatFolderLoadState(hasMore = false))

    suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> =
        Result.failure(UnsupportedOperationException("Chat folders unavailable"))

    suspend fun loadMoreFolderChats(folderId: Int, limit: Int = 100): Result<Unit> =
        Result.failure(UnsupportedOperationException("Chat folders unavailable"))

    /** Loads the next server-backed page of the Main chat list through TDLib `LoadChats`. */
    suspend fun loadMoreMainChats(limit: Int = 50): Result<Unit> =
        Result.failure(UnsupportedOperationException("Chat folders unavailable"))

    /** Loads the next page for whichever chat list is active right now. */
    suspend fun loadMoreActiveChats(limit: Int = 50): Result<Unit> = when (val target = activeChatList.value) {
        ChatListFilterTarget.Main -> loadMoreMainChats(limit)
        is ChatListFilterTarget.Folder -> loadMoreFolderChats(target.folderId, limit)
    }

    suspend fun chatsInList(target: ChatListFilterTarget, limit: Int = 50): List<FolderChatItem> =
        emptyList()
}

/** Optional actual native pin capability. Main and custom folders are independent;
 * the reference ArchiveScreen intentionally has no pin action. */
interface ChatListPinGateway {
    val chatListPinPending: StateFlow<Set<Long>>
    suspend fun setChatListPinned(
        ownerRevision: Long, target: ChatListFilterTarget, chatId: Long,
        expectedPinned: Boolean, canDispatch: () -> Boolean,
    ): Result<Unit>
}

/** Explicit manual unread action from the original Main/custom folder menu. */
interface ChatListUnreadGateway {
    val chatListUnreadPending: StateFlow<Set<Long>>
    suspend fun markChatListUnread(
        ownerRevision: Long, target: ChatListFilterTarget, chatId: Long,
        canDispatch: () -> Boolean,
    ): Result<Unit>
}
