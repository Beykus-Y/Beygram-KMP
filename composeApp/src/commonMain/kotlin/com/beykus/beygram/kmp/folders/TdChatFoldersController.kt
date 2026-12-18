package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.avatarRef
import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.previewText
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
 * and paginated `ChatListFolder` / `ChatListMain` loading through TDLib `LoadChats`.
 *
 * The cached chats are the single source for both the Main ("All") list and every folder.
 * Updates re-project the affected list without clearing the visible rows, so scrolling is stable.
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

    private val _mainLoadState = MutableStateFlow(ChatFolderLoadState())
    override val mainLoadState: StateFlow<ChatFolderLoadState> = _mainLoadState.asStateFlow()

    private val cacheLock = Mutex()
    private val chatCache = mutableMapOf<Long, FolderChatItem>()
    private val folderUnreadCounts = mutableMapOf<Int, Int>()
    private val folderLocks = mutableMapOf<Int, Mutex>()
    private val mainLock = Mutex()

    /** Size requested from `GetChats` per list, grown by one page per successful `LoadChats`. */
    private val listWindows = mutableMapOf<ChatListFilterTarget, Int>()
    private val pendingChatLoads = mutableSetOf<Long>()

    suspend fun handleUpdate(update: Update) {
        when (update) {
            is UpdateChatFolders -> onChatFolders(update)
            is UpdateUnreadChatCount -> onUnreadChatCount(update)
            is UpdateChatPosition -> onChatPosition(update.chatId, update.position)
            is UpdateChatLastMessage -> onChatLastMessage(update)
            is UpdateChatTitle -> onChatTitle(update.chatId, update.title)
            is UpdateChatReadInbox -> onChatReadInbox(update.chatId, update.unreadCount)
            is UpdateAuthorizationState -> when (update.authorizationState) {
                is AuthorizationStateReady -> {
                    // Folder metadata can arrive while TDLib is still authorizing. Re-attempt
                    // first-page loads that could not run before Ready; mutexes deduplicate.
                    val ids = _chatFolders.value.folders.map { it.id }
                    ids.forEach { id -> scope.launch { loadMoreFolderChats(id, limit = 100) } }
                }
                else -> reset()
            }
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
            ChatListFilterTarget.Main -> {
                if (!_mainLoadState.value.loadedOnce) loadMorePage(resolved, limit = 50)
            }
            is ChatListFilterTarget.Folder -> {
                val state = _folderLoadStates.value[resolved.folderId]
                if (state == null || !state.loadedOnce) loadMorePage(resolved, limit = 100)
            }
        }
    }

    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int): Result<Unit> = runCatching {
        require(folderId > 0 && _chatFolders.value.folders.any { it.id == folderId }) {
            "Chat folder $folderId does not exist"
        }
        loadMorePage(ChatListFilterTarget.Folder(folderId), limit)
    }

    override suspend fun loadMoreMainChats(limit: Int): Result<Unit> = runCatching {
        loadMorePage(ChatListFilterTarget.Main, limit)
    }

    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int): List<FolderChatItem> {
        if (target is ChatListFilterTarget.Folder &&
            _chatFolders.value.folders.none { it.id == target.folderId }
        ) return emptyList()
        loadMorePage(target, limit)
        return snapshotFor(target)
    }

    private suspend fun snapshotFor(target: ChatListFilterTarget): List<FolderChatItem> = cacheLock.withLock {
        when (target) {
            ChatListFilterTarget.Main -> orderedMainChats(chatCache.values)
            is ChatListFilterTarget.Folder -> orderedFolderChats(chatCache.values, target.folderId)
        }
    }

    /**
     * One TDLib pagination step for [target]: ask the server for the next page via
     * `LoadChats`, then read the enlarged local window with `GetChats`. A 404 from
     * `LoadChats` is TDLib's "no more chats" signal, not an error.
     */
    private suspend fun loadMorePage(target: ChatListFilterTarget, limit: Int) {
        val mutex = lockFor(target)
        mutex.withLock {
            if (target is ChatListFilterTarget.Folder &&
                _chatFolders.value.folders.none { it.id == target.folderId }
            ) return@withLock
            val state = loadState(target)
            if (!state.hasMore) return@withLock
            if (state.loading) return@withLock
            updateLoadState(target) { it.copy(loading = true, error = false) }
            val chatList = target.toChatList()
            try {
                var hasMore = true
                try {
                    td.send(LoadChats(chatList = chatList, limit = limit))
                } catch (e: TdException) {
                    if (e.code == 404) hasMore = false else throw e
                }
                val window = cacheLock.withLock {
                    if (hasMore) {
                        val next = ((listWindows[target] ?: 0) + limit).coerceAtMost(MAX_CHAT_WINDOW)
                        listWindows[target] = next
                        next
                    } else {
                        maxOf(listWindows[target] ?: 0, limit)
                    }
                }
                refreshChatIds(chatList, window)
                updateLoadState(target) {
                    it.copy(loading = false, hasMore = hasMore, loadedOnce = true, error = false)
                }
            } catch (e: CancellationException) {
                updateLoadState(target) { it.copy(loading = false, error = true) }
                throw e
            } catch (e: Throwable) {
                updateLoadState(target) { it.copy(loading = false, error = true) }
                throw e
            }
        }
    }

    private suspend fun refreshChatIds(chatList: ChatList, limit: Int) {
        val ids = td.send(GetChats(chatList = chatList, limit = limit)).chatIds
        val loaded = ids.mapNotNull { id ->
            val chat = try {
                td.send(GetChat(chatId = id))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@mapNotNull null
            }
            onChatLoaded(chat)
            chat.toFolderChatItem(issueAvatar(chat))
        }
        var changed = false
        cacheLock.withLock {
            for (item in loaded) {
                if (chatCache[item.id] != item) {
                    chatCache[item.id] = item
                    changed = true
                }
            }
        }
        if (changed) publishLists()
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
                listWindows.remove(ChatListFilterTarget.Folder(id))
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
                scope.launch { loadMoreFolderChats(id, limit = 100) }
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
        var changed = false
        var loadMissing = false
        cacheLock.withLock {
            val existing = chatCache[chatId]
            if (existing == null) {
                loadMissing = position.order > 0L && (
                    position.list is ChatListMain || position.list is ChatListFolder
                    )
            } else {
                val updated = existing.withSinglePosition(position)
                if (updated != existing) {
                    chatCache[chatId] = updated
                    changed = true
                }
            }
        }
        if (changed) publishLists()
        if (loadMissing) loadChatInBackground(chatId)
    }

    private suspend fun onChatLastMessage(update: UpdateChatLastMessage) {
        var changed = false
        var loadMissing = false
        val body = update.lastMessage?.let { message ->
            try {
                message.previewText()
            } catch (_: Exception) {
                message.chatBody()
            }
        }.orEmpty()
        cacheLock.withLock {
            val existing = chatCache[update.chatId]
            if (existing == null) {
                loadMissing = update.positions.any { position ->
                    position.order > 0L && (position.list is ChatListMain || position.list is ChatListFolder)
                }
            } else {
                val updated = existing
                    .copy(lastMessage = body)
                    .withPositions(update.positions)
                if (updated != existing) {
                    chatCache[update.chatId] = updated
                    changed = true
                }
            }
        }
        if (changed) publishLists()
        if (loadMissing) loadChatInBackground(update.chatId)
    }

    private suspend fun onChatTitle(chatId: Long, title: String) {
        val changed = cacheLock.withLock {
            val existing = chatCache[chatId] ?: return@withLock false
            if (existing.title == title) return@withLock false
            chatCache[chatId] = existing.copy(title = title)
            true
        }
        if (changed) publishLists()
    }

    private suspend fun onChatReadInbox(chatId: Long, unreadCount: Int) {
        val unread = unreadCount.coerceAtLeast(0)
        val changed = cacheLock.withLock {
            val existing = chatCache[chatId] ?: return@withLock false
            if (existing.unreadCount == unread) return@withLock false
            chatCache[chatId] = existing.copy(unreadCount = unread)
            true
        }
        if (changed) publishLists()
    }

    private suspend fun loadChatInBackground(chatId: Long) {
        val start = cacheLock.withLock {
            if (chatCache.containsKey(chatId)) false else pendingChatLoads.add(chatId)
        }
        if (!start) return
        scope.launch {
            try {
                val chat = try {
                    td.send(GetChat(chatId = chatId))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@launch
                }
                onChatLoaded(chat)
                val item = chat.toFolderChatItem(issueAvatar(chat))
                val changed = cacheLock.withLock {
                    val existing = chatCache[chatId]
                    if (existing == item) false else {
                        chatCache[chatId] = item
                        true
                    }
                }
                if (changed) publishLists()
            } finally {
                cacheLock.withLock { pendingChatLoads.remove(chatId) }
            }
        }
    }

    private fun loadState(target: ChatListFilterTarget): ChatFolderLoadState = when (target) {
        ChatListFilterTarget.Main -> _mainLoadState.value
        is ChatListFilterTarget.Folder ->
            _folderLoadStates.value[target.folderId] ?: ChatFolderLoadState()
    }

    private fun updateLoadState(target: ChatListFilterTarget, transform: (ChatFolderLoadState) -> ChatFolderLoadState) {
        when (target) {
            ChatListFilterTarget.Main -> _mainLoadState.update(transform)
            is ChatListFilterTarget.Folder -> {
                if (_chatFolders.value.folders.none { it.id == target.folderId }) return
                _folderLoadStates.update { states ->
                    val current = states[target.folderId] ?: ChatFolderLoadState()
                    states + (target.folderId to transform(current))
                }
            }
        }
    }

    private suspend fun lockFor(target: ChatListFilterTarget): Mutex = when (target) {
        ChatListFilterTarget.Main -> mainLock
        is ChatListFilterTarget.Folder -> cacheLock.withLock {
            folderLocks.getOrPut(target.folderId) { Mutex() }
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
        // Equal snapshots must not re-emit: StateFlow deduplicates equal values,
        // and skipping the assignment avoids needless recomposition of the chat list.
        if (_folderChats.value != byFolder) _folderChats.value = byFolder
        if (_activeChats.value != active) _activeChats.value = active
    }

    private suspend fun reset() {
        cacheLock.withLock {
            chatCache.clear()
            folderUnreadCounts.clear()
            folderLocks.clear()
            listWindows.clear()
            pendingChatLoads.clear()
        }
        _chatFolders.value = ChatFoldersSnapshot()
        _activeChatList.value = ChatListFilterTarget.Main
        _folderChats.value = emptyMap()
        _activeChats.value = emptyList()
        _folderLoadStates.value = emptyMap()
        _mainLoadState.value = ChatFolderLoadState()
    }

    private companion object {
        const val MAX_CHAT_WINDOW = 2_000
    }
}

private fun ChatListFilterTarget.toChatList(): ChatList = when (this) {
    ChatListFilterTarget.Main -> ChatListMain
    is ChatListFilterTarget.Folder -> ChatListFolder(chatFolderId = folderId)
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
    val preview = try {
        lastMessage?.previewText().orEmpty()
    } catch (_: Exception) {
        lastMessage?.chatBody().orEmpty()
    }
    return FolderChatItem(
        id = id,
        title = title,
        avatar = avatar,
        lastMessage = preview,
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
