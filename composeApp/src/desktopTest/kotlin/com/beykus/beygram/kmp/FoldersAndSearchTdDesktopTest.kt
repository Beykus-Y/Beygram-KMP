package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatFolderTab
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.folders.orderedFolderTabs
import com.beykus.beygram.kmp.search.GlobalSearchChatType
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchMediaKind
import com.beykus.beygram.kmp.search.GlobalSearchPeriod
import com.beykus.beygram.kmp.search.parseGlobalSearchQuery
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

private class FoldersAndSearchTdFixture : TdLib {
    // Native clients can dispatch requests from several worker coroutines.
    val requests = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    var failServerChatSearch = false

    fun emitAuth(type: String) {
        events.trySend(
            """{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}"""
        )
    }

    fun emitFolders(idsAndTitles: List<Pair<Int, String>>, mainPos: Int) {
        val obj = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatFolders")
            put("main_chat_list_position", mainPos)
            put("are_tags_enabled", false)
            put(
                "chat_folders",
                buildJsonArray {
                    idsAndTitles.forEach { (id, title) ->
                        add(
                            buildJsonObject {
                                put("@type", "chatFolderInfo")
                                put("id", id)
                                put(
                                    "name",
                                    buildJsonObject {
                                        put("@type", "chatFolderName")
                                        put(
                                            "text",
                                            buildJsonObject {
                                                put("@type", "formattedText")
                                                put("text", title)
                                            }
                                        )
                                        put("animate_custom_emoji", false)
                                    }
                                )
                                put(
                                    "icon",
                                    buildJsonObject {
                                        put("@type", "chatFolderIcon")
                                        put("name", "Custom")
                                    }
                                )
                                put("color_id", 1)
                                put("is_shareable", false)
                                put("has_my_invite_links", false)
                            }
                        )
                    }
                }
            )
        }
        events.trySend(obj.toString())
    }

    fun emitFolderUnread(folderId: Int, unreadCount: Int) {
        val obj = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateUnreadChatCount")
            put(
                "chat_list",
                buildJsonObject {
                    put("@type", "chatListFolder")
                    put("chat_folder_id", folderId)
                }
            )
            put("total_count", 5)
            put("unread_count", unreadCount)
            put("unread_unmuted_count", unreadCount)
            put("marked_as_unread_count", 0)
            put("marked_as_unread_unmuted_count", 0)
        }
        events.trySend(obj.toString())
    }

    override fun createClientId() = 1

    private fun chatJson(id: Long, title: String, isSecret: Boolean = false, folderId: Int? = null): JsonObject =
        buildJsonObject {
            put("@type", "chat")
            put("id", id)
            put("title", title)
            put(
                "type",
                buildJsonObject {
                    if (isSecret) {
                        put("@type", "chatTypeSecret")
                        put("secret_chat_id", 55)
                        put("user_id", 77)
                    } else {
                        put("@type", "chatTypePrivate")
                        put("user_id", id)
                    }
                }
            )
            put(
                "positions",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("@type", "chatPosition")
                            put("list", buildJsonObject { put("@type", "chatListMain") })
                            put("order", 100L + id)
                            put("is_pinned", false)
                        }
                    )
                    if (folderId != null) {
                        add(
                            buildJsonObject {
                                put("@type", "chatPosition")
                                put("list", buildJsonObject { put("@type", "chatListFolder"); put("chat_folder_id", folderId) })
                                put("order", 500L + id)
                                put("is_pinned", id == 102L)
                            }
                        )
                    }
                }
            )
            for ((k, t) in listOf(
                "permissions" to "chatPermissions",
                "notification_settings" to "chatNotificationSettings",
                "available_reactions" to "chatAvailableReactionsAll",
                "video_chat" to "videoChat",
            )) put(k, buildJsonObject { put("@type", t) })
        }

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> {
                    put("@type", "optionValueString")
                    put("value", "1.8.71")
                }
                "loadChats" -> {
                    put("@type", "error")
                    put("code", 404)
                    put("message", "No more chats")
                }
                "getChats" -> {
                    val listType = json["chat_list"]?.jsonObject?.get("@type")?.jsonPrimitive?.content
                    put("@type", "chats")
                    put("total_count", 2)
                    put(
                        "chat_ids",
                        buildJsonArray {
                            if (listType == "chatListFolder") {
                                add(JsonPrimitive(101L))
                                add(JsonPrimitive(102L))
                            } else {
                                add(JsonPrimitive(101L))
                            }
                        }
                    )
                }
                "getChat" -> {
                    val id = json.getValue("chat_id").jsonPrimitive.content.toLong()
                    val obj = when (id) {
                        101L -> chatJson(101L, "Alpha Chat", folderId = 10)
                        102L -> chatJson(102L, "Pinned Work", folderId = 10)
                        201L -> chatJson(201L, "Public News")
                        999L -> chatJson(999L, "Secret Whisper", isSecret = true)
                        else -> chatJson(id, "Chat $id")
                    }
                    obj.forEach { (k, v) -> put(k, v) }
                }
                "getMe", "getUser" -> {
                    put("@type", "user")
                    put("id", if (kind == "getMe") 99L else json.getValue("user_id").jsonPrimitive.content.toLong())
                    put("first_name", "Alice")
                    put("last_name", "Smith")
                    put("status", buildJsonObject { put("@type", "userStatusEmpty") })
                    put("type", buildJsonObject { put("@type", "userTypeRegular") })
                }
                "searchChats" -> {
                    put("@type", "chats")
                    put("total_count", 1)
                    put("chat_ids", buildJsonArray { add(JsonPrimitive(101L)) })
                }
                "searchChatsOnServer" -> {
                    if (failServerChatSearch) {
                        put("@type", "error")
                        put("code", 500)
                        put("message", "Server timeout")
                    } else {
                        put("@type", "chats")
                        put("total_count", 2)
                        put("chat_ids", buildJsonArray { add(JsonPrimitive(102L)) })
                    }
                }
                "searchPublicChats" -> {
                    put("@type", "chats")
                    put("total_count", 1)
                    put("chat_ids", buildJsonArray { add(JsonPrimitive(201L)) })
                }
                "searchMessages" -> {
                    val offset = json["offset"]?.jsonPrimitive?.content.orEmpty()
                    put("@type", "foundMessages")
                    put("total_count", 2)
                    put("next_offset", if (offset.isEmpty()) "page_2" else "")
                    put(
                        "messages",
                        buildJsonArray {
                            if (offset.isEmpty()) {
                                add(
                                    buildJsonObject {
                                        put("@type", "message")
                                        put("id", 501L)
                                        put("chat_id", 101L)
                                        put("date", 1_700_000_000)
                                        put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 7L) })
                                        put("can_be_saved", true)
                                        put(
                                            "content",
                                            buildJsonObject {
                                                put("@type", "messageText")
                                                put("text", buildJsonObject { put("@type", "formattedText"); put("text", "Hello global match") })
                                            }
                                        )
                                    }
                                )
                                add(
                                    buildJsonObject {
                                        put("@type", "message")
                                        put("id", 502L)
                                        put("chat_id", 999L)
                                        put("date", 1_700_000_001)
                                        put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 7L) })
                                        put("can_be_saved", false)
                                        put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 8L) })
                                        put(
                                            "content",
                                            buildJsonObject {
                                                put("@type", "messageText")
                                                put("text", buildJsonObject { put("@type", "formattedText"); put("text", "Secret must be hidden") })
                                            }
                                        )
                                    }
                                )
                            } else {
                                add(
                                    buildJsonObject {
                                        put("@type", "message")
                                        put("id", 503L)
                                        put("chat_id", 102L)
                                        put("date", 1_700_000_010)
                                        put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 7L) })
                                        put("can_be_saved", true)
                                        put(
                                            "content",
                                            buildJsonObject {
                                                put("@type", "messageText")
                                                put("text", buildJsonObject { put("@type", "formattedText"); put("text", "Page two hit") })
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    )
                }
                else -> put("@type", "ok")
            }
        }
        events.trySend(answer.toString())
        if (kind == "getOption") emitAuth("authorizationStateReady")
        if (kind == "close") {
            emitAuth("authorizationStateClosed")
            events.close()
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")

    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
}

