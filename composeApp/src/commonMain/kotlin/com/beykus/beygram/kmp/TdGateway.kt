package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatFolderLoadState
import com.beykus.beygram.kmp.folders.ChatFoldersGateway
import com.beykus.beygram.kmp.folders.ChatFoldersSnapshot
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.folders.FolderChatItem
import com.beykus.beygram.kmp.folders.TdChatFoldersController
import com.beykus.beygram.kmp.search.GlobalMessageSearchPage
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchPage
import com.beykus.beygram.kmp.search.TdGlobalSearchController
import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class TdGateway internal constructor(private val databaseDirectory: String, native: TdLib) :
    Telegram, ChatMediaGateway, ChatFoldersGateway, GlobalSearchGateway {
    constructor(databaseDirectory: String) : this(databaseDirectory, NativeTdLib)
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val td = TdClient.create(native, lifetime)
    private val documents = DocumentUploads()
    private val revokedMediaChats = MutableStateFlow<Set<Long>>(emptySet())
    private val allowedChats = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val issuedMedia = MutableStateFlow<Set<ChatMediaRef>>(emptySet())
    private val mediaRevisions = MutableStateFlow<Map<Pair<Long, Long>, Long>>(emptyMap())
    private val deletedMedia = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())
    private val mediaRevision = MutableStateFlow(0L)
    private val downloads = ChatMediaDownloads(lifetime, ::mediaAllowed,
        request = { ref -> td.send(DownloadFile(fileId = ref.fileId,
            priority = if (ref.kind == ChatMediaKind.Avatar || ref.kind == ChatMediaKind.Thumbnail) 4 else 16,
            limit = ref.byteLimit.toLong() + 1, synchronous = false)).mediaEvent() },
        cancel = { id -> td.send(CancelDownloadFile(fileId = id, onlyIfPending = false)) },
        bytes = { ref, file -> checkedChatMediaBytes(databaseDirectory, file.privatePath, ref.byteLimit, ref.isImage) },
    )
    private val featureAccount = FeatureAccountScope(lifetime.coroutineContext[Job]) {
        td.authorizationState.value is AuthorizationStateReady
    }
    private val foldersController = TdChatFoldersController(td, featureAccount, ::rememberChat) { issued(it.avatarRef()) }
    private val searchController = TdGlobalSearchController(td, featureAccount, ::rememberChat) { issued(it.avatarRef()) }

    private fun mediaAllowed(ref: ChatMediaRef): Boolean =
        td.authorizationState.value is AuthorizationStateReady &&
            allowedChats.value[ref.chatId] == true && ref.chatId !in revokedMediaChats.value && ref in issuedMedia.value &&
            (ref.messageId == null || (ref.chatId to ref.messageId) !in deletedMedia.value &&
                ref.revision == (mediaRevisions.value[ref.chatId to ref.messageId] ?: 0L))

    private fun issued(ref: ChatMediaRef?): ChatMediaRef? {
        if (ref?.canDownload == true) issuedMedia.update { (it + ref).takeLastMedia(1500) }
        return ref
    }

    private suspend fun revokeMessages(chat: Long, ids: Collection<Long>, deleted: Boolean) {
        val keys = ids.map { chat to it }.toSet()
        if (keys.isEmpty()) return
        val next = mediaRevision.updateAndGet { it + 1 }
        mediaRevisions.update { previous ->
            (previous + keys.associateWith { next }).entries.toList().takeLast(4096).associate { it.toPair() }
        }
        if (deleted) deletedMedia.update { (it + keys).toList().takeLast(4096).toSet() }
        fun affected(ref: ChatMediaRef) = ref.chatId == chat && ref.messageId?.let(ids::contains) == true
        issuedMedia.update { refs -> refs.filterNot(::affected).toSet() }
        downloads.invalidate(::affected)
    }

    private fun rememberChat(chat: Chat) {
        allowedChats.update { it + (chat.id to chat.supportsAppMedia()) }
    }

    private fun Set<ChatMediaRef>.takeLastMedia(limit: Int) =
        if (size <= limit) this else toList().takeLast(limit).toSet()

    override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = downloads.observe(ref)


    init {
        // This subscription is independent of the currently visible chat.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            td.updates.collect { update ->
                when (update) {
                    is UpdateFile -> downloads.update(update.file.mediaEvent())
                    is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) {
                        revokedMediaChats.update { it + update.chatId }
                        allowedChats.update { it + (update.chatId to false) }
                        issuedMedia.update { items -> items.filterNot { it.chatId == update.chatId }.toSet() }
                        downloads.disallow(update.chatId)
                    }
                    is UpdateAuthorizationState -> if (update.authorizationState !is AuthorizationStateReady) {
                        featureAccount.invalidate()
                        foldersController.reset()
                        revokedMediaChats.value = emptySet()
                        allowedChats.value = emptyMap()
                        issuedMedia.value = emptySet()
                        deletedMedia.value = emptySet()
                        mediaRevisions.value = emptyMap()
                        downloads.reset()
                    }
                    is UpdateMessageSendSucceeded -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateMessageSendFailed -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateMessageContent -> revokeMessages(update.chatId,listOf(update.messageId),deleted = false)
                    is UpdateMessageEdited -> revokeMessages(update.chatId,listOf(update.messageId),deleted = false)
                    is UpdateDeleteMessages -> if (!update.fromCache) {
                        // Non-permanent here can mean the chat no longer has access to the message.
                        revokeMessages(update.chatId,update.messageIds,deleted = true)
                        if (update.isPermanent) update.messageIds.forEach { documents.complete(UploadKey(update.chatId,it)) }
                    }
                    else -> Unit
                }
                foldersController.handleUpdate(update)
            }
        }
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

    override val changedChats = td.updates.mapNotNull {
        when (it) {
            is UpdateNewMessage -> it.message.chatId
            is UpdateMessageSendSucceeded -> it.message.chatId
            is UpdateMessageSendFailed -> it.message.chatId
            is UpdateChatLastMessage -> it.chatId
            is UpdateMessageContent -> it.chatId
            is UpdateMessageEdited -> it.chatId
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
        td.send(SetTdlibParameters(databaseDirectory = databaseDirectory, apiId = apiId,
            apiHash = apiHash, useMessageDatabase = true, systemLanguageCode = "en",
            deviceModel = "BeyGram KMP", applicationVersion = "0.1.0"))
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
        // A 404 on loadChats means the server has no more chats to load.
        try { td.send(LoadChats(chatList = ChatListMain, limit = 50)) }
        catch (e: TdException) { if (e.code != 404) throw e }
        return td.send(GetChats(chatList = ChatListMain, limit = 50)).chatIds.map { id ->
            val chat = td.send(GetChat(chatId = id))
            rememberChat(chat)
            ChatRow(id, chat.title, issued(chat.avatarRef()))
        }
    }
    override suspend fun open(chat: Long) { td.send(OpenChat(chatId = chat)) }
    override suspend fun leave(chat: Long) { td.send(CloseChat(chatId = chat)) }
    override suspend fun history(chat: Long): List<TextRow> {
        val requestedAt = mediaRevision.value
        val messages = td.send(GetChatHistory(chatId = chat, limit = 50)).messages.filterNotNull()
        if (messages.any { it.isChatMedia() }) {
            // A trusted GetChat result is necessary before any chat media can transfer.
            try { rememberChat(td.send(GetChat(chatId = chat))) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { allowedChats.update { it + (chat to false) }; downloads.disallow(chat) }
        }
        val allowed = allowedChats.value[chat] == true && chat !in revokedMediaChats.value
        return messages.map {
            val status = when (it.sendingState) {
                is MessageSendingStatePending -> TextStatus.Pending
                is MessageSendingStateFailed -> TextStatus.Failed
                null -> TextStatus.Sent
            }
            val key = chat to it.id
            val revision = mediaRevisions.value[key] ?: 0L
            val media = it.mediaSummary(allowed && key !in deletedMedia.value && revision <= requestedAt)?.let { summary ->
                fun scoped(ref: ChatMediaRef?) = issued(ref?.copy(messageId = it.id, revision = revision))
                summary.copy(file = scoped(summary.file), thumbnail = scoped(summary.thumbnail))
            }
            TextRow(it.id, it.chatBody(), it.isOutgoing, status, media)
        }.asReversed()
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
    override val chatFolders: StateFlow<ChatFoldersSnapshot> get() = foldersController.chatFolders
    override val activeChatList: StateFlow<ChatListFilterTarget> get() = foldersController.activeChatList
    override val folderChats: StateFlow<Map<Int, List<FolderChatItem>>> get() = foldersController.folderChats
    override val activeChats: StateFlow<List<FolderChatItem>> get() = foldersController.activeChats
    override val folderLoadStates: StateFlow<Map<Int, ChatFolderLoadState>> get() = foldersController.folderLoadStates
    override suspend fun selectChatList(target: ChatListFilterTarget) = foldersController.selectChatList(target)
    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int) = foldersController.loadMoreFolderChats(folderId, limit)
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

    override suspend fun shutdown() { try { td.close() } finally { lifetime.cancel() } }
    override fun close() { lifetime.cancel() }
}
