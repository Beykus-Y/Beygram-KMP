package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatFolderLoadState
import com.beykus.beygram.kmp.folders.ChatFoldersGateway
import com.beykus.beygram.kmp.folders.ChatFoldersSnapshot
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.folders.FolderChatItem
import com.beykus.beygram.kmp.folders.TdChatFoldersController
import com.beykus.beygram.kmp.ghost.*
import com.beykus.beygram.kmp.search.GlobalMessageSearchPage
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchPage
import com.beykus.beygram.kmp.search.TdGlobalSearchController
import com.beykus.beygram.kmp.stickers.RawMediaTransfer
import com.beykus.beygram.kmp.stickers.RichMediaMessage
import com.beykus.beygram.kmp.stickers.StickerAndVideoNoteGateway
import com.beykus.beygram.kmp.stickers.TdStickerAndVideoNoteController
import com.beykus.beygram.kmp.storage.StorageAndSessionsGateway
import com.beykus.beygram.kmp.voicerecorder.RecordedVoiceNote
import com.beykus.beygram.kmp.voicerecorder.TdVoiceNoteSender
import com.beykus.beygram.kmp.voicerecorder.VoiceRecorderGateway
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationsController
import com.beykus.beygram.kmp.notifications.NotificationsState
import com.beykus.beygram.kmp.notifications.TdNotificationsController
import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()

