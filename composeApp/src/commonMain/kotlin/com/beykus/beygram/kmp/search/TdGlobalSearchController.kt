package com.beykus.beygram.kmp.search

import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.FeatureAccountScope
import com.beykus.beygram.kmp.canShowWorkspacePreview
import com.beykus.beygram.kmp.workspacePreview
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.ChatTypeBasicGroup
import io.xbot.tdlib.api.ChatTypePrivate
import io.xbot.tdlib.api.ChatTypeSecret
import io.xbot.tdlib.api.ChatTypeSupergroup
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.GetUser
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.MessageAudio
import io.xbot.tdlib.api.MessageDocument
import io.xbot.tdlib.api.MessagePhoto
import io.xbot.tdlib.api.MessageSenderChat
import io.xbot.tdlib.api.MessageSenderUser
import io.xbot.tdlib.api.MessageVoiceNote
import io.xbot.tdlib.api.SearchChats
import io.xbot.tdlib.api.SearchChatsOnServer
import io.xbot.tdlib.api.SearchMessages
import io.xbot.tdlib.api.SearchMessagesChatTypeFilter
import io.xbot.tdlib.api.SearchMessagesChatTypeFilterChannel
import io.xbot.tdlib.api.SearchMessagesChatTypeFilterGroup
import io.xbot.tdlib.api.SearchMessagesChatTypeFilterPrivate
import io.xbot.tdlib.api.SearchMessagesFilter
import io.xbot.tdlib.api.SearchMessagesFilterAudio
import io.xbot.tdlib.api.SearchMessagesFilterDocument
import io.xbot.tdlib.api.SearchMessagesFilterPhotoAndVideo
import io.xbot.tdlib.api.SearchMessagesFilterUrl
import io.xbot.tdlib.api.SearchMessagesFilterVoiceNote
import io.xbot.tdlib.api.SearchPublicChats
import io.xbot.tdlib.api.UserTypeBot
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout

internal const val GLOBAL_SEARCH_CHAT_LIMIT_MAX = 50
internal const val GLOBAL_SEARCH_QUERY_LIMIT = 256
internal const val GLOBAL_SEARCH_HIT_LIMIT = 250
private const val GLOBAL_SEARCH_PARALLEL = 4

/**
 * Self-contained TDLib global search controller covering local/server chats, public chats,
 * and cross-chat message search with filters and offset pagination.
 */
