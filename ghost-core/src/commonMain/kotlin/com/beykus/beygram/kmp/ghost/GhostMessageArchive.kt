package com.beykus.beygram.kmp.ghost

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Delivery status kept by [GhostMessageArchive]; mirrors the app's text statuses without depending on them. */
enum class GhostMessageStatus { Sent, Pending, Failed }

/** A message as currently known by the app (`history()` snapshot or a live incoming message). */
data class GhostMessageSnapshot(
    val id: Long,
    val body: String,
    val outgoing: Boolean,
    val status: GhostMessageStatus = GhostMessageStatus.Sent,
)

/**
 * A message remembered by [GhostMessageArchive].
 *
 * [deleted] marks an incoming message removed by the other side; its [body] stays the text it had at deletion.
 * [edited] marks a message whose content was edited; [previousBodies] keeps the earlier texts, oldest first, so
 * [originalBody] is the first text seen before the first edit. Previous texts are only exposed by
 * [GhostMessageArchive.visible] when [GhostModeConfig.preserveEditedMessages] is on.
 */
data class GhostArchivedMessage(
    val chatId: Long,
    val id: Long,
    val body: String,
    val outgoing: Boolean,
    val status: GhostMessageStatus = GhostMessageStatus.Sent,
    val deleted: Boolean = false,
    val edited: Boolean = false,
    val previousBodies: List<String> = emptyList(),
    val deletedAtMillis: Long? = null,
    val editedAtMillis: Long? = null,
) {
    /** The first text remembered before edits, or null when the message was never edited. */
    val originalBody: String? get() = previousBodies.firstOrNull()
}

/**
 * Pure in-memory Chat Memory archive behind Ghost Mode.
 *
 * It mirrors the parts of BeyGram's Chat Memory that apply to the KMP client: incoming messages deleted by the
 * other side stay available, and earlier texts of edited messages are kept. Nothing is persisted, media is never
 * kept (only the text or caption body), and outgoing messages are never preserved as deleted (deleting our own
 * message is our own action, matching BeyGram).
 *
 * All operations are atomic through [MutableStateFlow] and safe to call from any thread. Storage is bounded:
 * [maxMessagesPerChat] messages per chat (deleted messages are evicted last), the least recently used chat is
 * evicted beyond [maxChats], and at most [maxPreviousBodies] earlier texts are kept per message (the original text
 * is kept first).
 *
 * With both preservation flags off [visible] returns the current rows unchanged, so default behaviour is identical
 * to a client without Ghost Mode.
 */
