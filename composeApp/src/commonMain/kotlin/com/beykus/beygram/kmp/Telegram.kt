package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostRequestResult
import com.beykus.beygram.kmp.ui.TimelineTextSpan
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

enum class LoginStep { Loading, AppKeys, Phone, Qr, Code, Password, Ready, Unsupported, Closed }
data class ChatRow(val id: Long, val title: String, val avatar: ChatMediaRef? = null)
/** Signed-in user profile shown in the desktop navigation drawer. */
data class SelfProfile(
    val name: String,
    val username: String = "",
    val phone: String = "",
    val avatar: ChatMediaRef? = null,
)
/** Sent means TDLib accepted the message on the server, not delivery or read by the recipient. */
enum class TextStatus { Sent, Pending, Failed }
data class TextRow(
    val id: Long,
    val body: String,
    val outgoing: Boolean,
    val status: TextStatus = TextStatus.Sent,
    val media: ChatMediaSummary? = null,
    val sentAtEpochSeconds: Long = 0,
    val outboxReadThrough: Long? = null,
    val contentRevision: Long = 0,
    /** Ghost Mode archive: the other side deleted this message and the local archive keeps it on screen. */
    val deleted: Boolean = false,
    /** Ghost Mode archive: the message was edited; [body] is the current text. */
    val edited: Boolean = false,
    /** Ghost Mode archive: the first remembered text before edits, when edited versions are preserved. */
    val originalBody: String? = null,
    /** Same-chat native reply target; no copied quote content or sender. */
    val replyTargetId: Long? = null,
    /** Inert display-only spans for this exact body/revision. */
    val textStyles: List<TimelineTextSpan> = emptyList(),
    /** The body is redacted; it must not be used as editable native text. */
    val hasConcealedText: Boolean = false,
    /** Receipt ledger version captured before the native snapshot request. */
    val previewVersion: Long = 0L,
    /** Ordinary live history only; activated by an exact display-time receipt check. */
    val linkPreview: TimelineLinkPreview? = null,
)

data class HistoryPage(val rows: List<TextRow>, val nativeIds: List<Long> = rows.map(TextRow::id),
    val nativeRowCount: Int = nativeIds.size)
data class TimelineEdited(val chat: Long, val message: Long, val revision: Long, val concealPrevious: Boolean = false)

/** The only contract application code needs. Wrapper-generated classes stay in TdGateway. */
interface Telegram : AutoCloseable {
    val login: Flow<LoginStep>
    /** Optional session generation, incremented even if the native login step stays Ready. */
    val authEpoch: StateFlow<Long>? get() = null
    val changedChats: Flow<Long>
    val changedTimelineRows: Flow<TimelineEdited> get() = emptyFlow()
    val removedTimelineRows: Flow<Pair<Long, List<Long>>> get() = emptyFlow()
    suspend fun start(): String
    suspend fun configure(apiId: Int, apiHash: String)
    suspend fun authenticate(step: LoginStep, value: String)
    /** Optional QR authorization. Login tokens exist only in this transient state. */
    val qrLogin: StateFlow<QrLoginState>? get() = null
    suspend fun requestQrLogin() {}
    suspend fun cancelQrLogin() {}
    suspend fun chats(): List<ChatRow>
    /** Signed-in account profile for the desktop side drawer; null when the gateway cannot provide it. */
    suspend fun selfProfile(): SelfProfile? = null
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
    /** Native photo support is opt-in. Non-native fixtures retain document semantics. */
    val supportsPhotoAttachments: Boolean get() = false
    suspend fun sendAttachment(
        chat: Long, document: LocalDocument, asPhoto: Boolean, expectedAuthEpoch: Long?,
        caption: String = "", replyTo: Long? = null, canDispatch: () -> Boolean,
    ) {
        if (asPhoto || caption.isNotEmpty() || replyTo != null) throw DocumentNotQueuedException()
        sendDocument(chat, document, expectedAuthEpoch, canDispatch)
    }

