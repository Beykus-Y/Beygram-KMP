package com.beykus.beygram.kmp.search

import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.runCatchingExceptCancellation
import com.beykus.beygram.kmp.CONCEALED_MESSAGE_TEXT
import com.beykus.beygram.kmp.PreviewConcealmentSnapshot
import com.beykus.beygram.kmp.SearchPreviewChanged
import com.beykus.beygram.kmp.emptyPreviewConcealment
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
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal const val GLOBAL_SEARCH_CHAT_LIMIT_MAX = 50
private const val GLOBAL_SEARCH_DEFAULT_LIMIT = 20
private const val SEARCH_RPC_CONCURRENCY = 6

/**
 * Self-contained TDLib global search controller covering local/server chats, public chats,
 * and cross-chat message search with filters and offset pagination.
 */
internal class TdGlobalSearchController(
    private val tdProvider: () -> TdClient,
    private val onChatLoaded: (Chat) -> Unit,
    private val issueAvatar: (Chat) -> ChatMediaRef?,
    private val loadChat: suspend (TdClient, Long) -> Chat,
    private val current: () -> Boolean = { true },
    private val concealment: () -> PreviewConcealmentSnapshot = { emptyPreviewConcealment },
) : GlobalSearchGateway {
    constructor(tdProvider: () -> TdClient, onChatLoaded: (Chat) -> Unit, issueAvatar: (Chat) -> ChatMediaRef?) :
        this(tdProvider, onChatLoaded, issueAvatar, { client, id -> client.send(GetChat(chatId = id)) })
    private val td: TdClient get() = tdProvider()

    override suspend fun searchGlobalChats(query: String, limit: Int): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        runCatchingExceptCancellation {
            val trimmed = query.trim()
            if (trimmed.isBlank()) return@runCatchingExceptCancellation GlobalSearchPage(emptyList(), 0)
            val pageSize = limit.coerceIn(1, GLOBAL_SEARCH_CHAT_LIMIT_MAX)
            val (local, server) = coroutineScope {
                val localReq = async { td.send(SearchChats(query = trimmed, limit = pageSize)) }
                val serverReq = async {
                    try {
                        td.send(SearchChatsOnServer(query = trimmed, limit = pageSize))
                    } catch (_: TimeoutCancellationException) {
                        // A slow server lookup must not hide local matches.
                        null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                localReq.await() to serverReq.await()
            }
            val ids = (local.chatIds + server?.chatIds.orEmpty()).distinct()
            GlobalSearchPage(
                items = loadChats(ids, isPublic = false),
                totalCount = maxOf(local.totalCount, server?.totalCount ?: 0),
            )
        }

    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        runCatchingExceptCancellation {
            val normalized = parseGlobalSearchQuery(query).publicText
            if (normalized.isBlank()) return@runCatchingExceptCancellation GlobalSearchPage(emptyList(), 0)
            val found = td.send(SearchPublicChats(query = normalized))
            GlobalSearchPage(
                items = loadChats(found.chatIds.distinct(), isPublic = true),
                totalCount = found.totalCount,
            )
        }

    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> = runCatchingExceptCancellation {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@runCatchingExceptCancellation GlobalMessageSearchPage(emptyList(), emptyMap(), "")
        val client = td
        val requestedAt = concealment().version
        fun requireCurrent() {
            if (!current() || client !== td || concealment().version != requestedAt) throw SearchPreviewChanged()
        }
        requireCurrent()
        val minDate = filter.period.minDate(currentEpochSeconds()) ?: 0
        val found = client.send(
            SearchMessages(
                chatList = null,
                query = trimmed,
                offset = offset,
                limit = limit.coerceIn(1, 50),
                filter = filter.kind?.toTdFilter(),
                chatTypeFilter = filter.chatType?.toTdChatTypeFilter(),
                minDate = minDate,
                maxDate = 0,
            )
        )
        requireCurrent()
        val rawMessages = found.messages
        val chatIds = rawMessages.map { it.chatId }.distinct()
        val chatMap = loadChats(chatIds, isPublic = false, client = client).associateBy { it.id }
        requireCurrent()
        val visibleMessages = rawMessages.filter { chatMap[it.chatId]?.isSecret != true }
        val senderNames = resolveSenders(visibleMessages, chatMap, client)
        requireCurrent()
        val previews = concealment()
        val hits = visibleMessages.map { msg ->
            GlobalSearchMessageHit(
                chatId = msg.chatId,
                messageId = msg.id,
                text = if (previews.masks(msg.chatId, msg.id, requestedAt)) CONCEALED_MESSAGE_TEXT else msg.chatBody(),
                senderName = senderNames[msg.chatId to msg.id].orEmpty(),
                dateSeconds = msg.date.toLong(),
                mediaKind = msg.searchMediaKind(),
            )
        }
        requireCurrent()
        GlobalMessageSearchPage(
            messages = hits,
            chats = chatMap.filterValues { !it.isSecret },
            nextOffset = found.nextOffset,
        )
    }

    private suspend fun loadChats(ids: List<Long>, isPublic: Boolean, client: TdClient = td): List<GlobalSearchChatItem> = coroutineScope {
        val result = mutableListOf<GlobalSearchChatItem>()
        for (chunk in ids.distinct().chunked(SEARCH_RPC_CONCURRENCY)) {
            val batch = chunk.map { id ->
                async {
                    try {
                        val chat = loadChat(client, id)
                        onChatLoaded(chat)
                        val isBot = (chat.type as? ChatTypePrivate)?.let { priv ->
                            try {
                                client.send(GetUser(userId = priv.userId)).type is UserTypeBot
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                        } ?: false
                        chat.toSearchChatItem(
                            avatar = issueAvatar(chat),
                            isPublic = isPublic,
                            isBot = isBot,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
            result += batch.filterNotNull()
        }
        result
    }

    private suspend fun resolveSenders(
        messages: List<Message>,
        chats: Map<Long, GlobalSearchChatItem>,
        client: TdClient,
    ): Map<Pair<Long, Long>, String> = coroutineScope {
        val userNames = mutableMapOf<Long, String>()
        val userIds = messages.mapNotNull { (it.senderId as? MessageSenderUser)?.userId }.distinct()
        for (chunk in userIds.chunked(SEARCH_RPC_CONCURRENCY)) {
            val resolved = chunk.map { uid ->
                uid to async {
                    try {
                        val user = client.send(GetUser(userId = uid))
                        listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ""
                    }
                }
            }
            for ((uid, deferred) in resolved) {
                val name = deferred.await()
                if (name.isNotBlank()) userNames[uid] = name
            }
        }
        // Sender chats (channels forwarding into a chat) may not be among the result chats; resolve their titles too.
        val externalSenderChats = messages.mapNotNull { (it.senderId as? MessageSenderChat)?.chatId }
            .distinct()
            .filter { it !in chats }
        val senderChatTitles = HashMap<Long, String>()
        for (chunk in externalSenderChats.chunked(SEARCH_RPC_CONCURRENCY)) {
            chunk.map { chatId ->
                chatId to async {
                    try {
                        loadChat(client, chatId).title
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ""
                    }
                }
            }.forEach { (chatId, deferred) ->
                val title = deferred.await()
                if (title.isNotBlank()) senderChatTitles[chatId] = title
            }
        }

        messages.associate { msg ->
            val name = when (val sender = msg.senderId) {
                is MessageSenderUser -> userNames[sender.userId].orEmpty()
                is MessageSenderChat -> chats[sender.chatId]?.title ?: senderChatTitles[sender.chatId].orEmpty()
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
