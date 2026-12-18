package com.beykus.beygram.kmp

import kotlinx.coroutines.flow.Flow

enum class LoginStep { Loading, AppKeys, Phone, Code, Password, Ready, Unsupported, Closed }
data class ChatRow(val id: Long, val title: String)
data class TextRow(val id: Long, val body: String, val outgoing: Boolean)

/** The only contract application code needs. Wrapper-generated classes stay in TdGateway. */
interface Telegram : AutoCloseable {
    val login: Flow<LoginStep>
    val changedChats: Flow<Long>
    suspend fun start(): String
    suspend fun configure(apiId: Int, apiHash: String)
    suspend fun authenticate(step: LoginStep, value: String)
    suspend fun chats(): List<ChatRow>
    suspend fun open(chat: Long)
    suspend fun history(chat: Long): List<TextRow>
    suspend fun leave(chat: Long)
    suspend fun send(chat: Long, text: String)
    suspend fun shutdown()
}