    /** Video is opt-in: a non-native gateway may not silently turn it into a document. */
    val supportsVideoAttachments: Boolean get() = false
    suspend fun sendVideoAttachment(
        chat: Long, document: LocalDocument, expectedAuthEpoch: Long?,
        caption: String = "", replyTo: Long? = null, canDispatch: () -> Boolean,
    ): Unit = throw DocumentNotQueuedException()

    /** Explicit attachment owner captured when the chat draft was created. Legacy gateways retain their contract. */
    suspend fun sendDocument(chat: Long, document: LocalDocument, expectedAuthEpoch: Long?) {
        if (expectedAuthEpoch != null && authEpoch?.value != expectedAuthEpoch) throw DocumentNotQueuedException()
        sendDocument(chat, document)
    }
    /** Optional live view gate, separate from account ownership. Native transports must
     * recheck it at their dispatch boundary after any suspending reservation. */
    suspend fun sendDocument(
        chat: Long, document: LocalDocument, expectedAuthEpoch: Long?, canDispatch: () -> Boolean,
    ) {
        if (!canDispatch()) throw DocumentNotQueuedException()
        sendDocument(chat, document, expectedAuthEpoch)
    }
    /**
     * Ghost Mode settings hook: the live controller backed by the TDLib gateway, or null for fixtures/gateways
     * without privacy controls. Settings UI can collect [GhostModeController.state] and mutate it here.
     */
    val ghost: GhostModeController? get() = null
    /**
     * Privacy-safe typing signal: sends `SendChatAction` (or `ChatActionCancel` when [typing] is false) unless
     * Ghost Mode hides typing for [chat]. Returns [GhostRequestResult.Suppressed] without contacting TDLib when blocked.
     */
    suspend fun sendTyping(chat: Long, typing: Boolean = true): GhostRequestResult = GhostRequestResult.Suppressed
    /**
     * Privacy-safe read receipt: sends `ViewMessages` for [ids] unless Ghost Mode hides read receipts for [chat].
     * [forceRead] `true` is an explicit mark-as-read, `false` a passive history view. Returns [GhostRequestResult.Suppressed]
     * when blocked.
     */
    suspend fun markRead(chat: Long, ids: List<Long>, forceRead: Boolean = true): GhostRequestResult = GhostRequestResult.Suppressed
    /** Privacy-safe presence switch; `online=true` is refused while Ghost Mode hides online. */
    suspend fun setOnline(online: Boolean): GhostRequestResult = GhostRequestResult.Suppressed
    /** Privacy-safe content-open signal (`OpenMessageContent`), refused when Ghost Mode hides content opens. */
    suspend fun openContent(chat: Long, messageId: Long): GhostRequestResult = GhostRequestResult.Suppressed
    /**
     * Signs the current account out via TDLib `LogOut`. Implementations without an account session may keep the
     * default no-op so fixtures and non-TDLib gateways remain source compatible.
     */
    suspend fun logout() {}
    suspend fun shutdown()
}

/** Subscribe before the first snapshot. Coalesce only relevant updates, not updates across chats. */
internal fun Telegram.observeHistory(chat: Long): Flow<List<TextRow>> = channelFlow {
    val refresh = Channel<Unit>(Channel.CONFLATED)
    launch(start = CoroutineStart.UNDISPATCHED) {
        changedChats.filter { it == chat }.collect { refresh.trySend(Unit) }
    }
    // Only the live observer refreshes stale audio capabilities after a verified
    // same-account Ready probe; do not re-open old chat IDs after an identity change.
    val music = (this@observeHistory as? TdGateway)?.telegramMusicGateway?.takeIf { it.supported }
    if (music != null) {
        val initial = music.currentIdentity()
        val epoch = this@observeHistory.authEpoch.value
        launch(start = CoroutineStart.UNDISPATCHED) {
            music.identity.filterNotNull().collect { fresh ->
                if (fresh != initial && fresh.epoch == epoch && (initial == null || fresh.owner == initial.owner))
                    refresh.trySend(Unit)
            }
        }
    }
    refresh.trySend(Unit)
    for (request in refresh) send(history(chat))
}