class GhostMessageArchive(
    private val maxMessagesPerChat: Int = DEFAULT_MAX_MESSAGES_PER_CHAT,
    private val maxChats: Int = DEFAULT_MAX_CHATS,
    private val maxPreviousBodies: Int = DEFAULT_MAX_PREVIOUS_BODIES,
) {
    init {
        require(maxMessagesPerChat > 0) { "maxMessagesPerChat must be positive" }
        require(maxChats > 0) { "maxChats must be positive" }
        require(maxPreviousBodies > 0) { "maxPreviousBodies must be positive" }
    }

    private data class ArchiveState(
        val chats: Map<Long, Map<Long, GhostArchivedMessage>> = emptyMap(),
        /** Least recently touched chat first, most recent last. */
        val order: List<Long> = emptyList(),
    )

    private val _state = MutableStateFlow(ArchiveState())

    /**
     * Remembers the latest known snapshot of [rows] in [chatId]. New messages are added; a changed body of a known
     * message is recorded as an edit (the old body becomes a previous version); archived deleted messages keep the
     * text they had at deletion and are not overwritten by a stale snapshot. An empty [rows] list keeps retained
     * deleted messages intact (TDLib history no longer returns them).
     */
    fun remember(chatId: Long, rows: List<GhostMessageSnapshot>) {
        if (rows.isEmpty()) return
        val snapshots = rows.associateBy { it.id }
        _state.update { state ->
            val existing = state.chats[chatId].orEmpty()
            val merged = HashMap<Long, GhostArchivedMessage>(existing.size + snapshots.size)
            merged.putAll(existing)
            for ((id, row) in snapshots) {
                val saved = existing[id]
                merged[id] = when {
                    saved == null -> GhostArchivedMessage(
                        chatId = chatId, id = id, body = row.body, outgoing = row.outgoing, status = row.status,
                    )
                    saved.deleted -> saved
                    saved.body != row.body -> saved.copy(
                        body = row.body,
                        outgoing = row.outgoing,
                        status = row.status,
                        edited = true,
                        previousBodies = appendVersion(saved.previousBodies, saved.body),
                    )
                    else -> saved.copy(outgoing = row.outgoing, status = row.status)
                }
            }
            state.touch(chatId, bound(merged))
        }
    }

    /**
     * Marks [ids] as deleted by the other side at [nowMillis]. Only archived incoming messages are marked; messages
     * that are unknown or outgoing are ignored, and the first deletion time is kept. Use the current time from the
     * caller (e.g. `System.currentTimeMillis()` in the adapter).
     */
    fun onDeleted(chatId: Long, ids: Collection<Long>, nowMillis: Long) {
        if (ids.isEmpty()) return
        _state.update { state ->
            val existing = state.chats[chatId] ?: return@update state
            var changed = false
            val updated = HashMap(existing)
            for (id in ids) {
                val saved = existing[id] ?: continue
                if (saved.outgoing || saved.deleted) continue
                updated[id] = saved.copy(deleted = true, deletedAtMillis = nowMillis)
                changed = true
            }
            if (!changed) state else state.touch(chatId, updated)
        }
    }

    /**
     * Marks an archived message as edited at [nowMillis] without a known new text (`UpdateMessageEdited` carries
     * only the edit date and reply markup). Unknown and deleted messages are ignored.
     */
    fun onEdited(chatId: Long, id: Long, nowMillis: Long) {
        _state.update { state ->
            val existing = state.chats[chatId] ?: return@update state
            val saved = existing[id] ?: return@update state
            if (saved.deleted) return@update state
            state.touch(chatId, existing + (id to saved.copy(edited = true, editedAtMillis = nowMillis)))
        }
    }

    /**
     * Records that message [id] changed its text to [newText] at [nowMillis] (`UpdateMessageContent`). If the
     * archived text differs, the old text is kept as a previous version and the new text becomes current. A message
     * that was never seen is not stored because its earlier text is unknown; a deleted message keeps its deletion
     * text. Identical text is a no-op.
     */
    fun onEdited(chatId: Long, id: Long, newText: String, nowMillis: Long) {
        _state.update { state ->
            val existing = state.chats[chatId] ?: return@update state
            val saved = existing[id] ?: return@update state
            if (saved.deleted || saved.body == newText) return@update state
            val updated = saved.copy(
                body = newText,
                edited = true,
                previousBodies = appendVersion(saved.previousBodies, saved.body),
                editedAtMillis = nowMillis,
            )
            state.touch(chatId, existing + (id to updated))
        }
    }

    /**
     * Rows to show for [chatId]: [currentRows] in their original order, enriched with archived edits when
     * [GhostModeConfig.preserveEditedMessages] is on, and with archived deleted incoming messages (not present in
     * [currentRows]) merged in chronological id order when [GhostModeConfig.preserveDeletedMessages] is on.
     * With both switches off the current rows are returned unchanged with no flags.
     */
    fun visible(
        chatId: Long,
        currentRows: List<GhostMessageSnapshot>,
        config: GhostModeConfig,
    ): List<GhostArchivedMessage> {
        val archived = _state.value.chats[chatId].orEmpty()
        val preserveDeleted = config.preserveDeletedMessages
        val preserveEdited = config.preserveEditedMessages
        fun current(row: GhostMessageSnapshot): GhostArchivedMessage {
            val saved = if (preserveEdited) archived[row.id]?.takeUnless { it.deleted } else null
            return if (saved != null && saved.edited) {
                GhostArchivedMessage(
                    chatId = chatId, id = row.id, body = row.body, outgoing = row.outgoing, status = row.status,
                    edited = true, previousBodies = saved.previousBodies, editedAtMillis = saved.editedAtMillis,
                )
            } else {
                GhostArchivedMessage(chatId = chatId, id = row.id, body = row.body, outgoing = row.outgoing, status = row.status)
            }
        }
        val currentIds = currentRows.mapTo(HashSet()) { it.id }
        val deleted = if (preserveDeleted) {
            archived.values.filter { it.deleted && it.id !in currentIds }.map { saved ->
                saved.copy(
                    edited = preserveEdited && saved.edited,
                    previousBodies = if (preserveEdited) saved.previousBodies else emptyList(),
                    editedAtMillis = if (preserveEdited) saved.editedAtMillis else null,
                )
            }
        } else {
            emptyList()
        }
        if (deleted.isEmpty()) return currentRows.map(::current)
        return (currentRows.map(::current) + deleted).sortedBy { it.id }
    }

    /** Archived messages of [chatId], oldest first, for diagnostics and tests. */
    fun archived(chatId: Long): List<GhostArchivedMessage> =
        _state.value.chats[chatId].orEmpty().values.sortedBy { it.id }

    fun messageCount(chatId: Long): Int = _state.value.chats[chatId]?.size ?: 0

    fun totalMessages(): Int = _state.value.chats.values.sumOf { it.size }

    /** Remove copies that are no longer eligible for retention. */
    fun forget(chatId: Long, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        _state.update { state ->
            val existing = state.chats[chatId] ?: return@update state
            val kept = existing - ids.toSet()
            if (kept.isEmpty()) ArchiveState(state.chats - chatId, state.order - chatId)
            else state.copy(chats = state.chats + (chatId to kept))
        }
    }

    /** Drops everything remembered for [chatId]. */
    fun clear(chatId: Long) {
        _state.update { state ->
            if (chatId !in state.chats) state
            else ArchiveState(state.chats - chatId, state.order - chatId)
        }
    }

    /** Drops every archived chat, e.g. when both preservation switches are turned off. */
    fun clearAll() {
        _state.update { state -> if (state.chats.isEmpty()) state else ArchiveState() }
    }

    private fun appendVersion(previous: List<String>, oldBody: String): List<String> {
        val appended = previous + oldBody
        return if (appended.size <= maxPreviousBodies) appended else appended.take(maxPreviousBodies)
    }

    /** Keeps the newest [maxMessagesPerChat] messages, preferring to evict non-deleted messages before deleted ones. */
    private fun bound(messages: Map<Long, GhostArchivedMessage>): Map<Long, GhostArchivedMessage> {
        if (messages.size <= maxMessagesPerChat) return messages
        val kept = HashMap(messages)
        val excess = kept.size - maxMessagesPerChat
        val evictionOrder = kept.values.sortedWith(
            compareBy<GhostArchivedMessage> { if (it.deleted) 1 else 0 }.thenBy { it.id }
        )
        for (victim in evictionOrder.take(excess)) kept.remove(victim.id)
        return kept
    }

    private fun ArchiveState.touch(chatId: Long, messages: Map<Long, GhostArchivedMessage>): ArchiveState {
        var chats = this.chats + (chatId to messages)
        var order = (this.order - chatId) + chatId
        while (order.size > maxChats) {
            val evicted = order.first()
            order = order.drop(1)
            chats = chats - evicted
        }
        return ArchiveState(chats, order)
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES_PER_CHAT = 500
        const val DEFAULT_MAX_CHATS = 32
        const val DEFAULT_MAX_PREVIOUS_BODIES = 8
    }
}
