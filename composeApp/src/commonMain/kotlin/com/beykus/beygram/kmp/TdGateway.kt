package com.beykus.beygram.kmp

import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class TdGateway internal constructor(private val databaseDirectory: String, native: TdLib) : Telegram {
    constructor(databaseDirectory: String) : this(databaseDirectory, NativeTdLib)
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val td = TdClient.create(native, lifetime)
    private val documents = DocumentUploads()

    init {
        // This subscription is independent of the currently visible chat.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            td.updates.collect { update ->
                when (update) {
                    is UpdateMessageSendSucceeded -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateMessageSendFailed -> documents.complete(UploadKey(update.message.chatId, update.oldMessageId))
                    is UpdateDeleteMessages -> if (update.isPermanent && !update.fromCache) {
                        update.messageIds.forEach { documents.complete(UploadKey(update.chatId,it)) }
                    }
                    else -> Unit
                }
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
            val chat = td.send(GetChat(chatId = id)); ChatRow(id, chat.title)
        }
    }
    override suspend fun open(chat: Long) { td.send(OpenChat(chatId = chat)) }
    override suspend fun leave(chat: Long) { td.send(CloseChat(chatId = chat)) }
    override suspend fun history(chat: Long): List<TextRow> =
        td.send(GetChatHistory(chatId = chat, limit = 50)).messages.filterNotNull().map {
            val status = when (it.sendingState) {
                is MessageSendingStatePending -> TextStatus.Pending
                is MessageSendingStateFailed -> TextStatus.Failed
                null -> TextStatus.Sent
            }
            val text = when (val content = it.content) {
                is MessageText -> content.text.text
                is MessageDocument -> content.document.fileName.ifBlank { "Document" }
                else -> "[Media]"
            }
            TextRow(it.id, text, it.isOutgoing, status)
        }.asReversed()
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
    override suspend fun shutdown() { try { td.close() } finally { lifetime.cancel() } }
    override fun close() { lifetime.cancel() }
}
