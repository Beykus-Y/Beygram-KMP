package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.avatarRef
import com.beykus.beygram.kmp.chatBody
import io.xbot.tdlib.api.AuthorizationStateReady
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.ChatList
import io.xbot.tdlib.api.ChatListFolder
import io.xbot.tdlib.api.ChatListMain
import io.xbot.tdlib.api.ChatPosition
import io.xbot.tdlib.api.ChatTypeBasicGroup
import io.xbot.tdlib.api.ChatTypeSecret
import io.xbot.tdlib.api.ChatTypeSupergroup
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.GetChats
import io.xbot.tdlib.api.LoadChats
import io.xbot.tdlib.api.Update
import io.xbot.tdlib.api.UpdateAuthorizationState
import io.xbot.tdlib.api.UpdateChatFolders
import io.xbot.tdlib.api.UpdateChatLastMessage
import io.xbot.tdlib.api.UpdateChatPosition
import io.xbot.tdlib.api.UpdateChatReadInbox
import io.xbot.tdlib.api.UpdateChatTitle
import io.xbot.tdlib.api.UpdateUnreadChatCount
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Self-contained TDLib folder state & chat-list filter controller.
 * Maintains server folder tabs, per-folder unread counts, per-list chat ordering,
 * and paginated `ChatListFolder` / `ChatListMain` loading.
 */
