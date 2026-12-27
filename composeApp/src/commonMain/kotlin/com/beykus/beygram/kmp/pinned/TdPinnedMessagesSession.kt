package com.beykus.beygram.kmp.pinned

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import com.beykus.beygram.kmp.previewText
import io.xbot.tdlib.api.*
import kotlinx.coroutines.flow.StateFlow

/** Projects only safe text/caption/labels: no download refs, media archive, clipboard or read receipts. */
internal class TdPinnedMessagesSession(
    override val chatId: Long,
    override val revision: StateFlow<Long>,
    private val current: () -> Boolean,
    private val stable: (Long) -> Boolean,
    private val dispatch: suspend (TdFunction<out TdObject>, Long, Boolean) -> TdObject,
    private val commit: suspend (Long, () -> Unit) -> Unit,
    private val chatAllowed: suspend (Chat) -> Boolean,
    private val rowAllowed: (Message, Long) -> Boolean,
    private val mediaRevision: () -> Long,
    private val onMutation: suspend () -> Unit,
    private val onClose: suspend () -> Unit,
) : PinnedMessagesSession {
    override fun isCurrent() = current()
    override fun isRevisionCurrent(version: Long) = stable(version)
    private class Projection<T>(val value: T)
    /** Final projection and receipt mutation share the same identity gate. Native IO has already finished. */
    private suspend fun <T> publish(version: Long, render: () -> T): T {
        var result: Projection<T>? = null
        commit(version) { result = Projection(render()) }
        return checkNotNull(result).value
    }
    private fun requireStable(version: Long) { if (!stable(version)) throw PinnedViewChanged() }
    private suspend fun allowedChat(version: Long): Boolean {
        requireStable(version)
        val chat = dispatch(GetChat(chatId = chatId), version, false) as Chat
        val allowed = chat.id == chatId && chat.canEnterGhostArchive() && chatAllowed(chat)
        return publish(version) { allowed }
    }
    private fun project(message: Message, floor: Long): PinnedRow? =
        if (message.chatId == chatId && message.id > 0L && message.topicId == null &&
            message.sendingState == null && message.schedulingState == null && message.autoDeleteIn <= 0.0 && message.selfDestructIn <= 0.0 &&
            message.canEnterGhostArchive() && rowAllowed(message, floor))
            PinnedRow(message.id, message.previewText().take(4096), message.isOutgoing, message.isPinned)
        else null

    override suspend fun page(fromId: Long, query: String): PinnedPage? {
        require(fromId >= 0L && query.length <= 256)
        val version = revision.value
        val floor = mediaRevision()
        if (!allowedChat(version)) return null
        val response = dispatch(SearchChatMessages(chatId = chatId, topicId = null, query = query.trim(),
            senderId = null, fromMessageId = fromId, offset = 0, limit = 50,
            filter = SearchMessagesFilterPinned), version, false) as FoundChatMessages
        return publish(version) {
            val rows = response.messages.orEmpty().filterNotNull().asSequence().filter { it.isPinned }
                .mapNotNull { project(it, floor) }.distinctBy { it.id }.sortedByDescending { it.id }.toList()
            // Preserve the server cursor even when local privacy filtering removes every row of a page.
            val candidate = response.nextFromMessageId
            val next = candidate.takeIf { it > 0L && (fromId == 0L || it < fromId) } ?: 0L
            PinnedPage(rows, next)
        }
    }

    private suspend fun exact(messageId: Long, version: Long, floor: Long): PinnedRow? {
        val message = dispatch(GetMessage(chatId = chatId, messageId = messageId), version, false) as Message
        return publish(version) { if (message.id != messageId) null else project(message, floor) }
    }

    override suspend fun context(messageId: Long): PinnedContext? {
        require(messageId > 0L)
        val version = revision.value
        val floor = mediaRevision()
        if (!allowedChat(version) || exact(messageId, version, floor)?.pinned != true) return null
        // Only this explicit jump requests a bounded history window. The chat is not opened,
        // no mark-read is sent, and the latest timeline / composer are not replaced.
        val history = dispatch(GetChatHistory(chatId = chatId, fromMessageId = messageId, offset = -15,
            limit = 40, onlyLocal = false), version, false) as Messages
        val target = exact(messageId, version, floor)?.takeIf { it.pinned } ?: return null
        if (!allowedChat(version)) return null
        return publish(version) {
            val rows = (listOf(target) + history.messages.orEmpty().filterNotNull().mapNotNull { project(it, floor) })
                .distinctBy { it.id }.sortedBy { it.id }
            PinnedContext(target.id, rows)
        }
    }

    override suspend fun inspect(messageId: Long): PinTarget? {
        require(messageId > 0L)
        val version = revision.value
        val floor = mediaRevision()
        if (!allowedChat(version)) return null
        val row = exact(messageId, version, floor) ?: return null
        val property = dispatch(GetMessageProperties(chatId = chatId, messageId = messageId), version, false) as MessageProperties
        return publish(version) {
            if (property.canBePinned && !property.hasProtectedContentByCurrentUser && !property.hasProtectedContentByOtherUser) PinTarget(row, version) else null
        }
    }

    override suspend fun setPinned(target: PinTarget) {
        val version = target.revision
        val id = target.row.id
        require(id > 0L)
        requireStable(version)
        val floor = mediaRevision()
        check(allowedChat(version)) { "Pinned message unavailable" }
        check(exact(id, version, floor)?.pinned == target.row.pinned) { "Pin state changed" }
        val property = dispatch(GetMessageProperties(chatId = chatId, messageId = id), version, false) as MessageProperties
        check(property.canBePinned && !property.hasProtectedContentByCurrentUser && !property.hasProtectedContentByOtherUser) { "Pin not permitted" }
        // Do not infer the action from a stale list/dialog. Recheck the exact native
        // message before the guarded mutation; the TDLib server still enforces rights.
        check(exact(id, version, floor)?.pinned == target.row.pinned && allowedChat(version)) { "Pin state changed" }
        val request = if (target.row.pinned) UnpinChatMessage(chatId = chatId, messageId = id)
            else PinChatMessage(chatId = chatId, messageId = id, disableNotification = true, onlyForSelf = false)
        check(dispatch(request, version, true) is Ok) { "Pin not accepted" }
        // An update may have arrived before Ok. No optimistic row; refresh actual pins.
        if (current()) onMutation()
    }

    override suspend fun close() = onClose()
}
