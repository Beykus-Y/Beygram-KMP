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
        td.send(SendMessage(chatId = chat, inputMessageContent = InputMessageDocument(
            document = InputDocument(document = InputFileLocal(path = document.path),
                disableContentTypeDetection = true),
        )))
    }
    override suspend fun shutdown() { try { td.close() } finally { lifetime.cancel() } }
    override fun close() { lifetime.cancel() }
}
