package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.CoalescedPublisher
import com.beykus.beygram.kmp.TdErrorClassification
import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.previewText
import com.beykus.beygram.kmp.hasConcealedDisplayText
import com.beykus.beygram.kmp.PreviewConcealmentSnapshot
import com.beykus.beygram.kmp.emptyPreviewConcealment
import com.beykus.beygram.kmp.CONCEALED_MESSAGE_TEXT
import com.beykus.beygram.kmp.runCatchingExceptCancellation
import io.xbot.tdlib.api.AddChatToList
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.ChatList
import io.xbot.tdlib.api.ChatListArchive
import io.xbot.tdlib.api.Chats
import io.xbot.tdlib.api.ChatListFolder
import io.xbot.tdlib.api.ChatListMain
import io.xbot.tdlib.api.ChatPosition
import io.xbot.tdlib.api.ChatTypeBasicGroup
import io.xbot.tdlib.api.ChatTypeSecret
import io.xbot.tdlib.api.ChatTypeSupergroup
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.GetChats
import io.xbot.tdlib.api.LoadChats
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.Update
import io.xbot.tdlib.api.ToggleChatIsPinned
import io.xbot.tdlib.api.ToggleChatIsMarkedAsUnread
import io.xbot.tdlib.api.UpdateChatIsMarkedAsUnread
import io.xbot.tdlib.api.UpdateChatDraftMessage
import io.xbot.tdlib.api.UpdateChatFolders
import io.xbot.tdlib.api.UpdateChatLastMessage
import io.xbot.tdlib.api.UpdateMessageContent
import io.xbot.tdlib.api.UpdateChatPhoto
import io.xbot.tdlib.api.UpdateChatPosition
import io.xbot.tdlib.api.UpdateChatReadInbox
import io.xbot.tdlib.api.UpdateChatTitle
import io.xbot.tdlib.api.UpdateNewChat
import io.xbot.tdlib.api.UpdateUnreadChatCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Self-contained TDLib folder state & chat-list filter controller.
 * Maintains server folder tabs, per-folder unread counts, per-list chat ordering,
 * and paginated `ChatListFolder` / `ChatListMain` loading through TDLib `LoadChats`.
 *
 * Uses [ChatListProjection] for incremental delta splicing and [CoalescedPublisher] to
 * absorb burst TDLib updates without recomposition storms. Never blocks the shared TDLib
 * update collector: folder changes request a deferred publish instead of flushing inline,
 * and background page/chat loads are cancelled on auth reset.
 */