internal class TdChatFoldersController(
    private val td: TdClient,
    private val scope: CoroutineScope,
    private val onChatLoaded: (Chat) -> Unit,
    private val issueAvatar: (Chat) -> ChatMediaRef?,
) : ChatFoldersGateway {

    private val _chatFolders = MutableStateFlow(ChatFoldersSnapshot())
    override val chatFolders: StateFlow<ChatFoldersSnapshot> = _chatFolders.asStateFlow()

    private val _activeChatList = MutableStateFlow<ChatListFilterTarget>(ChatListFilterTarget.Main)
    override val activeChatList: StateFlow<ChatListFilterTarget> = _activeChatList.asStateFlow()

    private val _folderChats = MutableStateFlow<Map<Int, List<FolderChatItem>>>(emptyMap())
    override val folderChats: StateFlow<Map<Int, List<FolderChatItem>>> = _folderChats.asStateFlow()

    private val _activeChats = MutableStateFlow<List<FolderChatItem>>(emptyList())
    override val activeChats: StateFlow<List<FolderChatItem>> = _activeChats.asStateFlow()

    private val _folderLoadStates = MutableStateFlow<Map<Int, ChatFolderLoadState>>(emptyMap())
    override val folderLoadStates: StateFlow<Map<Int, ChatFolderLoadState>> = _folderLoadStates.asStateFlow()

    private val cacheLock = Mutex()
    private val chatCache = mutableMapOf<Long, FolderChatItem>()
    private val folderUnreadCounts = mutableMapOf<Int, Int>()
    private val folderLocks = mutableMapOf<Int, Mutex>()
    private val mainLock = Mutex()

    suspend fun handleUpdate(update: Update) {
        when (update) {
            is UpdateChatFolders -> onChatFolders(update)
            is UpdateUnreadChatCount -> onUnreadChatCount(update)
            is UpdateChatPosition -> onChatPosition(update.chatId, update.position)
            is UpdateChatLastMessage -> onChatLastMessage(update)
            is UpdateChatTitle -> onChatTitle(update.chatId, update.title)
            is UpdateChatReadInbox -> onChatReadInbox(update.chatId, update.unreadCount)
            is UpdateAuthorizationState -> if (update.authorizationState !is AuthorizationStateReady) reset()
            else -> Unit
        }
    }

    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> = runCatching {
        val resolved = when (target) {
            ChatListFilterTarget.Main -> ChatListFilterTarget.Main
            is ChatListFilterTarget.Folder -> {
                val valid = validFolderSelection(_chatFolders.value, target.folderId)
                require(valid != null) { "Chat folder ${target.folderId} does not exist" }
                ChatListFilterTarget.Folder(valid)
            }
        }
        _activeChatList.value = resolved
        publishLists()
        when (resolved) {
            ChatListFilterTarget.Main -> loadMainChats(limit = 50)
            is ChatListFilterTarget.Folder -> {
                val status = _folderLoadStates.value[resolved.folderId]
                if (status == null || !status.loadedOnce) {
                    loadMoreFolderChats(resolved.folderId, limit = 100).getOrThrow()
                } else {
                    refreshChatIds(ChatListFolder(resolved.folderId), limit = 100)
                }
            }
        }
    }

    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int): Result<Unit> = runCatching {
        require(folderId > 0 && _chatFolders.value.folders.any { it.id == folderId }) {
            "Chat folder $folderId does not exist"
        }
        val folderMutex = cacheLock.withLock { folderLocks.getOrPut(folderId) { Mutex() } }
        folderMutex.withLock {
            if (_folderLoadStates.value[folderId]?.hasMore == false ||
                _chatFolders.value.folders.none { it.id == folderId }
            ) {
                return@withLock
            }
            setFolderLoadState(folderId, ChatFolderLoadState(loading = true))
            try {
                td.send(LoadChats(chatList = ChatListFolder(chatFolderId = folderId), limit = limit))
                setFolderLoadState(folderId, ChatFolderLoadState(hasMore = true, loadedOnce = true))
            } catch (e: TdException) {
                if (e.code == 404) {
                    setFolderLoadState(folderId, ChatFolderLoadState(hasMore = false, loadedOnce = true))
                } else {
                    setFolderLoadState(folderId, ChatFolderLoadState(error = true))
                    throw e
                }
            } catch (e: CancellationException) {
                setFolderLoadState(folderId, ChatFolderLoadState(error = true))
                throw e
            } catch (e: Exception) {
                setFolderLoadState(folderId, ChatFolderLoadState(error = true))
                throw e
            }
            refreshChatIds(ChatListFolder(chatFolderId = folderId), limit = limit)
        }
    }

    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int): List<FolderChatItem> {
        val chatList: ChatList = when (target) {
            ChatListFilterTarget.Main -> ChatListMain
            is ChatListFilterTarget.Folder -> ChatListFolder(chatFolderId = target.folderId)
        }
        try {
            td.send(LoadChats(chatList = chatList, limit = limit))
        } catch (e: TdException) {
            if (e.code != 404) throw e
        }
        refreshChatIds(chatList, limit)
        return cacheLock.withLock {
            when (target) {
                ChatListFilterTarget.Main -> orderedMainChats(chatCache.values)
                is ChatListFilterTarget.Folder -> orderedFolderChats(chatCache.values, target.folderId)
            }
        }
    }

    private suspend fun loadMainChats(limit: Int) {
        mainLock.withLock {
            try {
                td.send(LoadChats(chatList = ChatListMain, limit = limit))
            } catch (e: TdException) {
                if (e.code != 404) throw e
            }
            refreshChatIds(ChatListMain, limit)
        }
    }

    private suspend fun refreshChatIds(chatList: ChatList, limit: Int) {
        val ids = td.send(GetChats(chatList = chatList, limit = limit)).chatIds
        val loaded = ids.map { id ->
            val chat = td.send(GetChat(chatId = id))
            onChatLoaded(chat)
            chat.toFolderChatItem(issueAvatar(chat))
        }
        cacheLock.withLock {
            for (item in loaded) {
                chatCache[item.id] = item
            }
        }
        publishLists()
    }

    private suspend fun onChatFolders(update: UpdateChatFolders) {
        val oldIds = _chatFolders.value.folders.map { it.id }.toSet()
        val folders = update.chatFolders.map { info ->
            val unread = cacheLock.withLock { folderUnreadCounts[info.id] }
            ChatFolderSummary(
                id = info.id,
                title = info.name.text.text,
                iconName = info.icon.name,
                unreadChats = unread,
                colorId = info.colorId,
                isShareable = info.isShareable,
            )
        }.distinctBy { it.id }

        val activeIds = folders.map { it.id }.toSet()
        val removed = oldIds - activeIds

        cacheLock.withLock {
            removed.forEach { id ->
                folderUnreadCounts.remove(id)
                folderLocks.remove(id)
            }
            if (removed.isNotEmpty()) {
                chatCache.entries.forEach { entry ->
                    val current = entry.value
                    if (current.folderPositions.keys.any { it in removed }) {
                        entry.setValue(current.copy(folderPositions = current.folderPositions.filterKeys { it !in removed }))
                    }
                }
            }
        }

        _chatFolders.value = ChatFoldersSnapshot(
            initialized = true,
            folders = folders,
            mainChatListPosition = update.mainChatListPosition,
        )
        _folderLoadStates.update { states ->
            activeIds.associateWith { id -> states[id] ?: ChatFolderLoadState() }
        }
        val currentTarget = _activeChatList.value
        if (currentTarget is ChatListFilterTarget.Folder && currentTarget.folderId !in activeIds) {
            _activeChatList.value = ChatListFilterTarget.Main
        }
        publishLists()

        if (td.authorizationState.value is AuthorizationStateReady) {
            (activeIds - oldIds).forEach { id ->
                scope.launch { loadMoreFolderChats(id) }
            }
        }
    }

    private suspend fun onUnreadChatCount(update: UpdateUnreadChatCount) {
        val list = update.chatList
        if (list is ChatListFolder) {
            val id = list.chatFolderId
            val unread = update.unreadCount.coerceAtLeast(0)
            cacheLock.withLock { folderUnreadCounts[id] = unread }
            _chatFolders.update { previous ->
                previous.copy(
                    folders = previous.folders.map { folder ->
                        if (folder.id == id) folder.copy(unreadChats = unread) else folder
                    }
                )
            }
        }
    }

    private suspend fun onChatPosition(chatId: Long, position: ChatPosition) {
        val changed = cacheLock.withLock {
            val existing = chatCache[chatId] ?: return@withLock false
            chatCache[chatId] = existing.withSinglePosition(position)
            true
        }
        if (changed) publishLists()
    }

    private suspend fun onChatLastMessage(update: UpdateChatLastMessage) {
        val changed = cacheLock.withLock {
            val existing = chatCache[update.chatId] ?: return@withLock false
            val body = update.lastMessage?.chatBody().orEmpty()
            chatCache[update.chatId] = existing
                .copy(lastMessage = body)
                .withPositions(update.positions)
            true
        }
        if (changed) publishLists()
    }

    private suspend fun onChatTitle(chatId: Long, title: String) {
        val changed = cacheLock.withLock {
            val existing = chatCache[chatId] ?: return@withLock false
            chatCache[chatId] = existing.copy(title = title)
            true
        }
        if (changed) publishLists()
    }

    private suspend fun onChatReadInbox(chatId: Long, unreadCount: Int) {
        val changed = cacheLock.withLock {
            val existing = chatCache[chatId] ?: return@withLock false
            chatCache[chatId] = existing.copy(unreadCount = unreadCount.coerceAtLeast(0))
            true
        }
        if (changed) publishLists()
    }

    private fun setFolderLoadState(folderId: Int, state: ChatFolderLoadState) {
        if (_chatFolders.value.folders.none { it.id == folderId }) return
        _folderLoadStates.update { states ->
            val loadedOnce = state.loadedOnce || states[folderId]?.loadedOnce == true
            states + (folderId to state.copy(loadedOnce = loadedOnce))
        }
    }

    private suspend fun publishLists() {
        val snapshot = _chatFolders.value
        val activeTarget = _activeChatList.value
        val (byFolder, active) = cacheLock.withLock {
            val values = chatCache.values.toList()
            val foldersMap = snapshot.folders.associate { folder ->
                folder.id to orderedFolderChats(values, folder.id)
            }
            val activeList = when (activeTarget) {
                ChatListFilterTarget.Main -> orderedMainChats(values)
                is ChatListFilterTarget.Folder -> foldersMap[activeTarget.folderId].orEmpty()
            }
            foldersMap to activeList
        }
        _folderChats.value = byFolder
        _activeChats.value = active
    }

    private suspend fun reset() {
        cacheLock.withLock {
            chatCache.clear()
            folderUnreadCounts.clear()
            folderLocks.clear()
        }
        _chatFolders.value = ChatFoldersSnapshot()
        _activeChatList.value = ChatListFilterTarget.Main
        _folderChats.value = emptyMap()
        _activeChats.value = emptyList()
        _folderLoadStates.value = emptyMap()
    }
}

