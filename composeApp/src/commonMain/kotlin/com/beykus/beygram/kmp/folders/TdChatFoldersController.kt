package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.FeatureAccountScope
import com.beykus.beygram.kmp.supportsAppMedia
import com.beykus.beygram.kmp.workspacePreview
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

internal const val FOLDER_WINDOW_LIMIT = 250
private const val CHAT_CACHE_LIMIT = 1_000

/** Account-bound, bounded loaded-prefix reconciliation over TDLib's native chat lists. */
internal class TdChatFoldersController(
    private val td: TdClient,
    private val account: FeatureAccountScope,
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
    private val chatCache = linkedMapOf<Long, FolderChatItem>()
    private val latestChange = mutableMapOf<Long,Long>()
    private var revision = 0L
    private val folderUnreadCounts = mutableMapOf<Int, Int>()
    private val prefix = mutableMapOf<ChatListFilterTarget, Int>()
    private val exhausted = mutableSetOf<ChatListFilterTarget>()
    private val loadedLists = mutableSetOf<ChatListFilterTarget>()
    private val listLocks = mutableMapOf<ChatListFilterTarget, Mutex>()

    private fun valid(target: ChatListFilterTarget): Boolean = target == ChatListFilterTarget.Main ||
        target is ChatListFilterTarget.Folder && _chatFolders.value.folders.any { it.id == target.folderId }

    private suspend fun <T> commit(ticket: FeatureAccountScope.Ticket, block: () -> T): T =
        cacheLock.withLock { account.publish(ticket, block) }

    suspend fun handleUpdate(update: Update) {
        val ticket = account.current() ?: return
        try {
            commit(ticket) {
                when (update) {
                    is UpdateChatFolders -> updateFolders(update)
                    is UpdateUnreadChatCount -> unread(update)
                    is UpdateNewChat -> {
                        val target = _activeChatList.value
                        val list = target.toTd()
                        if (update.chat.id in chatCache || target in loadedLists &&
                            update.chat.positions.any { it.list == list && it.order > 0L }) {
                            val avatar = if (update.chat.supportsAppMedia()) { onChatLoaded(update.chat); issueAvatar(update.chat) } else null
                            remember(update.chat.toFolderChatItem(avatar))
                            latestChange[update.chat.id] = ++revision
                        }
                    }
                    is UpdateChatPosition -> updateKnown(update.chatId) { it.withSinglePosition(update.position) }
                    is UpdateChatLastMessage -> updateKnown(update.chatId) { old ->
                        old.copy(lastMessage = if (old.previewAllowed) update.lastMessage?.workspacePreview(120).orEmpty() else "")
                            .withPositions(update.positions)
                    }
                    is UpdateChatTitle -> updateKnown(update.chatId) { it.copy(title = update.title) }
                    is UpdateChatReadInbox -> updateKnown(update.chatId) { it.copy(unreadCount = update.unreadCount.coerceAtLeast(0)) }
                    is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) updateKnown(update.chatId) {
                        it.copy(lastMessage = "", avatar = null, previewAllowed = false)
                    }
                    else -> return@commit
                }
                publishLocked()
            }
        } catch (_: FeatureAccountScope.Retired) {
            // The account-change handler clears the old state; don't take down the TD update observer.
        }
    }

    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> = account.result { ticket ->
        val alreadyLoaded = commit(ticket) {
            require(valid(target)) { "This chat folder no longer exists" }
            _activeChatList.value = target
            publishLocked()
            target in loadedLists
        }
        page(ticket, target, limit = if (target == ChatListFilterTarget.Main) 50 else 100,
            grow = !alreadyLoaded)
    }

    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int): Result<Unit> = account.result { ticket ->
        require(folderId > 0) { "Invalid chat folder" }
        page(ticket, ChatListFilterTarget.Folder(folderId), limit, grow = true)
    }

    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int): List<FolderChatItem> =
        account.request { ticket ->
            page(ticket, target, limit, grow = false)
            commit(ticket) { rows(target) }
        }

    private suspend fun page(
        ticket: FeatureAccountScope.Ticket, target: ChatListFilterTarget, limit: Int, grow: Boolean,
    ) {
        val lock = commit(ticket) {
            require(valid(target)) { "This chat folder no longer exists" }
            listLocks.getOrPut(target) { Mutex() }
        }
        lock.withLock {
            val step = limit.coerceIn(1, 100)
            val state = commit(ticket) {
                if (!valid(target) || listLocks[target] !== lock) return@commit null
                val previous = prefix[target] ?: 0
                val wanted = if (grow) (previous + step).coerceAtMost(FOLDER_WINDOW_LIMIT) else maxOf(previous, step)
                val fetchMore = target !in exhausted && previous < FOLDER_WINDOW_LIMIT &&
                    (grow || previous < wanted)
                setState(target, loading = true)
                PageRequest(wanted, step, fetchMore, revision)
            } ?: return@withLock
            var hasError = false
            try {
                var reachedEnd = false
                val list = target.toTd()
                if (state.fetchMore) {
                    try {
                        withTimeout(12_000L) { td.send(LoadChats(chatList = list, limit = state.step)) }
                    } catch (e: TdException) {
                        if (e.code != 404) throw e
                        reachedEnd = true
                    }
                }
                account.requireCurrent(ticket)
                // LoadChats advances TDLib's native cursor. GetChats is bounded reconciliation of
                // the entire accumulated prefix, not a repeatedly read fixed first page.
                val ids = withTimeout(12_000L) {
                    td.send(GetChats(chatList = list, limit = state.wanted)).chatIds
                }.distinct().take(state.wanted)
                val loaded = ids.mapNotNull { id ->
                    account.requireCurrent(ticket)
                    val chat = try { withTimeout(4_000L) { td.send(GetChat(chatId = id)) } }
                    catch (e: TdException) { if (e.code == 404) null else throw e }
                    chat?.takeIf { it.id == id }
                }
                commit(ticket) {
                    if (!valid(target) || listLocks[target] !== lock) return@commit
                    for (chat in loaded) {
                        if ((latestChange[chat.id] ?: 0) > state.revision) continue
                        val avatar = if (chat.supportsAppMedia()) { onChatLoaded(chat); issueAvatar(chat) } else null
                        remember(chat.toFolderChatItem(avatar))
                    }
                    prefix[target] = ids.size
                    loadedLists.add(target)
                    if (reachedEnd) exhausted.add(target)
                    publishLocked()
                }
            } catch (e: CancellationException) {
                hasError = e !is FeatureAccountScope.Retired
                throw e
            } catch (e: Exception) {
                hasError = true
                throw e
            } finally {
                // Invalidation owns reset; do not write into a replacement account or removed folder.
                if (account.current() === ticket) {
                    try { commit(ticket) { if (valid(target) && listLocks[target] === lock) setState(target, error = hasError) } }
                    catch (_: FeatureAccountScope.Retired) {}
                }
            }
        }
    }

    private data class PageRequest(val wanted: Int, val step: Int, val fetchMore: Boolean, val revision: Long)

    private fun updateFolders(update: UpdateChatFolders) {
        val oldIds = _chatFolders.value.folders.map { it.id }.toSet()
        val folders = update.chatFolders.map { info ->
            ChatFolderSummary(info.id, info.name.text.text, info.icon.name,
                folderUnreadCounts[info.id], info.colorId, info.isShareable)
        }.distinctBy { it.id }
        val activeIds = folders.map { it.id }.toSet()
        val removed = oldIds - activeIds
        for (id in removed) {
            val target = ChatListFilterTarget.Folder(id)
            folderUnreadCounts.remove(id); listLocks.remove(target); prefix.remove(target)
            exhausted.remove(target); loadedLists.remove(target)
        }
        if (removed.isNotEmpty()) chatCache.entries.forEach { entry ->
            val old = entry.value
            if (old.folderPositions.keys.any { it in removed }) {
                entry.setValue(old.copy(folderPositions = old.folderPositions.filterKeys { it !in removed }))
            }
        }
        val current = _activeChatList.value
        if (current is ChatListFilterTarget.Folder && current.folderId !in activeIds) _activeChatList.value = ChatListFilterTarget.Main
        _chatFolders.value = ChatFoldersSnapshot(true, folders, update.mainChatListPosition)
        _folderLoadStates.update { states -> activeIds.associateWith { states[it] ?: ChatFolderLoadState() } }
        // New folders are not fetched in the background. Only an explicit visible selection/page loads messages.
    }

    private fun unread(update: UpdateUnreadChatCount) {
        val list = update.chatList as? ChatListFolder ?: return
        val id = list.chatFolderId
        val count = update.unreadCount.coerceAtLeast(0)
        if (folderUnreadCounts.size >= 256 && id !in folderUnreadCounts) return
        folderUnreadCounts[id] = count
        _chatFolders.update { before ->
            before.copy(folders = before.folders.map { if (it.id == id) it.copy(unreadChats = count) else it })
        }
    }

    private fun updateKnown(id: Long, transform: (FolderChatItem) -> FolderChatItem) {
        val existing = chatCache[id] ?: return
        remember(transform(existing))
        latestChange[id] = ++revision
    }

    private fun remember(chat: FolderChatItem) {
        chatCache.remove(chat.id)
        chatCache[chat.id] = chat
        while (chatCache.size > CHAT_CACHE_LIMIT) {
            val eldest = chatCache.keys.first()
            chatCache.remove(eldest); latestChange.remove(eldest)
        }
    }

    private fun setState(target: ChatListFilterTarget, loading: Boolean = false, error: Boolean = false) {
        if (target !is ChatListFilterTarget.Folder) return
        val count = prefix[target] ?: 0
        _folderLoadStates.update { states ->
            states + (target.folderId to ChatFolderLoadState(
                loading = loading, hasMore = target !in exhausted && count < FOLDER_WINDOW_LIMIT,
                error = error, loadedOnce = target in loadedLists))
        }
    }

    private fun rows(target: ChatListFilterTarget): List<FolderChatItem> {
        val limit = prefix[target] ?: 0
        return when (target) {
            ChatListFilterTarget.Main -> orderedMainChats(chatCache.values).take(limit)
            is ChatListFilterTarget.Folder -> orderedFolderChats(chatCache.values, target.folderId).take(limit)
        }
    }
    private fun publishLocked() {
        _folderChats.value = _chatFolders.value.folders.associate { it.id to rows(ChatListFilterTarget.Folder(it.id)) }
        _activeChats.value = rows(_activeChatList.value)
    }

    suspend fun reset() = cacheLock.withLock {
        chatCache.clear(); latestChange.clear(); revision = 0L
        folderUnreadCounts.clear(); prefix.clear(); exhausted.clear(); loadedLists.clear(); listLocks.clear()
        _activeChatList.value = ChatListFilterTarget.Main
        _folderChats.value = emptyMap()
        _activeChats.value = emptyList()
        _folderLoadStates.value = emptyMap()
        _chatFolders.value = ChatFoldersSnapshot()
    }
}

private fun ChatListFilterTarget.toTd(): ChatList = when (this) {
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
    return FolderChatItem(
        id = id,
        title = title,
        avatar = avatar,
        lastMessage = if (supportsAppMedia()) lastMessage?.workspacePreview(120).orEmpty() else "",
        unreadCount = unreadCount.coerceAtLeast(0),
        order = main?.order ?: 0L,
        isPinned = main?.isPinned == true,
        folderPositions = folderPositions,
        isGroup = group,
        isChannel = channel,
        isSecret = type is ChatTypeSecret,
        previewAllowed = supportsAppMedia(),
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