internal class TdChatFoldersController(
    private val scope: CoroutineScope,
    private val accessProvider: () -> ArchiveAccess?,
    publishDelayMs: Long = CHAT_LIST_PUBLISH_DELAY_MS,
    private val moveConfirmTimeoutMs: Long = ARCHIVE_CONFIRM_TIMEOUT_MS,
    private val concealment: () -> PreviewConcealmentSnapshot = { emptyPreviewConcealment },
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

    private val _archivedChats = MutableStateFlow<List<FolderChatItem>>(emptyList())
    val archivedChats: StateFlow<List<FolderChatItem>> = _archivedChats.asStateFlow()
    private val _archiveLoadState = MutableStateFlow(ChatFolderLoadState())
    val archiveLoadState: StateFlow<ChatFolderLoadState> = _archiveLoadState.asStateFlow()
    private var archivePageLock = Mutex()
    private var archiveLoadVersion = 0L
    private var archiveWindow = 0
    private class ArchiveMove(val target: Boolean) {
        val confirmed = CompletableDeferred<Unit>()
    }
    private val moves = mutableMapOf<Long, ArchiveMove>()
    // A move may have reached TDLib before a same-Ready hold. Keep its action
    // reserved until a fresh authoritative membership is known.
    private val reconcilingMoves = mutableSetOf<Long>()
    private var reconciliationLock = Mutex()
    private val _archiveReconciliationError = MutableStateFlow(false)
    val archiveReconciliationError: StateFlow<Boolean> = _archiveReconciliationError.asStateFlow()
    private val _archivePendingMoves = MutableStateFlow<Set<Long>>(emptySet())
    val archivePendingMoves: StateFlow<Set<Long>> = _archivePendingMoves.asStateFlow()
    private val pinRequests = mutableMapOf<Long, Any>()
    private val _chatListPinPending = MutableStateFlow<Set<Long>>(emptySet())
    val chatListPinPending: StateFlow<Set<Long>> = _chatListPinPending.asStateFlow()
    private val unreadRequests = mutableMapOf<Long, Any>()
    // Preserve uncertain manual mutations across the same verified owner hold.
    private val unreadRecoveryIds = mutableSetOf<Long>()
    private val _chatListUnreadPending = MutableStateFlow<Set<Long>>(emptySet())
    val chatListUnreadPending: StateFlow<Set<Long>> = _chatListUnreadPending.asStateFlow()

    private val cacheLock = Mutex()
    private val publishLock = Mutex()
    private val chatCache = mutableMapOf<Long, FolderChatItem>()
    private val chatVersions = mutableMapOf<Long, Long>()
    // Marker freshness is independent of unrelated title/count/position changes.
    // Positive explicit Update proof is distinct from a full snapshot receipt.
    private data class MarkerStamp(val version: Long = 0L, val positiveUpdateVersion: Long? = null)
    private val markerStamps = mutableMapOf<Long, MarkerStamp>()
    private fun markerStampLocked(chatId: Long): MarkerStamp = markerStamps[chatId] ?: MarkerStamp()
    private fun observeMarkerLocked(chatId: Long, marked: Boolean, explicitUpdate: Boolean = false) {
        val previous = markerStampLocked(chatId)
        val version = previous.version + 1
        val positiveUpdateVersion = when {
            !marked -> null
            explicitUpdate -> version
            // A newer full snapshot agreeing with a positive Update does not
            // invalidate its distinct proof of the earlier dispatch.
            else -> previous.positiveUpdateVersion
        }
        markerStamps[chatId] = MarkerStamp(version, positiveUpdateVersion)
    }
    private fun observeFullMarkerLocked(updated: FolderChatItem) {
        // An authoritative snapshot with an equal marker value is still a new
        // observation, e.g. false after a mark was cleared without an Update.
        observeMarkerLocked(updated.id, updated.isMarkedAsUnread)
    }
    private val refreshedChatIds = mutableSetOf<Long>()
    private val folderUnreadCounts = mutableMapOf<Int, Int>()
    private val folderLocks = mutableMapOf<Int, Mutex>()

    private var mainLock = Mutex()
    private val projection = ChatListProjection()
    private val pendingChangedIds = mutableSetOf<Long>()
    private var pendingFullRebuild = false
    private val publisher = CoalescedPublisher(scope, publishDelayMs) {
        publishListsInternal()
    }

    /** Size requested from `GetChats` per list, grown by one page per successful `LoadChats`. */
    private val listWindows = mutableMapOf<ChatListFilterTarget, Int>()
    private val pendingChatLoads = mutableMapOf<Long, Any>()
    private val interruptedDuringHold = mutableSetOf<ChatListFilterTarget>()

    private var epoch = 0L
    // Changes even when a user leaves and later revisits the same folder.
    private var selectionVersion = 0L
    private var backgroundScope = newBackgroundScope()

    private fun newBackgroundScope(): CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    suspend fun handleUpdate(update: Update, access: ArchiveAccess) {
        if (!access.current()) return
        when (update) {
            is UpdateNewChat -> onNewChat(update.chat, access)
            is UpdateChatFolders -> onChatFolders(update, access)
            is UpdateUnreadChatCount -> onUnreadChatCount(update, access)
            is UpdateChatPosition -> onChatPosition(update.chatId, update.position, access)
            is UpdateChatLastMessage -> onChatLastMessage(update, access)
            is UpdateMessageContent -> onMessageContent(update, access)
            // TDLib 1.8.71 can deliver a full replacement position set in
            // this update instead of UpdateChatPosition. Draft content and
            // writes stay exclusively in the draft controller.
            is UpdateChatDraftMessage -> onCompletePositions(update.chatId, update.positions, access)
            is UpdateChatTitle -> onChatTitle(update.chatId, update.title, access)
            is UpdateChatReadInbox -> onChatReadInbox(update.chatId, update.unreadCount, access)
            is UpdateChatIsMarkedAsUnread -> onChatMarkedUnread(update.chatId, update.isMarkedAsUnread, access)
            is UpdateChatPhoto -> loadChatInBackground(update.chatId, access, forceRefresh = true)
            // Authorization resets and held-identity recovery are serialized by
            // TdGateway; a bare update must never reset a newer account.
            else -> Unit
        }
    }

    override suspend fun selectChatList(target: ChatListFilterTarget): Result<Unit> = runCatchingExceptCancellation {
        val access = accessProvider() ?: throw ArchiveOwnerChanged()
        val resolved = cacheLock.withLock {
            access.requireCurrent()
            when (target) {
            ChatListFilterTarget.Main -> ChatListFilterTarget.Main
            is ChatListFilterTarget.Folder -> {
                val valid = validFolderSelection(_chatFolders.value, target.folderId)
                require(valid != null) { "Chat folder ${target.folderId} does not exist" }
                ChatListFilterTarget.Folder(valid)
            }
            }.also {
                if (_activeChatList.value != it) selectionVersion++
                _activeChatList.value = it
            }
        }
        access.requireCurrent()
        publishListsNow(fullRebuild = false)
        when (resolved) {
            ChatListFilterTarget.Main -> {
                if (!_mainLoadState.value.loadedOnce) loadMorePage(resolved, 50, access)
            }
            is ChatListFilterTarget.Folder -> {
                val state = _folderLoadStates.value[resolved.folderId]
                if (state == null || !state.loadedOnce) loadMorePage(resolved, 100, access)
            }
        }
        // Background preloading can commit the requested rows after the first
        // flush but before the loadedOnce check (including a shared GetChat
        // hydration from another folder). Even a no-op page load can observe
        // those cached rows before its publisher runs. Flush the committed
        // projection before returning, without another network request.
        // publishListsInternal reads the CURRENT target, not this invocation's
        // resolved target, so a newer selection is not overwritten.
        access.requireCurrent()
        publishListsNow(fullRebuild = false)
        access.requireCurrent()
    }

    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int): Result<Unit> = runCatchingExceptCancellation {
        require(folderId > 0 && _chatFolders.value.folders.any { it.id == folderId }) {
            "Chat folder $folderId does not exist"
        }
        val access = accessProvider() ?: throw ArchiveOwnerChanged()
        loadMorePage(ChatListFilterTarget.Folder(folderId), limit, access)
    }

    override suspend fun loadMoreMainChats(limit: Int): Result<Unit> = runCatchingExceptCancellation {
        val access = accessProvider() ?: throw ArchiveOwnerChanged()
        loadMorePage(ChatListFilterTarget.Main, limit, access)
    }

    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int): List<FolderChatItem> {
        if (target is ChatListFilterTarget.Folder &&
            _chatFolders.value.folders.none { it.id == target.folderId }
        ) return emptyList()
        val access = accessProvider() ?: return emptyList()
        loadMorePage(target, limit, access)
        return snapshotFor(target, access)
    }

    private suspend fun snapshotFor(target: ChatListFilterTarget, access: ArchiveAccess): List<FolderChatItem> = cacheLock.withLock {
        if (!access.current()) return@withLock emptyList()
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
    private suspend fun loadMorePage(target: ChatListFilterTarget, limit: Int, access: ArchiveAccess) {
        access.requireCurrent()
        val mutex = lockFor(target)
        mutex.withLock page@{
            access.requireCurrent()
            val generation = cacheLock.withLock cache@{
                access.requireCurrent()
                if (target is ChatListFilterTarget.Folder &&
                    _chatFolders.value.folders.none { it.id == target.folderId }) return@cache null
                val state = loadState(target)
                if (!state.hasMore || state.loading) return@cache null
                updateLoadState(target) { it.copy(loading = true, error = false) }
                epoch
            } ?: return@page
            val chatList = target.toChatList()
            try {
                var hasMore = true
                try {
                    access.dispatch(LoadChats(chatList = chatList, limit = limit))
                } catch (e: Throwable) {
                    if (TdErrorClassification.isNotFound(e)) hasMore = false else throw e
                }
                access.requireCurrent()
                if (generation != epoch) throw ArchiveOwnerChanged()
                val window: Int? = cacheLock.withLock {
                    if (generation != epoch || !access.current()) {
                        null
                    } else if (hasMore) {
                        val next = ((listWindows[target] ?: 0) + limit).coerceAtMost(MAX_CHAT_WINDOW)
                        listWindows[target] = next
                        next
                    } else {
                        maxOf(listWindows[target] ?: 0, limit)
                    }
                }
                if (window == null) throw ArchiveOwnerChanged()
                refreshChatIds(chatList, window, generation, access)
                cacheLock.withLock {
                    access.requireCurrent()
                    if (generation != epoch) throw ArchiveOwnerChanged()
                    updateLoadState(target) {
                        // The presentation window cannot grow beyond MAX_CHAT_WINDOW.
                        // Like Archive, stop pagination after a successful capped read even
                        // if TDLib still reports more; native position updates remain independent.
                        it.copy(loading = false, hasMore = hasMore && window < MAX_CHAT_WINDOW, loadedOnce = true, error = false)
                    }
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    cacheLock.withLock {
                        if (generation == epoch) {
                            if (!access.current()) interruptedDuringHold += target
                            updateLoadState(target) {
                                it.copy(loading = false, error = e !is CancellationException &&
                                    e !is ArchiveOwnerChanged && access.current())
                            }
                        }
                    }
                }
                throw e
            }
        }
    }

    /** Archive stays independent of selected Main/custom folder and their cursors. */
    internal suspend fun loadArchivePage(access: ArchiveAccess, limit: Int): Result<Unit> =
        runCatchingExceptCancellation {
            val (lock, version) = cacheLock.withLock {
                access.requireCurrent()
                archivePageLock to archiveLoadVersion
            }
            lock.withLock page@{
                val generation = cacheLock.withLock cache@{
                    access.requireCurrent()
                    if (version != archiveLoadVersion) throw ArchiveOwnerChanged()
                    val state = _archiveLoadState.value
                    if (!state.hasMore || state.loading) return@cache null
                    _archiveLoadState.value = state.copy(loading = true, error = false)
                    epoch
                } ?: return@page
                val pageSize = limit.coerceIn(1, 100)
                try {
                    var hasMore = true
                    try { access.dispatch(LoadChats(chatList = ChatListArchive, limit = pageSize)) }
                    catch (e: Throwable) {
                        if (TdErrorClassification.isNotFound(e)) hasMore = false else throw e
                    }
                    val next = cacheLock.withLock {
                        access.requireCurrent()
                        if (generation != epoch || version != archiveLoadVersion) throw ArchiveOwnerChanged()
                        if (hasMore) (archiveWindow + pageSize).coerceAtMost(MAX_CHAT_WINDOW)
                        else maxOf(archiveWindow, pageSize)
                    }
                    refreshChatIds(ChatListArchive, next, generation, access)
                    cacheLock.withLock {
                        access.requireCurrent()
                        if (generation != epoch || version != archiveLoadVersion) throw ArchiveOwnerChanged()
                        archiveWindow = next
                        _archiveLoadState.value = ChatFolderLoadState(
                            loading = false, hasMore = hasMore && next < MAX_CHAT_WINDOW, loadedOnce = true,
                        )
                    }
                } catch (e: Throwable) {
                    withContext(NonCancellable) {
                        cacheLock.withLock {
                            if (generation == epoch && version == archiveLoadVersion) _archiveLoadState.update {
                                it.copy(loading = false, error = e !is CancellationException &&
                                    e !is ArchiveOwnerChanged && access.current())
                            }
                        }
                    }
                    throw e
                }
            }
        }

    private fun FolderChatItem.matchesArchiveTarget(target: Boolean): Boolean =
        if (target) isArchived() && order <= 0L else !isArchived() && order > 0L

    private fun confirmMoveLocked(item: FolderChatItem) {
        moves[item.id]?.let { move ->
            if (item.matchesArchiveTarget(move.target)) move.confirmed.complete(Unit)
        }
    }

    private fun publishPendingMovesLocked() {
        _archivePendingMoves.value = moves.keys + reconcilingMoves
    }

    private fun resolveHeldMoveLocked(chatId: Long) {
        if (reconcilingMoves.remove(chatId)) {
            publishPendingMovesLocked()
            if (reconcilingMoves.isEmpty()) _archiveReconciliationError.value = false
        }
    }

    private fun clearMovesLocked(keepForReconciliation: Boolean = false) {
        if (keepForReconciliation) reconcilingMoves += moves.keys else reconcilingMoves.clear()
        reconciliationLock = Mutex()
        _archiveReconciliationError.value = false
        moves.values.forEach { it.confirmed.completeExceptionally(ArchiveOwnerChanged()) }
        moves.clear()
        publishPendingMovesLocked()
    }

    /** RPC acknowledgement is not membership. Keep the reservation through
     * an authoritative position update, or a bounded GetChat reconciliation. */
    internal suspend fun moveArchiveChat(access: ArchiveAccess, chatId: Long, archived: Boolean): Result<Unit> =
        runCatchingExceptCancellation {
            val move = cacheLock.withLock {
                access.requireCurrent()
                val item = chatCache[chatId] ?: error("Положение чата изменилось")
                require(chatId != 0L && chatId !in moves && chatId !in reconcilingMoves && chatId !in pinRequests && chatId !in unreadRequests &&
                    (if (archived) item.order > 0L && !item.isArchived() else item.isArchived())) {
                    "Положение чата изменилось или перенос уже выполняется"
                }
                ArchiveMove(archived).also {
                    moves[chatId] = it
                    publishPendingMovesLocked()
                }
            }
            // Independent, account-scoped task preserves the reservation even if
            // the originating view closes. Identity reset cancels the worker.
            val task = backgroundScope.async {
                try {
                    val list: ChatList = if (archived) ChatListArchive else ChatListMain
                    val acknowledged = withTimeoutOrNull(ARCHIVE_MOVE_RPC_TIMEOUT_MS) {
                        access.dispatch(AddChatToList(chatId = chatId, chatList = list))
                        true
                    } == true
                    val confirmed = if (acknowledged) withTimeoutOrNull(moveConfirmTimeoutMs) {
                        move.confirmed.await()
                        true
                    } == true else false
                    if (!confirmed) {
                        access.requireCurrent()
                        withTimeoutOrNull(ARCHIVE_RECONCILE_TIMEOUT_MS) { reconcileArchiveMove(access, chatId) }
                        check(move.confirmed.isCompleted && cacheLock.withLock {
                            access.current() && chatCache[chatId]?.matchesArchiveTarget(archived) == true
                        }) { "Telegram не подтвердил перенос чата" }
                    }
                    access.requireCurrent()
                    // Publish confirmed membership before releasing the UI action.
                    publishListsNow(fullRebuild = false)
                    access.requireCurrent()
                } finally {
                    withContext(NonCancellable) {
                        cacheLock.withLock {
                            if (moves[chatId] === move) {
                                // A stale probe may finish before hold invalidation reaches
                                // the cache. Retain the uncertain request identity in that case.
                                if (!access.current()) reconcilingMoves += chatId
                                moves.remove(chatId)
                                publishPendingMovesLocked()
                            }
                        }
                    }
                }
            }
            task.await()
        }

    /** Explicit absolute pin/unpin, never optimistic. A superseded or held
     * request cannot mutate a new list/account; the native RPC is sent once. */
    internal suspend fun changePin(
        access: ArchiveAccess, target: ChatListFilterTarget, chatId: Long,
        expectedPinned: Boolean, canDispatch: () -> Boolean,
    ): Result<Unit> = runCatchingExceptCancellation {
        fun selected() = _activeChatList.value == target &&
            (target !is ChatListFilterTarget.Folder || _chatFolders.value.folders.any { it.id == target.folderId })
        val token = Any()
        val (generation, selectedVersion) = cacheLock.withLock {
            access.requireCurrent()
            require(canDispatch() && selected() && chatId != 0L && chatId !in pinRequests && chatId !in unreadRequests &&
                chatId !in moves && chatId !in reconcilingMoves &&
                chatCache[chatId]?.pinPosition(target)?.pinned == expectedPinned) {
                "Состояние списка изменилось"
            }
            pinRequests[chatId] = token
            _chatListPinPending.value = pinRequests.keys.toSet()
            epoch to selectionVersion
        }
        // Keep reservation if the menu/view coroutine is canceled after
        // dispatch. Auth invalidation cancels the account-scoped task.
        val task = backgroundScope.async {
            try {
                val before = readPinState(access, target, chatId, generation, token)
                    ?: error("Не удалось проверить закрепление")
                require(before.pinned == expectedPinned) { "Состояние закрепления изменилось" }
                // Compare native positions again under the identity dispatch
                // lock, immediately before starting the only write.
                val desired = !expectedPinned
                var attempted = false
                val response = withTimeoutOrNull(ARCHIVE_MOVE_RPC_TIMEOUT_MS) {
                    runCatchingExceptCancellation {
                        access.dispatchChecked(ToggleChatIsPinned(
                            chatList = target.toChatList(), chatId = chatId, isPinned = desired,
                        )) {
                            cacheLock.withLock {
                                val valid = access.current() && generation == epoch &&
                                    pinRequests[chatId] === token && canDispatch() && selected() &&
                                    selectionVersion == selectedVersion &&
                                    chatId !in moves && chatId !in reconcilingMoves && chatId !in unreadRequests &&
                                    (chatVersions[chatId] ?: 0L) == before.version &&
                                    chatCache[chatId]?.pinPosition(target)?.pinned == expectedPinned
                                if (valid) attempted = true
                                valid
                            }
                        }
                    }
                }
                access.requireCurrent()
                // Ack alone is not order or membership. Re-read authoritative
                // positions after success, timeout or error; never retry the write.
                if (!attempted) {
                    response?.getOrThrow()
                    error("Состояние списка изменилось")
                }
                val after = readPinState(access, target, chatId, generation, token, acceptNewer = true)
                check(after?.pinned == desired) { "Telegram не подтвердил закрепление чата" }
                access.requireCurrent()
            } finally {
                withContext(NonCancellable) {
                    cacheLock.withLock {
                        if (pinRequests[chatId] === token) {
                            pinRequests.remove(chatId)
                            _chatListPinPending.value = pinRequests.keys.toSet()
                        }
                    }
                }
            }
        }
        task.await()
    }

    /** Set the independent native marker true; never send a read/view receipt. */
    internal suspend fun markUnread(
        access: ArchiveAccess, target: ChatListFilterTarget, chatId: Long, canDispatch: () -> Boolean,
    ): Result<Unit> = runCatchingExceptCancellation {
        fun selected() = _activeChatList.value == target &&
            (target !is ChatListFilterTarget.Folder || _chatFolders.value.folders.any { it.id == target.folderId })
        fun available() = chatCache[chatId]?.let {
            it.pinPosition(target) != null && !it.isMarkedAsUnread && it.unreadCount == 0
        } == true && chatId !in moves && chatId !in reconcilingMoves && chatId !in pinRequests
        val token = Any()
        val (generation, selectedVersion) = cacheLock.withLock {
            access.requireCurrent()
            require(chatId != 0L && selected() && canDispatch() && available() && chatId !in unreadRequests) {
                "Состояние списка изменилось"
            }
            unreadRequests[chatId] = token
            _chatListUnreadPending.value = unreadRequests.keys.toSet()
            epoch to selectionVersion
        }
        // Account-scoped work owns its reservation past originating menu cancellation.
        val task = backgroundScope.async {
            try {
                val before = readUnreadState(access, target, chatId, generation, token)
                    ?: error("Не удалось проверить отметку чата")
                require(!before.marked && before.unreadCount == 0 && before.member) { "Чат уже непрочитан или недоступен" }
                var dispatchedMarkerVersion: Long? = null
                val response = withTimeoutOrNull(ARCHIVE_MOVE_RPC_TIMEOUT_MS) {
                    runCatchingExceptCancellation {
                        access.dispatchChecked(ToggleChatIsMarkedAsUnread(chatId = chatId, isMarkedAsUnread = true)) {
                            cacheLock.withLock {
                                val valid = access.current() && generation == epoch &&
                                    unreadRequests[chatId] === token && canDispatch() && selected() &&
                                    selectedVersion == selectionVersion && available() &&
                                    (chatVersions[chatId] ?: 0L) == before.version &&
                                    markerStampLocked(chatId).version == before.markerVersion
                                if (valid) dispatchedMarkerVersion = before.markerVersion
                                valid
                            }
                        }
                    }
                }
                access.requireCurrent()
                val dispatched = dispatchedMarkerVersion
                if (dispatched == null) {
                    response?.getOrThrow()
                    error("Состояние списка изменилось")
                }
                // Acknowledgement is not proof. A bounded fresh GetChat or a
                // positive explicit native marker Update after this dispatch is
                // sufficient; a failing/hanging readback must not discard that Update.
                val after = runCatchingExceptCancellation {
                    readUnreadState(access, target, chatId, generation, token, acceptNewer = true)
                }.getOrNull()
                val confirmed = cacheLock.withLock {
                    access.requireCurrent()
                    if (generation != epoch || unreadRequests[chatId] !== token) throw ArchiveOwnerChanged()
                    val stamp = markerStampLocked(chatId)
                    chatCache[chatId]?.isMarkedAsUnread == true &&
                        (after?.marked == true || (stamp.positiveUpdateVersion?.let { it > dispatched } == true))
                }
                check(confirmed) { "Telegram не подтвердил отметку чата" }
                publishListsNow(fullRebuild = false)
                cacheLock.withLock {
                    access.requireCurrent()
                    if (generation != epoch || unreadRequests[chatId] !== token) throw ArchiveOwnerChanged()
                    check(chatCache[chatId]?.isMarkedAsUnread == true) { "Telegram не подтвердил отметку чата" }
                }
            } finally {
                withContext(NonCancellable) {
                    cacheLock.withLock {
                        if (unreadRequests[chatId] === token) {
                            if (!access.current()) unreadRecoveryIds += chatId
                            unreadRequests.remove(chatId)
                            _chatListUnreadPending.value = unreadRequests.keys.toSet()
                        }
                    }
                }
            }
        }
        task.await()
    }

    private data class UnreadState(
        val marked: Boolean, val unreadCount: Int, val member: Boolean, val version: Long, val markerVersion: Long,
    )

    private suspend fun readUnreadState(
        access: ArchiveAccess, target: ChatListFilterTarget, chatId: Long,
        generation: Long, token: Any, acceptNewer: Boolean = false,
    ): UnreadState? {
        val start = cacheLock.withLock {
            access.requireCurrent()
            if (generation != epoch || unreadRequests[chatId] !== token) throw ArchiveOwnerChanged()
            (chatVersions[chatId] ?: 0L) to markerStampLocked(chatId).version
        }
        val chat = withTimeoutOrNull(ARCHIVE_RECONCILE_TIMEOUT_MS) {
            access.dispatch(GetChat(chatId = chatId)) as Chat
        } ?: return null
        if (chat.id != chatId || chat.positions.count { it.list == target.toChatList() } > 1) return null
        val confirmed = cacheLock.withLock {
            access.requireCurrent()
            if (generation != epoch || unreadRequests[chatId] !== token) throw ArchiveOwnerChanged()
            val version = chatVersions[chatId] ?: 0L
            val previous = chatCache[chatId] ?: return@withLock null
            val markerVersion = markerStampLocked(chatId).version
            // Pre-dispatch still needs an exact current full row for membership
            // and unread-count checks. Post-dispatch, unrelated row changes
            // cannot hide a valid native marker from this fresh GetChat.
            if (!acceptNewer && (version != start.first || markerVersion != start.second)) return@withLock null
            // Any newer marker observation (including an equal native full
            // snapshot or explicit Update) dominates an older GetChat result.
            if (markerVersion != start.second)
                return@withLock UnreadState(previous.isMarkedAsUnread, previous.unreadCount,
                    previous.pinPosition(target) != null, version, markerVersion)
            // This targeted reread installs ONLY the independent marker.
            // Neither unread message counts nor list positions are fabricated.
            val updated = previous.copy(isMarkedAsUnread = chat.isMarkedAsUnread)
            observeFullMarkerLocked(updated)
            // Fence earlier full reads even when this marker receipt is equal.
            chatVersions[chatId] = version + 1
            if (updated != previous) {
                chatCache[chatId] = updated
                pendingChangedIds += chatId
            }
            UnreadState(chat.isMarkedAsUnread, chat.unreadCount.coerceAtLeast(0),
                chat.positions.any { it.list == target.toChatList() && it.order > 0L },
                chatVersions[chatId] ?: version, markerStampLocked(chatId).version)
        }
        access.requireCurrent()
        publishListsNow(fullRebuild = false)
        access.requireCurrent()
        return confirmed
    }

    private data class PinState(val pinned: Boolean?, val version: Long)

    private fun FolderChatItem.pinPosition(target: ChatListFilterTarget): FolderChatPosition? = when (target) {
        ChatListFilterTarget.Main -> FolderChatPosition(order, isPinned).takeIf { it.order > 0L }
        is ChatListFilterTarget.Folder -> folderPositions[target.folderId]?.takeIf { it.order > 0L }
    }

    /** Native GetChat carries full positions. A newer native update wins a
     * concurrent read; a fresh snapshot updates ordering, not other fields. */
    private suspend fun readPinState(
        access: ArchiveAccess, target: ChatListFilterTarget, chatId: Long,
        generation: Long, token: Any, acceptNewer: Boolean = false,
    ): PinState? {
        val start = cacheLock.withLock {
            access.requireCurrent()
            if (generation != epoch || pinRequests[chatId] !== token) throw ArchiveOwnerChanged()
            chatVersions[chatId] ?: 0L
        }
        val chat = withTimeoutOrNull(ARCHIVE_RECONCILE_TIMEOUT_MS) {
            access.dispatch(GetChat(chatId = chatId)) as Chat
        } ?: return null
        if (chat.id != chatId || chat.positions.count { it.list == target.toChatList() } > 1) return null
        val confirmed = cacheLock.withLock {
            access.requireCurrent()
            if (generation != epoch || pinRequests[chatId] !== token) throw ArchiveOwnerChanged()
            // Never install a stale full snapshot over newer chat positions.
            val version = chatVersions[chatId] ?: 0L
            val previous = chatCache[chatId] ?: return@withLock null
            if (version != start) return@withLock if (acceptNewer)
                PinState(previous.pinPosition(target)?.pinned, version) else null
            val updated = previous.withPositions(chat.positions)
            if (updated != previous) {
                chatCache[chatId] = updated
                chatVersions[chatId] = start + 1
                pendingChangedIds += chatId
            }
            PinState(updated.pinPosition(target)?.pinned, chatVersions[chatId] ?: start)
        }
        access.requireCurrent()
        publishListsNow(fullRebuild = false)
        access.requireCurrent()
        return confirmed
    }

    private suspend fun reconcileArchiveMove(access: ArchiveAccess, chatId: Long) {
        val (generation, startVersion) = cacheLock.withLock {
            access.requireCurrent()
            epoch to (chatVersions[chatId] ?: 0L)
        }
        val chat = access.dispatch(GetChat(chatId = chatId)) as Chat
        if (chat.id != chatId) return
        val item = chat.toFolderChatItem(access.acceptChat(chat), concealment())
        val changed = cacheLock.withLock {
            if (!access.current() || generation != epoch) return@withLock false
            // Newer complete or individual native positions always win a stale response.
            if ((chatVersions[chatId] ?: 0L) != startVersion) return@withLock false
            val existing = chatCache[chatId]
            observeFullMarkerLocked(item)
            chatVersions[chatId] = startVersion + 1
            if (existing != item) {
                chatCache[chatId] = item
                if (existing == null) pendingFullRebuild = true else pendingChangedIds += chatId
            }
            confirmMoveLocked(item)
            resolveHeldMoveLocked(chatId)
            existing != item
        }
        if (changed) publisher.request()
    }

    private suspend fun refreshChatIds(
        chatList: ChatList, limit: Int, generation: Long, access: ArchiveAccess,
    ) {
        fun current() = generation == epoch && access.current()
        val ids = (access.dispatch(GetChats(chatList = chatList, limit = limit)) as Chats).chatIds
        if (!current()) return
        val targets = cacheLock.withLock {
            if (!current()) return@withLock emptyMap()
            ids.filter { id -> id !in refreshedChatIds || id in reconcilingMoves ||
                (chatList is ChatListArchive && chatCache[id]?.isArchived() != true) }
                .associateWith { id -> chatVersions[id] ?: 0L }
        }
        val loaded = if (targets.isEmpty()) emptyList() else fetchChatsBounded(targets, generation, access)
        if (!current()) return
        val changedIds = mutableSetOf<Long>()
        val staleUnknownIds = mutableSetOf<Long>()
        cacheLock.withLock {
            if (!current()) return@withLock
            for (item in loaded) {
                val startVersion = targets[item.id] ?: 0L
                val existing = chatCache[item.id]
                val currentVersion = chatVersions[item.id] ?: 0L
                if (existing == null && currentVersion != startVersion) {
                    // An authoritative position (even order=0) arrived before first
                    // hydration. Do not insert stale positions or mark this id refreshed.
                    staleUnknownIds += item.id
                    continue
                }
                val fullReceipt = existing == null || currentVersion == startVersion
                val merged = if (fullReceipt) item else mergeStaleChatItem(checkNotNull(existing), item)
                refreshedChatIds += item.id
                if (fullReceipt) observeFullMarkerLocked(item)
                // A stale merge retains the existing marker; it is not a
                // receipt for that field even if the avatar changed.
                if (fullReceipt || merged != existing) chatVersions[item.id] = currentVersion + 1
                if (merged != existing) {
                    chatCache[item.id] = merged
                    changedIds += item.id
                }
                confirmMoveLocked(merged)
                if (currentVersion == startVersion) resolveHeldMoveLocked(item.id)
            }
            if (changedIds.isNotEmpty()) pendingFullRebuild = true
        }
        if (changedIds.isNotEmpty() && current()) publishListsNow(fullRebuild = true)
        if (current()) staleUnknownIds.forEach { loadChatInBackground(it, access, forceRefresh = true) }
    }

    private suspend fun fetchChatsBounded(
        targets: Map<Long, Long>, generation: Long, access: ArchiveAccess,
    ): List<FolderChatItem> = coroutineScope {
        val result = mutableListOf<FolderChatItem>()
        for (chunk in targets.keys.chunked(GET_CHAT_CONCURRENCY)) {
            val batch = chunk.map { id ->
                async {
                    val chat = try { access.dispatch(GetChat(chatId = id)) as Chat }
                    catch (e: CancellationException) { throw e }
                    catch (e: ArchiveOwnerChanged) { throw e }
                    catch (_: Exception) { return@async null }
                    if (generation != epoch || !access.current() || chat.id != id) return@async null
                    chat.toFolderChatItem(access.acceptChat(chat), concealment())
                }
            }.awaitAll()
            batch.filterNotNullTo(result)
        }
        result
    }

    private suspend fun onNewChat(chat: Chat, access: ArchiveAccess) {
        val item = try { chat.toFolderChatItem(access.acceptChat(chat), concealment()) }
        catch (e: CancellationException) { throw e }
        catch (_: ArchiveOwnerChanged) { return }
        val changed = cacheLock.withLock {
            if (!access.current()) return@withLock false
            val existing = chatCache[chat.id]
            confirmMoveLocked(item)
            resolveHeldMoveLocked(chat.id)
            observeFullMarkerLocked(item)
            chatVersions[chat.id] = (chatVersions[chat.id] ?: 0L) + 1
            if (existing == item) false else {
                val isNew = existing == null
                chatCache[chat.id] = item
                if (isNew) pendingFullRebuild = true else pendingChangedIds += chat.id
                true
            }
        }
        if (changed) publisher.request()
    }

    /** Exact GetChatFolder readback can reconcile a title if no newer full native
     * folder update raced it. The caller holds its receipt-time identity lock. */
    internal suspend fun applyVerifiedFolderName(id: Int, title: String, current: () -> Boolean): Boolean =
        cacheLock.withLock {
            val state = _chatFolders.value
            if (!current() || !state.initialized || state.folders.none { it.id == id }) return@withLock false
            _chatFolders.value = state.copy(folders = state.folders.map {
                if (it.id == id) it.copy(title = title) else it
            })
            current()
        }

    private suspend fun onChatFolders(update: UpdateChatFolders, access: ArchiveAccess) {
        val newIds = cacheLock.withLock {
            if (!access.current()) return@withLock null
            val oldIds = _chatFolders.value.folders.map { it.id }.toSet()
            val folders = update.chatFolders.map { info ->
                ChatFolderSummary(
                    id = info.id,
                    title = info.name.text.text,
                    iconName = info.icon.name,
                    unreadChats = folderUnreadCounts[info.id],
                    colorId = info.colorId,
                    isShareable = info.isShareable,
                )
            }.distinctBy { it.id }
            val activeIds = folders.map { it.id }.toSet()
            val removed = oldIds - activeIds
            removed.forEach { id ->
                folderUnreadCounts.remove(id)
                listWindows.remove(ChatListFilterTarget.Folder(id))
            }
            if (removed.isNotEmpty()) {
                chatCache.entries.forEach { entry ->
                    val current = entry.value
                    if (current.folderPositions.keys.any { it in removed }) {
                        entry.setValue(current.copy(folderPositions = current.folderPositions.filterKeys { it !in removed }))
                        chatVersions[entry.key] = (chatVersions[entry.key] ?: 0L) + 1
                    }
                }
            }
            pendingFullRebuild = true
            _chatFolders.value = ChatFoldersSnapshot(
                initialized = true, folders = folders, mainChatListPosition = update.mainChatListPosition,
            )
            _folderLoadStates.update { states -> activeIds.associateWith { id -> states[id] ?: ChatFolderLoadState() } }
            val active = _activeChatList.value
            if (active is ChatListFilterTarget.Folder && active.folderId !in activeIds) {
                selectionVersion++
                _activeChatList.value = ChatListFilterTarget.Main
            }
            activeIds - oldIds
        } ?: return
        // Never block the update collector on native requests or publishLock.
        publisher.request()
        newIds.forEach { id ->
            backgroundScope.launch {
                try { loadMorePage(ChatListFilterTarget.Folder(id), 100, access) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {}
            }
        }
    }

    private suspend fun onUnreadChatCount(update: UpdateUnreadChatCount, access: ArchiveAccess) {
        val list = update.chatList
        if (list is ChatListFolder) {
            val id = list.chatFolderId
            val unread = update.unreadCount.coerceAtLeast(0)
            cacheLock.withLock {
                if (!access.current()) return@withLock
                folderUnreadCounts[id] = unread
                _chatFolders.update { previous ->
                    previous.copy(folders = previous.folders.map { folder ->
                        if (folder.id == id) folder.copy(unreadChats = unread) else folder
                    })
                }
            }
        }
    }

    private fun ChatPosition.isListPosition(): Boolean =
        list is ChatListMain || list is ChatListFolder || list is ChatListArchive

    private suspend fun onChatPosition(chatId: Long, position: ChatPosition, access: ArchiveAccess) {
        if (!position.isListPosition()) return
        var changed = false
        var loadMissing = false
        var reconcile = false
        cacheLock.withLock {
            if (!access.current()) return@withLock
            reconcile = chatId in reconcilingMoves
            val existing = chatCache[chatId]
            if (existing == null) {
                // A zero order is as authoritative as a positive order. Fence
                // every unknown-chat hydration that started before this update.
                chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
                loadMissing = position.order > 0L
            } else {
                val updated = existing.withSinglePosition(position)
                // Even an identical position fences an older full GetChat result.
                chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
                if (updated != existing) {
                    chatCache[chatId] = updated
                    pendingChangedIds += chatId
                    changed = true
                }
                confirmMoveLocked(updated)
            }
        }
        if (changed) publisher.request()
        if (reconcile) loadChatInBackground(chatId, access, forceRefresh = true)
        else if (loadMissing) loadChatInBackground(chatId, access)
    }

    private suspend fun onChatLastMessage(update: UpdateChatLastMessage, access: ArchiveAccess) {
        val previews = concealment()
        val version = previews.version
        val body = update.lastMessage?.let { message ->
            if (previews.masks(update.chatId, message.id, version)) CONCEALED_MESSAGE_TEXT
            else try { message.previewText() } catch (_: Exception) { message.chatBody() }
        }.orEmpty()
        val preview = update.lastMessage?.toPreviewFields()
        onCompletePositions(update.chatId, update.positions, access) { existing ->
            existing.copy(
                lastMessage = body,
                lastMessageId = update.lastMessage?.id,
                previewVersion = version,
                lastMessageTime = preview?.time ?: existing.lastMessageTime,
                lastMessageOutgoing = preview?.outgoing ?: existing.lastMessageOutgoing,
                lastMessageRead = preview?.read ?: existing.lastMessageRead,
            )
        }
    }

    /** TDLib may update a last message's content without another
     * UpdateChatLastMessage. Fence old GetChat hydration and replace only the
     * matching preview, leaving membership, avatar, counters and order intact. */
    private suspend fun onMessageContent(update: UpdateMessageContent, access: ArchiveAccess) {
        val secluded = update.newContent.hasConcealedDisplayText()
        var changed = false
        cacheLock.withLock {
            if (!access.current()) return@withLock
            val existing = chatCache[update.chatId]
            if (secluded || existing?.lastMessageId == update.messageId) {
                chatVersions[update.chatId] = (chatVersions[update.chatId] ?: 0L) + 1
            }
            if (existing != null && existing.lastMessageId == update.messageId) {
                val row = existing.copy(
                    lastMessage = update.newContent.previewText(),
                    previewVersion = concealment().version,
                )
                if (row != existing) {
                    chatCache[update.chatId] = row
                    pendingChangedIds += update.chatId
                    changed = true
                }
            }
        }
        if (changed) publisher.request()
    }

    /** Complete positions fence older hydration and resolve an uncertain move
     * only under the exact receipt owner/probe. Neither the draft payload nor a
     * native mutation is needed to update list membership here.
     */
    private suspend fun onCompletePositions(
        chatId: Long,
        positions: List<ChatPosition>,
        access: ArchiveAccess,
        updatePreview: (FolderChatItem) -> FolderChatItem = { it },
    ) {
        var changed = false
        var loadMissing = false
        cacheLock.withLock {
            if (!access.current()) return@withLock
            val existing = chatCache[chatId]
            chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
            if (existing == null) {
                loadMissing = positions.any { it.order > 0L && it.isListPosition() }
            } else {
                val updated = updatePreview(existing).withPositions(positions)
                if (updated != existing) {
                    chatCache[chatId] = updated
                    pendingChangedIds += chatId
                    changed = true
                }
                confirmMoveLocked(updated)
                // Complete native positions, unlike a single position, resolve
                // the held request to authoritative membership in either direction.
                resolveHeldMoveLocked(chatId)
            }
        }
        if (changed) publisher.request()
        if (loadMissing) loadChatInBackground(chatId, access)
    }

    private suspend fun onChatTitle(chatId: Long, title: String, access: ArchiveAccess) {
        val changed = cacheLock.withLock {
            if (!access.current()) return@withLock false
            val existing = chatCache[chatId] ?: return@withLock false
            if (existing.title == title) return@withLock false
            chatCache[chatId] = existing.copy(title = title)
            chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
            pendingChangedIds += chatId
            true
        }
        if (changed) publisher.request()
    }

    private suspend fun onChatReadInbox(chatId: Long, unreadCount: Int, access: ArchiveAccess) {
        val unread = unreadCount.coerceAtLeast(0)
        val changed = cacheLock.withLock {
            if (!access.current()) return@withLock false
            val existing = chatCache[chatId] ?: return@withLock false
            if (existing.unreadCount == unread) return@withLock false
            chatCache[chatId] = existing.copy(unreadCount = unread)
            chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
            pendingChangedIds += chatId
            true
        }
        if (changed) publisher.request()
    }

    private suspend fun onChatMarkedUnread(chatId: Long, marked: Boolean, access: ArchiveAccess) {
        var changed = false
        var missing = false
        cacheLock.withLock {
            if (!access.current() || chatId == 0L) return@withLock
            // An identical native marker also fences older GetChat responses.
            observeMarkerLocked(chatId, marked, explicitUpdate = true)
            chatVersions[chatId] = (chatVersions[chatId] ?: 0L) + 1
            val previous = chatCache[chatId]
            if (previous == null) missing = true
            else if (previous.isMarkedAsUnread != marked) {
                chatCache[chatId] = previous.copy(isMarkedAsUnread = marked)
                pendingChangedIds += chatId
                changed = true
            }
        }
        if (changed) publisher.request()
        if (missing) loadChatInBackground(chatId, access)
    }

    private suspend fun loadChatInBackground(
        chatId: Long, access: ArchiveAccess, forceRefresh: Boolean = false, retryUnknown: Boolean = true,
    ) {
        val start = cacheLock.withLock {
            if (!access.current()) return@withLock null
            if (!forceRefresh && chatCache.containsKey(chatId)) return@withLock null
            if (chatId in pendingChatLoads) return@withLock null
            val token = Any()
            pendingChatLoads[chatId] = token
            Triple(epoch, chatVersions[chatId] ?: 0L, token)
        } ?: return
        val (generation, startVersion, token) = start
        backgroundScope.launch {
            var staleUnknown = false
            try {
                val chat = try { access.dispatch(GetChat(chatId = chatId)) as Chat }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return@launch }
                if (generation != epoch || !access.current() || chat.id != chatId) return@launch
                val avatar = try { access.acceptChat(chat) }
                catch (e: CancellationException) { throw e }
                catch (_: ArchiveOwnerChanged) { return@launch }
                val item = chat.toFolderChatItem(avatar, concealment())
                val changed = cacheLock.withLock {
                    if (generation != epoch || !access.current()) return@withLock false
                    val existing = chatCache[chatId]
                    val currentVersion = chatVersions[chatId] ?: 0L
                    if (existing == null && currentVersion != startVersion) {
                        staleUnknown = true
                        return@withLock false
                    }
                    val fullReceipt = existing == null || currentVersion == startVersion
                    val merged = if (fullReceipt) item else mergeStaleChatItem(checkNotNull(existing), item)
                    confirmMoveLocked(merged)
                    if (currentVersion == startVersion) resolveHeldMoveLocked(chatId)
                    if (fullReceipt) observeFullMarkerLocked(item)
                    if (fullReceipt || merged != existing) chatVersions[chatId] = currentVersion + 1
                    if (merged == existing) false else {
                        val isNew = existing == null
                        chatCache[chatId] = merged
                        if (isNew) pendingFullRebuild = true else pendingChangedIds += chatId
                        true
                    }
                }
                if (changed) publisher.request()
            } finally {
                withContext(NonCancellable) {
                    cacheLock.withLock {
                        if (pendingChatLoads[chatId] === token) pendingChatLoads.remove(chatId)
                    }
                }
            }
            // One fresh authoritative read per stale hydration; if it is also
            // superseded, leave the unknown row out until a later native update/page.
            if (staleUnknown && retryUnknown && access.current()) {
                loadChatInBackground(chatId, access, forceRefresh = true, retryUnknown = false)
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
        ChatListFilterTarget.Main -> cacheLock.withLock { mainLock }
        is ChatListFilterTarget.Folder -> cacheLock.withLock {
            folderLocks.getOrPut(target.folderId) { Mutex() }
        }
    }

    private suspend fun publishListsNow(fullRebuild: Boolean) {
        if (fullRebuild) {
            cacheLock.withLock { pendingFullRebuild = true }
        }
        publisher.flushNow()
    }

    private suspend fun publishListsInternal() {
        publishLock.withLock {
            val folderIds = _chatFolders.value.folders.map { it.id }
            val activeTarget = _activeChatList.value
            val (snapshotChats, changedDelta) = cacheLock.withLock {
                val delta = if (pendingFullRebuild) {
                    pendingFullRebuild = false
                    pendingChangedIds.clear()
                    null
                } else {
                    val ids = pendingChangedIds.toSet()
                    pendingChangedIds.clear()
                    ids.takeIf { it.isNotEmpty() }
                }
                chatCache.toMap() to delta
            }
            val lists = projection.update(snapshotChats, folderIds, changedDelta)
            if (lists.archive !== _archivedChats.value && _archivedChats.value != lists.archive) {
                _archivedChats.value = lists.archive
            }
            val active = when (activeTarget) {
                ChatListFilterTarget.Main -> lists.main
                is ChatListFilterTarget.Folder -> lists.folders[activeTarget.folderId].orEmpty()
            }
            if (lists.folders !== _folderChats.value && _folderChats.value != lists.folders) {
                _folderChats.value = lists.folders
            }
            if (active !== _activeChats.value && _activeChats.value != active) {
                _activeChats.value = active
            }
        }
    }

    internal data class HeldRecovery(
        val formerArchiveIds: List<Long>,
        val interruptedLists: Set<ChatListFilterTarget>,
        val unreadIds: Set<Long>,
    )

    /** Called under the identity gate, before same-account verification reopens. */
    internal suspend fun invalidateArchiveAfterHold(): HeldRecovery {
        val previous = cacheLock.withLock {
            // Fence canceled Main/custom reads too. Their old cleanup handlers
            // must not clear the loading flag of a newer resumed page.
            epoch++
            mainLock = Mutex()
            folderLocks.clear()
            val interrupted = buildSet {
                addAll(interruptedDuringHold)
                if (_mainLoadState.value.loading || !_mainLoadState.value.loadedOnce) add(ChatListFilterTarget.Main)
                _folderLoadStates.value.forEach { (id, state) ->
                    if (state.loading || !state.loadedOnce) add(ChatListFilterTarget.Folder(id))
                }
            }
            interruptedDuringHold.clear()
            backgroundScope.cancel()
            backgroundScope = newBackgroundScope()
            _mainLoadState.update { it.copy(loading = false) }
            _folderLoadStates.update { states -> states.mapValues { it.value.copy(loading = false) } }
            archiveLoadVersion++
            archivePageLock = Mutex()
            archiveWindow = 0
            pendingChatLoads.clear()
            clearMovesLocked(keepForReconciliation = true)
            pinRequests.clear()
            _chatListPinPending.value = emptySet()
            unreadRecoveryIds += unreadRequests.keys
            unreadRequests.clear()
            _chatListUnreadPending.value = emptySet()
            val unreadIds = unreadRecoveryIds.toSet()
            unreadRecoveryIds.clear()
            _archiveLoadState.value = ChatFolderLoadState()
            val oldIds = chatCache.values.filter { it.isArchived() }.map { it.id }
            for (id in oldIds) {
                val item = chatCache.getValue(id)
                chatCache[id] = item.copy(archivePosition = null)
                chatVersions[id] = (chatVersions[id] ?: 0L) + 1
                refreshedChatIds.remove(id)
            }
            // Pending Main→Archive moves were not necessarily in oldIds.
            // Re-read their actual membership before allowing another action.
            refreshedChatIds.removeAll(reconcilingMoves)
            pendingFullRebuild = true
            HeldRecovery(oldIds, interrupted, unreadIds)
        }
        publishListsNow(fullRebuild = true)
        return previous
    }

    internal suspend fun reconcileHeldMoves(access: ArchiveAccess): Result<Unit> =
        runCatchingExceptCancellation {
            val lock = cacheLock.withLock {
                access.requireCurrent()
                reconciliationLock
            }
            lock.withLock {
                val ids = cacheLock.withLock {
                    access.requireCurrent()
                    _archiveReconciliationError.value = false
                    reconcilingMoves.toList()
                }
                // A bounded second read handles transient failure/stale response. A
                // later explicit retry or full position update can also resolve
                // it; no path repeats AddChatToList automatically.
                try {
                    withTimeoutOrNull(ARCHIVE_REHYDRATE_TIMEOUT_MS) {
                        repeat(2) {
                            for (chunk in ids.take(MAX_CHAT_WINDOW).chunked(GET_CHAT_CONCURRENCY)) {
                                access.requireCurrent()
                                val unresolved = cacheLock.withLock { chunk.filter { it in reconcilingMoves } }
                                coroutineScope {
                                    unresolved.map { id ->
                                        async {
                                            try {
                                                withTimeoutOrNull(ARCHIVE_RECONCILE_TIMEOUT_MS) { reconcileArchiveMove(access, id) }
                                            } catch (e: CancellationException) { throw e }
                                            catch (_: Exception) {}
                                        }
                                    }.awaitAll()
                                }
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        cacheLock.withLock {
                            if (access.current() && reconciliationLock === lock) {
                                _archiveReconciliationError.value = reconcilingMoves.isNotEmpty()
                            }
                        }
                    }
                }
                val unresolved = cacheLock.withLock {
                    access.requireCurrent()
                    reconcilingMoves.isNotEmpty().also { _archiveReconciliationError.value = it }
                }
                check(!unresolved) { "Не удалось проверить перенос чата; повторите проверку" }
            }
        }

    /** Rehydrate only after the new receipt-time identity becomes verified. */
    internal fun rehydrateArchive(access: ArchiveAccess, recovery: HeldRecovery?) {
        backgroundScope.launch {
            if (!access.current()) return@launch
            if (recovery != null) {
                // Metadata replay has already removed deleted folders. Resume
                // only the surviving interrupted lists with their retained windows.
                // A manual mark may have reached TDLib while verification was held.
                // Re-read the affected chat after the exact same owner is confirmed;
                // never replay the write. Existing version guards protect late data.
                recovery.unreadIds.take(MAX_CHAT_WINDOW).forEach { id ->
                    loadChatInBackground(id, access, forceRefresh = true)
                }
                recovery.interruptedLists.forEach { target ->
                    launch {
                        try { loadMorePage(target, if (target is ChatListFilterTarget.Main) 50 else 100, access) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) {}
                    }
                }
            }
            reconcileHeldMoves(access)
            withTimeoutOrNull(ARCHIVE_REHYDRATE_TIMEOUT_MS) {
                if (!access.current()) return@withTimeoutOrNull
                loadArchivePage(access, 50)
                if (!access.current()) return@withTimeoutOrNull
                for (chunk in recovery?.formerArchiveIds.orEmpty().take(MAX_CHAT_WINDOW).chunked(GET_CHAT_CONCURRENCY)) {
                    if (!access.current()) return@withTimeoutOrNull
                    val missing = cacheLock.withLock {
                        chunk.filter { chatCache[it]?.isArchived() != true }
                    }
                    coroutineScope {
                        missing.map { id ->
                            async {
                                try {
                                    withTimeoutOrNull(ARCHIVE_RECONCILE_TIMEOUT_MS) { reconcileArchiveMove(access, id) }
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) {}
                            }
                        }.awaitAll()
                    }
                }
            }
        }
    }

    internal suspend fun resetForIdentityChange() = reset()

    private suspend fun reset() {
        epoch++
        backgroundScope.cancel()
        backgroundScope = newBackgroundScope()
        publishLock.withLock {
            cacheLock.withLock {
                chatCache.clear()
                chatVersions.clear()
                markerStamps.clear()
                refreshedChatIds.clear()
                folderUnreadCounts.clear()
                folderLocks.clear()
                mainLock = Mutex()
                listWindows.clear()
                archiveLoadVersion++
                archivePageLock = Mutex()
                archiveWindow = 0
                pendingChatLoads.clear()
                interruptedDuringHold.clear()
                clearMovesLocked()
                pinRequests.clear()
                _chatListPinPending.value = emptySet()
                unreadRequests.clear()
                unreadRecoveryIds.clear()
                _chatListUnreadPending.value = emptySet()
                pendingChangedIds.clear()
                pendingFullRebuild = true
            }
            projection.clear()
            _chatFolders.value = ChatFoldersSnapshot()
            _activeChatList.value = ChatListFilterTarget.Main
            _folderChats.value = emptyMap()
            _activeChats.value = emptyList()
            _folderLoadStates.value = emptyMap()
            _mainLoadState.value = ChatFolderLoadState()
            _archivedChats.value = emptyList()
            _archiveLoadState.value = ChatFolderLoadState()
        }
    }

    private fun mergeStaleChatItem(existing: FolderChatItem, fetched: FolderChatItem): FolderChatItem {
        // A newer native full-position/last-message update may have deliberately
        // cleared a preview. An older GetChat must not resurrect its text/title.
        return existing.copy(avatar = fetched.avatar ?: existing.avatar)
    }

    private companion object {
        const val MAX_CHAT_WINDOW = 2_000
        const val GET_CHAT_CONCURRENCY = 8
        const val CHAT_LIST_PUBLISH_DELAY_MS = 80L
        const val ARCHIVE_MOVE_RPC_TIMEOUT_MS = 8_000L
        const val ARCHIVE_CONFIRM_TIMEOUT_MS = 5_000L
        const val ARCHIVE_RECONCILE_TIMEOUT_MS = 2_000L
        const val ARCHIVE_REHYDRATE_TIMEOUT_MS = 15_000L
    }
}

private fun ChatListFilterTarget.toChatList(): ChatList = when (this) {
    ChatListFilterTarget.Main -> ChatListMain
    is ChatListFilterTarget.Folder -> ChatListFolder(chatFolderId = folderId)
}

private data class LastMessagePreview(val time: String, val outgoing: Boolean, val read: Boolean)

private fun Message.toPreviewFields(): LastMessagePreview {
    val time = try {
        val local = Instant.fromEpochSeconds(date.toLong()).toLocalDateTime(TimeZone.currentSystemDefault())
        "${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
    } catch (_: Exception) {
        ""
    }
    return LastMessagePreview(
        time = time,
        outgoing = isOutgoing,
        read = false,
    )
}

private fun Chat.toFolderChatItem(avatar: ChatMediaRef?, previews: PreviewConcealmentSnapshot): FolderChatItem {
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
    val last = lastMessage
    val previewFields = last?.toPreviewFields()
    val read = last != null && last.isOutgoing && last.id <= lastReadOutboxMessageId
    return FolderChatItem(
        id = id,
        title = title,
        avatar = avatar,
        lastMessage = if (last != null && previews.masks(id, last.id, previews.version)) CONCEALED_MESSAGE_TEXT else preview,
        lastMessageId = last?.id,
        previewVersion = previews.version,
        unreadCount = unreadCount.coerceAtLeast(0),
        isMarkedAsUnread = isMarkedAsUnread,
        order = main?.order ?: 0L,
        isPinned = main?.isPinned == true,
        folderPositions = folderPositions,
        isGroup = group,
        isChannel = channel,
        isSecret = type is ChatTypeSecret,
        lastMessageTime = previewFields?.time.orEmpty(),
        lastMessageOutgoing = previewFields?.outgoing == true,
        lastMessageRead = read,
        archivePosition = positions.archivePosition(),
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
        archivePosition = positions.archivePosition(),
    )
}

private fun List<ChatPosition>.archivePosition(): FolderChatPosition? =
    firstOrNull { it.list is ChatListArchive && it.order > 0L }
        ?.let { FolderChatPosition(it.order, it.isPinned) }

private fun FolderChatItem.withSinglePosition(position: ChatPosition): FolderChatItem =
    when (val list = position.list) {
        is ChatListMain -> copy(order = position.order, isPinned = position.isPinned)
        is ChatListArchive -> copy(archivePosition = position.order.takeIf { it > 0L }
            ?.let { FolderChatPosition(it, position.isPinned) })
        is ChatListFolder -> {
            val updated = folderPositions.toMutableMap()
            if (position.order <= 0L) updated.remove(list.chatFolderId)
            else updated[list.chatFolderId] = FolderChatPosition(position.order, position.isPinned)
            copy(folderPositions = updated)
        }
        else -> this
    }
