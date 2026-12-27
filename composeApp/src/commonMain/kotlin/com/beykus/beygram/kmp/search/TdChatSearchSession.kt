package com.beykus.beygram.kmp.search

import com.beykus.beygram.kmp.previewText
import io.xbot.tdlib.api.*
import kotlinx.coroutines.flow.StateFlow

internal const val CHAT_SEARCH_PAGE_SIZE = 50
internal const val CHAT_SEARCH_CONTEXT_LIMIT = 40
internal const val CHAT_SEARCH_CONTEXT_OFFSET = -15

internal fun ChatSearchKind.toNativeFilter(): SearchMessagesFilter = when (this) {
    ChatSearchKind.Media -> SearchMessagesFilterPhotoAndVideo
    ChatSearchKind.Files -> SearchMessagesFilterDocument
    ChatSearchKind.Links -> SearchMessagesFilterUrl
    ChatSearchKind.Voice -> SearchMessagesFilterVoiceNote
    ChatSearchKind.Music -> SearchMessagesFilterAudio
}

internal fun chatSearchRequest(chatId: Long, criteria: ChatSearchCriteria, cursor: Long): SearchChatMessages =
    SearchChatMessages(
        chatId = chatId, topicId = null, query = criteria.query.trim(), senderId = null,
        fromMessageId = cursor, offset = 0, limit = CHAT_SEARCH_PAGE_SIZE,
        filter = criteria.kind?.toNativeFilter(),
    )

/** Search snippets grant no media/download rights and stay entirely within the authorized chat. */
internal class TdChatSearchSession(
    override val chatId: Long,
    override val ownerRevision: Long,
    private val current: () -> Boolean,
    private val dispatch: suspend (TdFunction<out TdObject>) -> TdObject,
    private val historicalOlder: suspend (Long) -> com.beykus.beygram.kmp.HistoryPage,
    private val historicalRow: suspend (Long) -> com.beykus.beygram.kmp.TextRow?,
    private val visibilityVersion: () -> Long,
    private val stillVisible: (Message, Long) -> Boolean,
    private val contextWindow: suspend (Long) -> ChatSearchWindow?,
    private val windowCurrent: suspend (ChatSearchWindow) -> Boolean = { true },
    override val privacyRevoked: StateFlow<Boolean>? = null,
    private val releaseGlobalContext: () -> Unit = {},
) : ChatSearchSession {
    override fun isCurrent(): Boolean = current()
    override fun closeGlobalContext() = releaseGlobalContext()
    private fun assertCurrent() { if (!current()) throw ChatSearchOwnerChanged() }

    override val supportsHistoricalPaging: Boolean get() = privacyRevoked?.value != true
    override suspend fun olderPage(before: Long): com.beykus.beygram.kmp.HistoryPage {
        assertCurrent(); require(before > 0)
        return historicalOlder(before).also { assertCurrent() }
    }

    override suspend fun refreshRow(messageId: Long): com.beykus.beygram.kmp.TextRow? {
        assertCurrent(); require(messageId > 0)
        return historicalRow(messageId).also { assertCurrent() }
    }

    override suspend fun search(criteria: ChatSearchCriteria, fromMessageId: Long): ChatSearchPage {
        assertCurrent()
        require(fromMessageId >= 0)
        if (!criteria.active) return ChatSearchPage(emptyList(), 0, 0)
        val requestedAt = visibilityVersion()
        val found = dispatch(chatSearchRequest(chatId, criteria, fromMessageId)) as FoundChatMessages
        assertCurrent()
        val hits = found.messages.filterNotNull().filter { message ->
            message.chatId == chatId && message.id > 0 && stillVisible(message, requestedAt)
        }.distinctBy { it.id }.map { message ->
            ChatSearchHit(chatId, message.id, message.previewText().take(240), message.date.toLong())
        }
        assertCurrent()
        return ChatSearchPage(hits, found.nextFromMessageId, found.totalCount)
    }

    override suspend fun isWindowCurrent(window: ChatSearchWindow): Boolean =
        super<ChatSearchSession>.isWindowCurrent(window) && windowCurrent(window) && isCurrent()

    override suspend fun window(messageId: Long): ChatSearchWindow? {
        assertCurrent()
        require(messageId > 0)
        val window = contextWindow(messageId)
        assertCurrent()
        return window
    }
}
