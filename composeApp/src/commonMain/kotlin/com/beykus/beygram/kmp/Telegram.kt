package com.beykus.beygram.kmp

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

enum class LoginStep { Loading, AppKeys, Phone, Code, Password, Ready, Unsupported, Closed }
data class ChatRow(val id: Long, val title: String, val avatar: ChatMediaRef? = null)
/** Sent means TDLib accepted the message on the server, not delivery or read by the recipient. */
enum class TextStatus { Sent, Pending, Failed }
data class TextRow(val id: Long, val body: String, val outgoing: Boolean, val status: TextStatus = TextStatus.Sent, val media: ChatMediaSummary? = null,
    val sentAtEpochSeconds: Long = 0, val outboxReadThrough: Long? = null, val contentRevision: Long = 0)

data class HistoryPage(val rows: List<TextRow>, val nativeIds: List<Long> = rows.map(TextRow::id),
    val nativeRowCount: Int = nativeIds.size)
data class TimelineEdited(val chat: Long, val message: Long, val revision: Long)

/** The only contract application code needs. Wrapper-generated classes stay in TdGateway. */
interface Telegram : AutoCloseable {
    val login: Flow<LoginStep>
    val changedChats: Flow<Long>
    val changedTimelineRows: Flow<TimelineEdited> get() = emptyFlow()
    val removedTimelineRows: Flow<Pair<Long, List<Long>>> get() = emptyFlow()
    suspend fun start(): String
    suspend fun configure(apiId: Int, apiHash: String)
    suspend fun authenticate(step: LoginStep, value: String)
    suspend fun chats(): List<ChatRow>
    suspend fun open(chat: Long)
    suspend fun history(chat: Long): List<TextRow>
    val supportsOlderHistory: Boolean get() = false
    suspend fun olderHistory(chat: Long, before: Long): List<TextRow> = emptyList()
    suspend fun olderHistoryPage(chat: Long, before: Long): HistoryPage = HistoryPage(olderHistory(chat,before))
    suspend fun timelineRow(chat: Long, id: Long): TextRow? = null
    suspend fun leave(chat: Long)
    /** Returns after the request is accepted by TDLib, not after server confirmation. */
    suspend fun send(chat: Long, text: String)
    /** Sends a user-selected document only after a distinct explicit send action. */
    suspend fun sendDocument(chat: Long, document: LocalDocument): Unit = throw UnsupportedOperationException("Documents unavailable")
    suspend fun shutdown()
}

/** Subscribe before the first snapshot. Coalesce only relevant updates, not updates across chats. */
internal fun Telegram.observeHistory(chat: Long): Flow<List<TextRow>> = channelFlow {
    val refresh = Channel<Unit>(Channel.CONFLATED)
    launch(start = CoroutineStart.UNDISPATCHED) {
        changedChats.filter { it == chat }.collect { refresh.trySend(Unit) }
    }
    refresh.trySend(Unit)
    for (request in refresh) send(history(chat))
}