private fun Chat.toFolderChatItem(avatar: ChatMediaRef?): FolderChatItem {
    val main = positions.firstOrNull { it.list is ChatListMain }
    val folderPositions = positions.mapNotNull { pos ->
        val folder = pos.list as? ChatListFolder ?: return@mapNotNull null
        if (pos.order <= 0L) return@mapNotNull null
        folder.chatFolderId to FolderChatPosition(pos.order, pos.isPinned)
    }.toMap()
    val group = type is ChatTypeBasicGroup || (type is ChatTypeSupergroup && !(type as ChatTypeSupergroup).isChannel)
    val channel = type is ChatTypeSupergroup && (type as ChatTypeSupergroup).isChannel
    return FolderChatItem(
        id = id,
        title = title,
        avatar = avatar,
        lastMessage = lastMessage?.chatBody().orEmpty(),
        unreadCount = unreadCount.coerceAtLeast(0),
        order = main?.order ?: 0L,
        isPinned = main?.isPinned == true,
        folderPositions = folderPositions,
        isGroup = group,
        isChannel = channel,
        isSecret = type is ChatTypeSecret,
    )
}

private fun FolderChatItem.withPositions(positions: List<ChatPosition>): FolderChatItem {
    val main = positions.firstOrNull { it.list is ChatListMain }
    val folders = positions.mapNotNull { pos ->
        val folder = pos.list as? ChatListFolder ?: return@mapNotNull null
        if (pos.order <= 0L) return@mapNotNull null
        folder.chatFolderId to FolderChatPosition(pos.order, pos.isPinned)
    }.toMap()
    return copy(
        order = main?.order ?: 0L,
        isPinned = main?.isPinned == true,
        folderPositions = folders,
    )
}

private fun FolderChatItem.withSinglePosition(position: ChatPosition): FolderChatItem =
    when (val list = position.list) {
        is ChatListMain -> copy(order = position.order, isPinned = position.isPinned)
        is ChatListFolder -> {
            val updated = folderPositions.toMutableMap()
            if (position.order <= 0L) updated.remove(list.chatFolderId)
            else updated[list.chatFolderId] = FolderChatPosition(position.order, position.isPinned)
            copy(folderPositions = updated)
        }
        else -> this
    }