class FoldersAndSearchTdDesktopTest {

    @Test
    fun parseGlobalSearchQueryNormalizesAtAndLinks() {
        assertEquals("durov", parseGlobalSearchQuery("  @durov ").publicText)
        assertEquals("durov", parseGlobalSearchQuery("https://t.me/durov?single").publicText)
        assertEquals("durov", parseGlobalSearchQuery("telegram.me/@durov/").username)
        assertEquals(null, parseGlobalSearchQuery("plain text").username)
    }

    @Test
    fun tdGatewayLoadsFoldersSwitchesChatListAndResetsOnRemovalOrLogout(): Unit = runBlocking {
        val fixture = FoldersAndSearchTdFixture()
        val gateway = TdGateway("fixture-folders", fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    fixture.emitFolders(listOf(10 to "Work", 20 to "News"), mainPos = 1)
                    val snapshot = gateway.chatFolders.first { it.initialized && it.folders.size == 2 }
                    assertEquals(
                        listOf(ChatFolderTab.Folder(10), ChatFolderTab.Main, ChatFolderTab.Folder(20)),
                        orderedFolderTabs(snapshot),
                        "native folder tab order",
                    )

                    fixture.emitFolderUnread(10, 4)
                    val updated = gateway.chatFolders.first { it.folders.first().unreadChats == 4 }
                    assertEquals(4, updated.folders.first().unreadChats, "native unread count")

                    gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                    assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value, "selected folder")
                    val folderItems = gateway.activeChats.value
                    assertEquals(listOf(102L, 101L), folderItems.map { it.id }, "folder rows after selection returns")
                    assertTrue(folderItems.first().isPinned, "native pinned row stays first")

                    // The initial selection above must synchronously publish rows
                    // even while both eager folder loads share this chat cache.
                    // Switching away and back to the loaded folder must also
                    // return its actual ordered rows, not the previous list,
                    // without an additional network page.
                    gateway.selectChatList(ChatListFilterTarget.Main).getOrThrow()
                    assertEquals(ChatListFilterTarget.Main, gateway.activeChatList.value)
                    val requestCount = fixture.requests.count {
                        it["@type"]?.jsonPrimitive?.content == "loadChats" &&
                            it["chat_list"]?.jsonObject?.get("chat_folder_id")?.jsonPrimitive?.int == 10
                    }
                    gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                    assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                    assertEquals(listOf(102L, 101L), gateway.activeChats.value.map { it.id }, "loaded folder rows after selection returns")
                    assertTrue(gateway.activeChats.value.first().isPinned)
                    assertEquals(requestCount, fixture.requests.count {
                        it["@type"]?.jsonPrimitive?.content == "loadChats" &&
                            it["chat_list"]?.jsonObject?.get("chat_folder_id")?.jsonPrimitive?.int == 10
                    }, "loaded folder selection does not request another page")

                    // Deleting the active folder must fall back to Main
                    fixture.emitFolders(listOf(20 to "News"), mainPos = 0)
                    val remaining = gateway.chatFolders.first { it.folders.map { folder -> folder.id } == listOf(20) }
                    assertEquals(listOf(20), remaining.folders.map { it.id })
                    // The native handler emits folder metadata, then load states
                    // and the independent active-list flow. Metadata alone is
                    // not a barrier for the fallback; await the actual state.
                    val fallback = gateway.activeChatList.first { it == ChatListFilterTarget.Main }
                    assertEquals(ChatListFilterTarget.Main, fallback, "removed folder falls back to Main")
                    assertFalse(10 in gateway.folderLoadStates.value)

                    // Auth loss clears all account-bound folder state.
                    fixture.emitAuth("authorizationStateClosing")
                    gateway.chatFolders.first { !it.initialized && it.folders.isEmpty() }
                    gateway.folderChats.first { it.isEmpty() }
                    gateway.activeChats.first { it.isEmpty() }
                    gateway.folderLoadStates.first { it.isEmpty() }
                    assertEquals(ChatListFilterTarget.Main, gateway.activeChatList.value)
                }
            }
        } finally {
            gateway.shutdown()
        }
    }

    @Test
    fun tdGatewayRunsGlobalChatPublicAndFilteredMessageSearch(): Unit = runBlocking {
        val fixture = FoldersAndSearchTdFixture()
        val gateway = TdGateway("fixture-search", fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }
                    gateway.verifiedDocumentOwner.first { it == 99L }

                    // Resilient chat search even if server side fails
                    fixture.failServerChatSearch = true
                    val localOnly = gateway.searchGlobalChats("alpha", limit = 20).getOrThrow()
                    assertEquals(listOf(101L), localOnly.items.map { it.id })

                    fixture.failServerChatSearch = false
                    val merged = gateway.searchGlobalChats("alpha", limit = 20).getOrThrow()
                    assertEquals(listOf(101L, 102L), merged.items.map { it.id })

                    // Public search normalizes link
                    val publicPage = gateway.searchGlobalPublicChats("https://t.me/NewsChannel").getOrThrow()
                    assertEquals(listOf(201L), publicPage.items.map { it.id })
                    assertTrue(publicPage.items.single().isPublic)
                    val pubReq = fixture.requests.last { it["@type"]?.jsonPrimitive?.content == "searchPublicChats" }
                    assertEquals("NewsChannel", pubReq.getValue("query").jsonPrimitive.content)

                    // Message search with filters & secret chat exclusion & offset pagination
                    val filter = GlobalSearchFilter(
                        kind = GlobalSearchMediaKind.Files,
                        chatType = GlobalSearchChatType.Group,
                        period = GlobalSearchPeriod.Week,
                    )
                    val page1 = gateway.searchGlobalMessages("hello", offset = "", filter = filter, limit = 20).getOrThrow()
                    assertEquals(listOf(501L), page1.messages.map { it.messageId })
                    assertFalse(page1.chats.containsKey(999L))
                    assertEquals("Alice Smith", page1.messages.single().senderName)
                    assertEquals("page_2", page1.nextOffset)

                    val msgReq = fixture.requests.last { it["@type"]?.jsonPrimitive?.content == "searchMessages" }
                    assertEquals("searchMessagesFilterDocument", msgReq.getValue("filter").jsonObject.getValue("@type").jsonPrimitive.content)
                    assertEquals("searchMessagesChatTypeFilterGroup", msgReq.getValue("chat_type_filter").jsonObject.getValue("@type").jsonPrimitive.content)
                    assertTrue(msgReq.getValue("min_date").jsonPrimitive.int > 0)

                    val page2 = gateway.searchGlobalMessages("hello", offset = page1.nextOffset, filter = filter, limit = 20).getOrThrow()
                    assertEquals(listOf(503L), page2.messages.map { it.messageId })
                    assertEquals("", page2.nextOffset)
                }
            }
        } finally {
            gateway.shutdown()
        }
    }
}