internal class TdGlobalSearchController(
    private val td: TdClient,
    private val account: FeatureAccountScope,
    private val onChatLoaded: (Chat) -> Unit,
    private val issueAvatar: (Chat) -> ChatMediaRef?,
) : GlobalSearchGateway {

    override suspend fun searchGlobalChats(query: String, limit: Int): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        account.result { ticket ->
            val trimmed = boundedQuery(query)
            if (trimmed.isBlank()) return@result GlobalSearchPage(emptyList(), 0)
            val pageSize = limit.coerceIn(1, GLOBAL_SEARCH_CHAT_LIMIT_MAX)
            val (local, server) = coroutineScope {
                val localReq = async { td.send(SearchChats(query = trimmed, limit = pageSize)) }
                val serverReq = async {
                    try {
                        withTimeout(8_000L) { td.send(SearchChatsOnServer(query = trimmed, limit = pageSize)) }
                    } catch (_: TimeoutCancellationException) {
                        null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                localReq.await() to serverReq.await()
            }
            val ids = (local.chatIds + server?.chatIds.orEmpty()).distinct().take(pageSize)
            val items = loadChats(ticket, ids, isPublic = false)
            GlobalSearchPage(items, maxOf(items.size, local.totalCount, server?.totalCount ?: 0))
        }

    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        account.result { ticket ->
            val normalized = parseGlobalSearchQuery(boundedQuery(query)).publicText
            if (normalized.isBlank()) return@result GlobalSearchPage(emptyList(), 0)
            val found = td.send(SearchPublicChats(query = normalized))
            GlobalSearchPage(
                items = loadChats(ticket, found.chatIds.distinct().take(GLOBAL_SEARCH_CHAT_LIMIT_MAX), isPublic = true),
                totalCount = found.totalCount,
            )
        }

    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> = account.result { ticket ->
        val trimmed = boundedQuery(query)
        require(offset.length <= 1_024) { "Search offset is invalid" }
        if (trimmed.isBlank()) return@result GlobalMessageSearchPage(emptyList(), emptyMap(), "")
        val minDate = filter.period.minDate(currentEpochSeconds()) ?: 0
        val packetLimit = limit.coerceIn(1, GLOBAL_SEARCH_CHAT_LIMIT_MAX)
        val found = td.send(
            SearchMessages(
                chatList = null, query = trimmed, offset = offset, limit = packetLimit,
                filter = filter.kind?.toTdFilter(), chatTypeFilter = filter.chatType?.toTdChatTypeFilter(),
                minDate = minDate, maxDate = 0,
            )
        )
        account.requireCurrent(ticket)
        val candidates = found.messages.take(packetLimit).filter { it.canShowWorkspacePreview() }
        val chatMap = loadChats(ticket, candidates.map { it.chatId }.distinct(), isPublic = false).associateBy { it.id }
        // Unverified/missing chat metadata is a closed gate. Do not query senders for denied rows.
        val visible = candidates.filter { chatMap[it.chatId]?.canShowMessagePreview == true }
        val senderNames = resolveSenders(ticket, visible, chatMap)
        val hits = visible.map { msg ->
            GlobalSearchMessageHit(
                chatId = msg.chatId, messageId = msg.id, text = msg.workspacePreview(240),
                senderName = senderNames[msg.chatId to msg.id].orEmpty(),
                dateSeconds = msg.date.toLong(), mediaKind = msg.searchMediaKind(),
            )
        }
        GlobalMessageSearchPage(
            messages = hits,
            chats = chatMap.filterKeys { id -> visible.any { it.chatId == id } },
            nextOffset = found.nextOffset.takeIf { it != offset && it.length <= 1_024 }.orEmpty(),
        )
    }

    private fun boundedQuery(query: String): String {
        require(query.length <= GLOBAL_SEARCH_QUERY_LIMIT) { "Search query is too long" }
        return query.trim()
    }

    private suspend fun loadChats(ticket: FeatureAccountScope.Ticket, ids: List<Long>, isPublic: Boolean): List<GlobalSearchChatItem> =
        boundedMap(ids) { id ->
            try {
                account.requireCurrent(ticket)
                val chat = td.send(GetChat(chatId = id))
                if (chat.id != id || chat.type is ChatTypeSecret) return@boundedMap null
                val isBot = (chat.type as? ChatTypePrivate)?.let { priv ->
                    try {
                        account.requireCurrent(ticket)
                        td.send(GetUser(userId = priv.userId)).type is UserTypeBot
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                } ?: false
                account.publish(ticket) {
                    val avatar = if (!chat.hasProtectedContent) { onChatLoaded(chat); issueAvatar(chat) } else null
                    chat.toSearchChatItem(avatar = avatar, isPublic = isPublic, isBot = isBot)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }.filterNotNull()

    private suspend fun <T,R> boundedMap(values: List<T>, transform: suspend (T) -> R): List<R> =
        values.chunked(GLOBAL_SEARCH_PARALLEL).flatMap { batch ->
            coroutineScope { batch.map { item -> async { transform(item) } }.map { it.await() } }
        }

    private suspend fun resolveSenders(
        ticket: FeatureAccountScope.Ticket,
        messages: List<Message>,
        chats: Map<Long, GlobalSearchChatItem>,
    ): Map<Pair<Long, Long>, String> {
        val userIds = messages.mapNotNull { (it.senderId as? MessageSenderUser)?.userId }.distinct()
        val userNames = boundedMap(userIds) { uid ->
            account.requireCurrent(ticket)
            val name = try {
                val user = td.send(GetUser(userId = uid))
                if (user.id == uid) listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ").take(120)
                else ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ""
            }
            uid to name
        }.toMap()
        return messages.associate { msg ->
            val name = when (val sender = msg.senderId) {
                is MessageSenderUser -> userNames[sender.userId].orEmpty()
                is MessageSenderChat -> chats[sender.chatId]?.title.orEmpty()
            }
            (msg.chatId to msg.id) to name
        }
    }
}

private fun Chat.toSearchChatItem(
    avatar: ChatMediaRef?,
    isPublic: Boolean,
    isBot: Boolean,
): GlobalSearchChatItem {
    val isGroup = type is ChatTypeBasicGroup || (type is ChatTypeSupergroup && !(type as ChatTypeSupergroup).isChannel)
    val isChannel = type is ChatTypeSupergroup && (type as ChatTypeSupergroup).isChannel
    return GlobalSearchChatItem(
        id = id,
        title = title,
        avatar = avatar,
        isGroup = isGroup,
        isChannel = isChannel,
        isBot = isBot,
        isSecret = type is ChatTypeSecret,
        isPublic = isPublic,
        canShowMessagePreview = type !is ChatTypeSecret && !hasProtectedContent,
    )
}

private fun Message.searchMediaKind(): ChatMediaKind? = when (content) {
    is MessagePhoto -> ChatMediaKind.Photo
    is MessageVoiceNote -> ChatMediaKind.Voice
    is MessageAudio -> ChatMediaKind.Audio
    is MessageDocument -> ChatMediaKind.Document
    else -> null
}

private fun GlobalSearchMediaKind.toTdFilter(): SearchMessagesFilter = when (this) {
    GlobalSearchMediaKind.Media -> SearchMessagesFilterPhotoAndVideo
    GlobalSearchMediaKind.Files -> SearchMessagesFilterDocument
    GlobalSearchMediaKind.Links -> SearchMessagesFilterUrl
    GlobalSearchMediaKind.Voice -> SearchMessagesFilterVoiceNote
    GlobalSearchMediaKind.Music -> SearchMessagesFilterAudio
}

private fun GlobalSearchChatType.toTdChatTypeFilter(): SearchMessagesChatTypeFilter = when (this) {
    GlobalSearchChatType.Private -> SearchMessagesChatTypeFilterPrivate
    GlobalSearchChatType.Group -> SearchMessagesChatTypeFilterGroup
    GlobalSearchChatType.Channel -> SearchMessagesChatTypeFilterChannel
}