class TdGateway internal constructor(
    private val databaseDirectory: String,
    native: TdLib,
    private val ghostController: GhostModeController = GhostModeController(),
) : Telegram, ChatMediaGateway, ChatFoldersGateway, GlobalSearchGateway, StickerAndVideoNoteGateway, VoiceRecorderGateway, NotificationsController {
    constructor(databaseDirectory: String) : this(databaseDirectory, NativeTdLib)
    constructor(databaseDirectory: String, ghostController: GhostModeController) : this(databaseDirectory, NativeTdLib, ghostController)
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val td = TdClient.create(native, lifetime)
    private val ghostGateway = GhostModeGateway(TdPrivacyOps(td)) { ghostController.config }
    private val archive = GhostMessageArchive()
    private val messageInteractions by lazy { com.beykus.beygram.kmp.interactions.TdMessageInteractions(td) }
    private val proxyGateway by lazy { com.beykus.beygram.kmp.proxy.TdProxyGateway(td) }
    private val documents = DocumentUploads()

    /** Message actions (reply, edit, delete, forward, reactions) for the chat UI. */
    fun messageInteractions(): com.beykus.beygram.kmp.interactions.MessageInteractionsGateway = messageInteractions

    /** TDLib proxy management (GetProxies/AddProxy/EditProxy/EnableProxy/DisableProxy/RemoveProxy/PingProxy). */
    fun proxy(): com.beykus.beygram.kmp.proxy.ProxyGateway = proxyGateway
    private val revokedMediaChats = MutableStateFlow<Set<Long>>(emptySet())
    private val allowedChats = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val issuedMedia = MutableStateFlow<Set<ChatMediaRef>>(emptySet())
    private val mediaRevisions = MutableStateFlow<Map<Pair<Long, Long>, Long>>(emptyMap())
    private val deletedMedia = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())
    private val chatMediaRevisions = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val timelineEdits = MutableSharedFlow<TimelineEdited>(extraBufferCapacity = 32)
    private val voiceMarks = mutableSetOf<Pair<Long, Long>>()
    private val voiceMarkLock = kotlinx.coroutines.sync.Mutex()
    private val mediaRevision = MutableStateFlow(0L)
    private val _connectionState = MutableStateFlow(TdConnectionStatus.Unknown)
    /** Current TDLib connection state derived from `UpdateConnectionState`. */
    val connectionState: StateFlow<TdConnectionStatus> = _connectionState.asStateFlow()
    private val downloads = ChatMediaDownloads(lifetime, ::mediaAllowed,
        request = { ref -> td.send(DownloadFile(fileId = ref.fileId,
            priority = TdDownloadPriority.forKind(ref.kind),
            limit = ref.byteLimit.toLong() + 1, synchronous = false)).mediaEvent() },
        cancel = { id -> td.send(CancelDownloadFile(fileId = id, onlyIfPending = false)) },
        bytes = { ref, file -> checkedChatMediaBytes(databaseDirectory, file.privatePath, ref.byteLimit, ref.isImage || ref.isVoice) },
    )
    private val foldersController = TdChatFoldersController(
        td = td,
        scope = lifetime,
        onChatLoaded = ::rememberChat,
        issueAvatar = { issued(it.avatarRef()?.copy(revision = effectiveRevision(it.id, null))) },
    )
    private val searchController = TdGlobalSearchController(td, ::rememberChat) {
        issued(it.avatarRef()?.copy(revision = effectiveRevision(it.id, null)))
    }
    private val stickerAndVideoNoteController = TdStickerAndVideoNoteController(
        databaseDirectory = databaseDirectory,
        td = td,
        scope = lifetime,
        onChatRemembered = ::rememberChat,
        onThumbnailIssued = { ref -> issued(ref?.copy(revision = effectiveRevision(ref.chatId, ref.messageId))) },
    )
    private val voiceNoteSender = TdVoiceNoteSender(td)

    private fun rememberChat(chat: Chat) {
        if (chat.supportsAppMedia()) {
            allowedChats.update { it + (chat.id to true) }
        } else {
            allowedChats.update { it + (chat.id to false) }
            val rev = mediaRevision.updateAndGet { it + 1 }
            chatMediaRevisions.update { it + (chat.id to rev) }
            issuedMedia.update { refs -> refs.filterNot { it.chatId == chat.id }.toSet() }
            lifetime.launch { downloads.disallow(chat.id) }
        }
    }
    private val notificationsController = TdNotificationsController(td, lifetime, ::rememberChat) {
        issued(it.avatarRef()?.copy(revision = effectiveRevision(it.id, null)))
    }

    private fun mediaAllowed(ref: ChatMediaRef): Boolean =
        td.authorizationState.value is AuthorizationStateReady &&
            allowedChats.value[ref.chatId] == true && ref.chatId !in revokedMediaChats.value && ref in issuedMedia.value &&
            ref.revision == effectiveRevision(ref.chatId, ref.messageId) &&
            (ref.messageId == null || (ref.chatId to ref.messageId) !in deletedMedia.value)

    private fun effectiveRevision(chat: Long, message: Long?): Long = maxOf(
        chatMediaRevisions.value[chat] ?: 0L,
        message?.let { mediaRevisions.value[chat to it] } ?: 0L,
    )

    private suspend fun denyMediaChat(chat: Long) {
        allowedChats.update { it + (chat to false) }
        val rev = mediaRevision.updateAndGet { it + 1 }
        chatMediaRevisions.update { it + (chat to rev) }
        issuedMedia.update { refs -> refs.filterNot { it.chatId == chat }.toSet() }
        downloads.disallow(chat)
    }

    override fun voiceStillAllowed(ref: ChatMediaRef): Boolean =
        ref.kind == ChatMediaKind.Voice && ref.messageId != null && mediaAllowed(ref)

    override suspend fun validateVoice(ref: ChatMediaRef): Boolean {
        val messageId = ref.messageId ?: return false
        if (!voiceStillAllowed(ref)) return false
        val chat = loadMediaChat(ref.chatId) ?: return false
        if (!chat.supportsAppMedia() || !voiceStillAllowed(ref)) return false
        val message = try { td.send(GetMessage(chatId = ref.chatId,messageId = messageId)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        val candidate = message?.takeIf { it.id == messageId && it.chatId == ref.chatId }
            ?.mediaSummary(allowed = true)?.file
        if (candidate?.kind != ChatMediaKind.Voice || candidate.fileId != ref.fileId || !candidate.canDownload) {
            revokeMessages(ref.chatId,listOf(messageId),deleted = false)
            return false
        }
        return voiceStillAllowed(ref)
    }

    override suspend fun reportVoiceStarted(ref: ChatMediaRef) {
        val message = ref.messageId ?: return
        if (!validateVoice(ref)) return
        val firstMark = voiceMarkLock.withLock {
            voiceStillAllowed(ref) && voiceMarks.add(ref.chatId to message)
        }
        if (firstMark && voiceStillAllowed(ref)) td.send(OpenMessageContent(chatId = ref.chatId,messageId = message))
    }

    private suspend fun loadMediaChat(chat: Long): Chat? {
        val native = try { td.send(GetChat(chatId = chat)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { denyMediaChat(chat); return null }
        if (native.supportsAppMedia()) allowedChats.update { it + (chat to true) }
        else denyMediaChat(chat)
        return native
    }

    private fun issued(ref: ChatMediaRef?): ChatMediaRef? {
        if (ref?.canDownload == true) issuedMedia.update { (it + ref).takeLastMedia(1500) }
        return ref
    }

    private suspend fun revokeMessages(chat: Long, ids: Collection<Long>, deleted: Boolean): Long? {
        val keys = ids.map { chat to it }.toSet()
        if (keys.isEmpty()) return null
        val next = mediaRevision.updateAndGet { it + 1 }
        mediaRevisions.update { previous ->
            (previous + keys.associateWith { next }).entries.toList().takeLast(4096).associate { it.toPair() }
        }
        if (deleted) deletedMedia.update { (it + keys).toList().takeLast(4096).toSet() }
        fun affected(ref: ChatMediaRef) = ref.chatId == chat && ref.messageId?.let(ids::contains) == true
        issuedMedia.update { refs -> refs.filterNot(::affected).toSet() }
        downloads.invalidate(::affected)
        return next
    }

    private fun Set<ChatMediaRef>.takeLastMedia(limit: Int) =
        if (size <= limit) this else toList().takeLast(limit).toSet()

    override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = downloads.observe(ref)

    /** Low-priority background warm-up for visible chat avatars and message thumbnails. */
    fun prefetchMedia(refs: Collection<ChatMediaRef>) {
        downloads.prefetch(refs)
    }


    init {
        // This subscription is independent of the currently visible chat.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            td.updates.collect { update ->
                when (update) {
                    is UpdateFile -> downloads.update(update.file.mediaEvent())
                    is UpdateConnectionState -> _connectionState.value = update.state.toConnectionStatus()
                    is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) {
                        revokedMediaChats.update { it + update.chatId }
                        denyMediaChat(update.chatId)
                    } else revokedMediaChats.update { it - update.chatId }
                    is UpdateAuthorizationState -> if (update.authorizationState !is AuthorizationStateReady) {
                        revokedMediaChats.value = emptySet()
                        allowedChats.value = emptyMap()
                        issuedMedia.value = emptySet()
                        deletedMedia.value = emptySet()
                        mediaRevisions.value = emptyMap()
                        chatMediaRevisions.value = emptyMap()
                        voiceMarkLock.withLock { voiceMarks.clear() }
                        downloads.reset()
                    }
                    is UpdateMessageSendSucceeded -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateMessageSendFailed -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateNewMessage -> if (archiveActive() && !update.message.isOutgoing) {
                        archive.remember(update.message.chatId, listOf(update.message.toGhostSnapshot()))
                    }
                    is UpdateMessageContent -> {
                        revokeMessages(update.chatId, listOf(update.messageId), deleted = false)?.let { revision ->
                            timelineEdits.emit(TimelineEdited(update.chatId, update.messageId, revision))
                        }
                        if (archiveActive()) archive.onEdited(update.chatId, update.messageId, update.newContent.chatBody(), nowMillis())
                    }
                    is UpdateMessageEdited -> {
                        revokeMessages(update.chatId, listOf(update.messageId), deleted = false)?.let { revision ->
                            timelineEdits.emit(TimelineEdited(update.chatId, update.messageId, revision))
                        }
                        if (archiveActive()) archive.onEdited(update.chatId, update.messageId, nowMillis())
                    }
                    is UpdateDeleteMessages -> if (!update.fromCache) {
                        // Non-permanent here can mean the chat no longer has access to the message.
                        revokeMessages(update.chatId, update.messageIds, deleted = true)
                        if (ghostController.config.preserveDeletedMessages) archive.onDeleted(update.chatId, update.messageIds, nowMillis())
                        if (update.isPermanent) update.messageIds.forEach { documents.complete(UploadKey(update.chatId, it)) }
                    }
                    else -> Unit
                }
                foldersController.handleUpdate(update)
                stickerAndVideoNoteController.handleUpdate(update)
                notificationsController.handleUpdate(update)
            }
        }
        // Chat Memory archive keeps nothing while both preservation switches are off.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            ghostController.state.collect { config ->
                if (!config.preserveDeletedMessages && !config.preserveEditedMessages) archive.clearAll()
            }
        }
        // Presence: only force offline while hideOnline (or failClosed) is active. Normal config sends no SetOption,
        // identical to the pre-Ghost gateway; turning the switch off restores online after a forced offline.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            var forcedOffline = false
            combine(td.authorizationState, ghostController.state) { auth, config -> auth to config }.collect { (auth, config) ->
                if (auth !is AuthorizationStateReady) {
                    forcedOffline = false
                    return@collect
                }
                val allowed = GhostPolicy.allows(config, GhostEffect.ONLINE, null)
                if (!allowed) {
                    if (!forcedOffline) {
                        try {
                            if (ghostGateway.setOnline(false) == GhostRequestResult.Sent) forcedOffline = true
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    }
                } else if (forcedOffline) {
                    try {
                        if (ghostGateway.setOnline(true) == GhostRequestResult.Sent) forcedOffline = false
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
            }
        }
    }

    private fun archiveActive(): Boolean {
        val config = ghostController.config
        return config.preserveDeletedMessages || config.preserveEditedMessages
    }

    suspend fun restoreDocument(chat: Long, message: Long, document: LocalDocument) {
        val key = UploadKey(chat, message)
        documents.bind(key, document)
        lifetime.launch {
            login.first { it == LoginStep.Ready }
            // A failed lookup cannot distinguish an unobservable queued send from a deleted one.
            // Retain the copy in that case until a definite terminal update.
            val restored = try { td.send(GetMessage(chatId = chat, messageId = message)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return@launch }
            if (restored.sendingState !is MessageSendingStatePending) documents.complete(key)
        }
    }

    override val login = td.authorizationState.map { state ->
        when (state) {
            null -> LoginStep.Loading
            is AuthorizationStateWaitTdlibParameters -> LoginStep.AppKeys
            is AuthorizationStateWaitPhoneNumber -> LoginStep.Phone
            is AuthorizationStateWaitCode -> LoginStep.Code
            is AuthorizationStateWaitPassword -> LoginStep.Password
            is AuthorizationStateReady -> LoginStep.Ready
            is AuthorizationStateClosing, is AuthorizationStateClosed -> LoginStep.Closed
            else -> LoginStep.Unsupported
        }
    }.distinctUntilChanged()

    override val changedTimelineRows: Flow<TimelineEdited> get() = timelineEdits

    override val removedTimelineRows = td.updates.filterIsInstance<UpdateDeleteMessages>()
        .filter { !it.fromCache }.map { it.chatId to it.messageIds.toList() }

    override val changedChats = td.updates.mapNotNull {
        when (it) {
            is UpdateNewMessage -> it.message.chatId
            is UpdateMessageSendSucceeded -> it.message.chatId
            is UpdateMessageSendFailed -> it.message.chatId
            is UpdateChatLastMessage -> it.chatId
            is UpdateMessageContent -> it.chatId
            is UpdateMessageEdited -> it.chatId
            is UpdateChatReadOutbox -> it.chatId
            is UpdateChatHasProtectedContent -> it.chatId
            // TDLib can drop an irrecoverably rejected send instead of emitting SendFailed.
            is UpdateDeleteMessages -> it.chatId
            else -> null
        }
    }

    override suspend fun start(): String {
        td.execute(SetLogVerbosityLevel(newVerbosityLevel = 0))
        return (td.send(GetOption(name = "version")) as OptionValueString).value
    }
    override suspend fun configure(apiId: Int, apiHash: String) {
        require(apiId > 0 && apiHash.isNotBlank())
        td.send(SetTdlibParameters(
            useTestDc = false,
            databaseDirectory = databaseDirectory,
            useFileDatabase = true,
            useChatInfoDatabase = true,
            useMessageDatabase = true,
            apiId = apiId,
            apiHash = apiHash,
            systemLanguageCode = "en",
            deviceModel = "BeyGram KMP",
            applicationVersion = "0.1.0",
        ))
        runCatching {
            td.send(SetOption(name = "use_storage_optimizer", value = OptionValueBoolean(value = true)))
        }
    }
    override suspend fun authenticate(step: LoginStep, value: String) {
        require(value.isNotBlank())
        when (step) {
            LoginStep.Phone -> td.send(SetAuthenticationPhoneNumber(phoneNumber = value))
            LoginStep.Code -> td.send(CheckAuthenticationCode(code = value))
            LoginStep.Password -> td.send(CheckAuthenticationPassword(password = value))
            else -> error("This authorization step does not accept text")
        }
    }
    override suspend fun chats(): List<ChatRow> {
        // One TDLib load step for the legacy one-shot contract; a 404 means there are no more chats.
        try { td.send(LoadChats(chatList = ChatListMain, limit = 50)) }
        catch (e: TdException) { if (e.code != 404) throw e }
        val ids = td.send(GetChats(chatList = ChatListMain, limit = 50)).chatIds
        return coroutineScope {
            val rows = mutableListOf<ChatRow>()
            for (chunk in ids.chunked(8)) {
                val batch = chunk.map { id ->
                    async {
                        val chat = checkNotNull(loadMediaChat(id))
                        ChatRow(id, chat.title, issued(chat.avatarRef()?.copy(revision = effectiveRevision(id, null))))
                    }
                }.awaitAll()
                rows += batch
            }
            rows
        }
    }
    /** OpenChat only subscribes TDLib to the chat; it sends no ViewMessages/read receipt on its own. */
    override suspend fun open(chat: Long) { td.send(OpenChat(chatId = chat)) }
    override suspend fun leave(chat: Long) { td.send(CloseChat(chatId = chat)) }
    override val supportsOlderHistory: Boolean get() = true
    override suspend fun history(chat: Long): List<TextRow> = historyPage(chat,0).rows
    override suspend fun olderHistory(chat: Long, before: Long): List<TextRow> = olderHistoryPage(chat,before).rows
    override suspend fun olderHistoryPage(chat: Long, before: Long): HistoryPage {
        require(before > 0)
        return historyPage(chat,before)
    }

    private suspend fun historyPage(chat: Long, before: Long): HistoryPage {
        val requestedAt = mediaRevision.value
        val targetLimit = if (before == 0L) HISTORY_PAGE_SIZE else HISTORY_PAGE_SIZE + 1
        val seenIds = linkedSetOf<Long>()
        val messages = mutableListOf<Message>()
        var cursor = before
        var totalRawCount = 0
        var pagesLeft = MAX_HISTORY_FETCH_PAGES
        while (pagesLeft > 0 && messages.size < targetLimit) {
            val remaining = targetLimit - messages.size
            val batchLimit = if (cursor == 0L) remaining else remaining + 1
            val raw = td.send(GetChatHistory(chatId = chat, fromMessageId = cursor, limit = batchLimit)).messages
            if (raw.isEmpty()) break
            val nonNull = raw.filterNotNull()
            val fresh = nonNull.filter { msg ->
                (cursor == 0L || msg.id < cursor) && seenIds.add(msg.id)
            }
            if (fresh.isEmpty()) {
                if (pagesLeft == MAX_HISTORY_FETCH_PAGES) totalRawCount = raw.size
                break
            }
            totalRawCount += raw.size
            messages += fresh
            val nextCursor = fresh.minOf { it.id }
            if (cursor != 0L && nextCursor >= cursor) break
            cursor = nextCursor
            pagesLeft--
        }
        val nativeChat = loadMediaChat(chat)
        val readThrough = nativeChat?.lastReadOutboxMessageId?.takeIf { it > 0 }
        val currentRows = messages.mapNotNull { toTextRow(it, requestedAt, readThrough) }.asReversed()
        val rows = if (before == 0L) {
            val config = ghostController.config
            val snapshots = currentRows.map { it.toGhostSnapshot() }
            if (config.preserveDeletedMessages || config.preserveEditedMessages) archive.remember(chat, snapshots)
            val visibleRows = archive.visible(chat, snapshots, config)
            val currentById = currentRows.associateBy { it.id }
            visibleRows.map { row ->
                val current = currentById[row.id]
                TextRow(
                    id = row.id,
                    body = row.body,
                    outgoing = row.outgoing,
                    status = row.status.toTextStatus(),
                    media = if (row.deleted) null else current?.media,
                    sentAtEpochSeconds = current?.sentAtEpochSeconds ?: 0,
                    outboxReadThrough = current?.outboxReadThrough,
                    contentRevision = current?.contentRevision ?: 0,
                    deleted = row.deleted,
                    edited = row.edited,
                    originalBody = row.originalBody,
                )
            }
        } else {
            currentRows
        }
        return HistoryPage(rows, messages.map { it.id }, totalRawCount)
    }

    override suspend fun timelineRow(chat: Long, id: Long): TextRow? {
        val requestedAt = mediaRevision.value
        val message = try { td.send(GetMessage(chatId = chat,messageId = id)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null }
        if (message.id != id || message.chatId != chat || (chat to id) in deletedMedia.value) return null
        val nativeChat = loadMediaChat(chat)
        return toTextRow(message,requestedAt,nativeChat?.lastReadOutboxMessageId?.takeIf { it > 0 })
    }

    private fun toTextRow(message: Message, requestedAt: Long, readThrough: Long?): TextRow? {
        val chat = message.chatId
        val key = chat to message.id
        val contentRevision = mediaRevisions.value[key] ?: 0L
        if (contentRevision > requestedAt || key in deletedMedia.value) return null
        val status = when (message.sendingState) {
            is MessageSendingStatePending -> TextStatus.Pending
            is MessageSendingStateFailed -> TextStatus.Failed
            null -> TextStatus.Sent
        }
        val allowed = allowedChats.value[chat] == true && chat !in revokedMediaChats.value
        val revision = effectiveRevision(chat, message.id)
        val media = message.mediaSummary(allowed && key !in deletedMedia.value && revision <= requestedAt)?.let { summary ->
            fun scoped(ref: ChatMediaRef?) = issued(ref?.copy(messageId = message.id, revision = revision))
            summary.copy(file = scoped(summary.file), thumbnail = scoped(summary.thumbnail))
        }
        if (key in deletedMedia.value || (mediaRevisions.value[key] ?: 0L) != contentRevision) return null
        return TextRow(message.id, message.chatBody(), message.isOutgoing, status, media, message.date.toLong(), readThrough, contentRevision)
    }
    override suspend fun send(chat: Long, text: String) {
        require(text.isNotBlank() && text.length <= 4096)
        td.send(SendMessage(chatId = chat,
            inputMessageContent = InputMessageText(text = FormattedText(text = text))))
    }
    override suspend fun sendDocument(chat: Long, document: LocalDocument) {
        try { document.markSubmission() }
        catch (_: Exception) { throw DocumentNotQueuedException() }
        withContext(NonCancellable) {
            val queued = try {
                withTimeout(15_000) { td.send(SendMessage(chatId = chat, inputMessageContent = InputMessageDocument(
                    document = InputDocument(document = InputFileLocal(path = document.path),
                        disableContentTypeDetection = true),
                ))) }
            } catch (_: TdException) {
                runCatching { document.resetSubmission() }
                throw DocumentNotQueuedException()
            } catch (_: TimeoutCancellationException) {
                throw IllegalStateException("The file submission result is unknown")
            }
            if (queued.sendingState is MessageSendingStatePending) {
                runCatching { document.recordPending(chat, queued.id) }
                documents.bind(UploadKey(chat,queued.id),document)
            } else {
                runCatching { document.discardUnsubmittedCopy() }
            }
        }
    }
    override val ghost: GhostModeController get() = ghostController
    override suspend fun sendTyping(chat: Long, typing: Boolean): GhostRequestResult =
        ghostGateway.sendTyping(chat, if (typing) ChatActionTyping else ChatActionCancel)
    override suspend fun markRead(chat: Long, ids: List<Long>, forceRead: Boolean): GhostRequestResult =
        ghostGateway.markRead(chat, ids, forceRead)
    override suspend fun setOnline(online: Boolean): GhostRequestResult = ghostGateway.setOnline(online)
    override suspend fun openContent(chat: Long, messageId: Long): GhostRequestResult =
        ghostGateway.openContent(chat, messageId)

    override val chatFolders: StateFlow<ChatFoldersSnapshot> get() = foldersController.chatFolders
    override val activeChatList: StateFlow<ChatListFilterTarget> get() = foldersController.activeChatList
    override val folderChats: StateFlow<Map<Int, List<FolderChatItem>>> get() = foldersController.folderChats
    override val activeChats: StateFlow<List<FolderChatItem>> get() = foldersController.activeChats
    override val folderLoadStates: StateFlow<Map<Int, ChatFolderLoadState>> get() = foldersController.folderLoadStates
    override val mainLoadState: StateFlow<ChatFolderLoadState> get() = foldersController.mainLoadState
    override suspend fun selectChatList(target: ChatListFilterTarget) = foldersController.selectChatList(target)
    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int) = foldersController.loadMoreFolderChats(folderId, limit)
    override suspend fun loadMoreMainChats(limit: Int) = foldersController.loadMoreMainChats(limit)
    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int) = foldersController.chatsInList(target, limit)

    override suspend fun searchGlobalChats(query: String, limit: Int): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        searchController.searchGlobalChats(query, limit)
    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        searchController.searchGlobalPublicChats(query)
    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> = searchController.searchGlobalMessages(query, offset, filter, limit)

    override suspend fun richMediaHistory(chatId: Long, limit: Int): List<RichMediaMessage> =
        stickerAndVideoNoteController.richMediaHistory(chatId, limit)

    override fun transferRawMedia(ref: ChatMediaRef): Flow<RawMediaTransfer> =
        stickerAndVideoNoteController.transferRawMedia(ref)

    override suspend fun sendVoiceNote(chatId: Long, voiceNote: RecordedVoiceNote, caption: String) =
        voiceNoteSender.sendVoiceNote(chatId, voiceNote, caption)

    /** Profiles and shared media for the profile screen. */
    fun profiles(): com.beykus.beygram.kmp.profiles.ProfileGateway = com.beykus.beygram.kmp.profiles.TdProfileGateway(
        td = td,
        onChatSeen = ::rememberChat,
        avatarRef = ::profileAvatarRef,
        scopeMedia = ::profileMediaSummary,
    )

    override suspend fun selfProfile(): SelfProfile? = try {
        profiles().selfProfile()?.let { SelfProfile(it.title, it.username, it.phone, it.avatar) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun profileAvatarRef(chatId: Long, file: File?): ChatMediaRef? {
        if (file == null || file.id <= 0) return null
        val size = maxOf(file.size, file.expectedSize).takeIf { it > 0 }
        val allowed = allowedChats.value[chatId] == true && chatId !in revokedMediaChats.value
        val permitted = allowed && canReadChatMediaFiles &&
            (file.local.canBeDownloaded || file.local.isDownloadingCompleted)
        return issued(ChatMediaRef(chatId, file.id, ChatMediaKind.Avatar, size, canDownload = permitted, revision = effectiveRevision(chatId, null)))
    }

    private fun profileMediaSummary(chatId: Long, message: Message): ChatMediaSummary? {
        val allowed = allowedChats.value[chatId] == true && chatId !in revokedMediaChats.value
        val summary = message.mediaSummary(allowed) ?: return null
        val revision = effectiveRevision(chatId, message.id)
        fun scoped(ref: ChatMediaRef?) = issued(ref?.copy(messageId = message.id, revision = revision))
        return summary.copy(file = scoped(summary.file), thumbnail = scoped(summary.thumbnail))
    }

    val storageAndSessions: StorageAndSessionsGateway by lazy {
        StorageAndSessionsGateway(databaseDirectory) { fn -> td.send(fn) }
    }

    override val notificationsState: StateFlow<NotificationsState>
        get() = notificationsController.notificationsState
    override val notificationPresentation: StateFlow<NotificationPresentation>
        get() = notificationsController.notificationPresentation
    override fun updatePresentation(presentation: NotificationPresentation) =
        notificationsController.updatePresentation(presentation)
    override suspend fun dismissNotificationGroup(groupId: Int, maxId: Int) =
        notificationsController.dismissNotificationGroup(groupId, maxId)
    override suspend fun replyFromNotification(chatId: Long, text: String, replyToMessageId: Long, topicId: Long) =
        notificationsController.replyFromNotification(chatId, text, replyToMessageId, topicId)
    override suspend fun shutdown() { try { td.close() } finally { lifetime.cancel() } }
    override fun close() { lifetime.cancel() }

    private companion object {
        const val MAX_HISTORY_FETCH_PAGES = 3
    }
}
