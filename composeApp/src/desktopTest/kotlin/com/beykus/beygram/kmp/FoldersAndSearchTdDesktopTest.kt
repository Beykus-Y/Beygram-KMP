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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import java.util.concurrent.CopyOnWriteArrayList

private class FoldersAndSearchTdFixture : TdLib {
    val requests = CopyOnWriteArrayList<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    var failServerChatSearch = false
    var incrementalFolder = false
    private var loadedFixtureCount = 0
    @Volatile var freezeChatId: Long? = null
    val delayedReply = CompletableDeferred<String>()
    suspend fun releaseDelayedReply() { events.send(delayedReply.await()) }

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

    private fun chatJson(id: Long, title: String, isSecret: Boolean = false, folderId: Int? = null,
        protected: Boolean = false): JsonObject =
        buildJsonObject {
            put("@type", "chat")
            put("id", id)
            put("title", title)
            put("has_protected_content", protected)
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

    private fun messageJson(id:Long, chat:Long, body:String, sender:Long = 7L,
        saved:Boolean = true, ephemeral:Boolean = false) = buildJsonObject {
        put("@type","message")
        put("id",id)
        put("chat_id",chat)
        put("date",1_700_000_000)
        put("can_be_saved",saved)
        if (ephemeral) put("self_destruct_type", buildJsonObject {
            put("@type", "messageSelfDestructTypeTimer"); put("self_destruct_time", 5)
        })
        put("sender_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",sender) })
        put("receiver_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",8L) })
        put("content",buildJsonObject {
            put("@type","messageText")
            put("text",buildJsonObject { put("@type","formattedText"); put("text",body) })
        })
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
                    if (incrementalFolder && loadedFixtureCount < 3) {
                        // Native is allowed to deliver fewer than the requested page size.
                        loadedFixtureCount += 1
                        put("@type", "ok")
                    } else {
                        put("@type", "error")
                        put("code", 404)
                        put("message", "No more chats")
                    }
                }
                "getChats" -> {
                    val listType = json["chat_list"]?.jsonObject?.get("@type")?.jsonPrimitive?.content
                    put("@type", "chats")
                    put("total_count", 2)
                    put(
                        "chat_ids",
                        buildJsonArray {
                            if (listType == "chatListFolder") {
                                val max = json.getValue("limit").jsonPrimitive.int
                                val ids = if (incrementalFolder) (101L..103L).take(loadedFixtureCount)
                                    else listOf(101L,102L)
                                ids.take(max).forEach { add(JsonPrimitive(it)) }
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
                        103L -> chatJson(103L, "Older Work", folderId = 10)
                        201L -> chatJson(201L, "Public News")
                        993L -> chatJson(993L, "Protected fixture", protected = true)
                        998L -> buildJsonObject { put("@type", "error"); put("code", 404); put("message", "No chat") }
                        999L -> chatJson(999L, "Secret Whisper", isSecret = true)
                        else -> chatJson(id, "Chat $id")
                    }
                    obj.forEach { (k, v) -> put(k, v) }
                }
                "getUser" -> {
                    put("@type", "user")
                    put("id", json.getValue("user_id").jsonPrimitive.content.toLong())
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
                                add(messageJson(501,101,"Hello global match"))
                                add(messageJson(502,999,"Secret must be hidden",sender=97))
                                add(messageJson(504,998,"Unknown chat must be hidden",sender=98))
                                add(messageJson(505,993,"Protected chat preview must be hidden",sender=93))
                                add(messageJson(506,101,"Restricted message preview must be hidden",sender=96,saved=false))
                                add(messageJson(507,101,"Ephemeral preview must be hidden",sender=95,ephemeral=true))
                            } else {
                                add(messageJson(503,102,"Page two hit"))
                            }
                        }
                    )
                }
                else -> put("@type", "ok")
            }
        }
        if (kind == "getChat" && json["chat_id"]?.jsonPrimitive?.content?.toLongOrNull() == freezeChatId &&
            freezeChatId != null) {
            freezeChatId = null
            delayedReply.complete(answer.toString())
        } else {
            events.trySend(answer.toString())
        }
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
                    )

                    fixture.emitFolderUnread(10, 4)
                    val updated = gateway.chatFolders.first { it.folders.first().unreadChats == 4 }
                    assertEquals(4, updated.folders.first().unreadChats)

                    gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                    assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                    val folderItems = gateway.activeChats.value
                    assertEquals(listOf(102L, 101L), folderItems.map { it.id })
                    assertTrue(folderItems.first().isPinned)

                    // Deleting the active folder must fall back to Main
                    fixture.emitFolders(listOf(20 to "News"), mainPos = 0)
                    gateway.chatFolders.first { it.folders.size == 1 }
                    assertEquals(ChatListFilterTarget.Main, gateway.activeChatList.value)

                    // Auth loss clears folder state
                    fixture.emitAuth("authorizationStateClosing")
                    gateway.chatFolders.first { !it.initialized && it.folders.isEmpty() }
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
                    assertEquals(setOf(101L), page1.chats.keys)
                    assertTrue(fixture.requests.none { request ->
                        request["@type"]?.jsonPrimitive?.content == "getUser" &&
                            request["user_id"]?.jsonPrimitive?.content in setOf("93","95","96","97","98")
                    })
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

    @Test
    fun shortNativeFolderPageAdvancesWithCumulativeLookupAnd404Terminates(): Unit = runBlocking {
        val fixture = FoldersAndSearchTdFixture().also { it.incrementalFolder = true }
        val gateway = TdGateway("fixture-folder-pages", fixture)
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                fixture.emitFolders(listOf(10 to "Work"), mainPos = 0)
                gateway.chatFolders.first { it.initialized }
                assertTrue(fixture.requests.none { it["@type"]?.jsonPrimitive?.content == "loadChats" })
                gateway.loadMoreFolderChats(10, limit = 2).getOrThrow()
                assertEquals(listOf(101L), gateway.folderChats.value[10]!!.map { it.id })
                assertTrue(gateway.folderLoadStates.value[10]!!.hasMore)
                gateway.loadMoreFolderChats(10, limit = 2).getOrThrow()
                assertEquals(listOf(102L,101L), gateway.folderChats.value[10]!!.map { it.id })
                gateway.loadMoreFolderChats(10, limit = 2).getOrThrow()
                assertEquals(listOf(102L,103L,101L), gateway.folderChats.value[10]!!.map { it.id })
                gateway.loadMoreFolderChats(10, limit = 2).getOrThrow()
                assertFalse(gateway.folderLoadStates.value[10]!!.hasMore)
                assertEquals(listOf(2,3,4,5), fixture.requests.filter {
                    it["@type"]?.jsonPrimitive?.content == "getChats"
                }.map { it.getValue("limit").jsonPrimitive.int })
            }
        } finally { gateway.shutdown() }
    }

    @Test
    fun lateFolderOrSearchRequestCannotPopulateNextAccount(): Unit = runBlocking {
        suspend fun exercise(search: Boolean) {
            val fixture = FoldersAndSearchTdFixture()
            val gateway = TdGateway("fixture-retired-scope", fixture)
            try {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }
                    fixture.emitFolders(listOf(10 to "Old account"), mainPos = 0)
                    gateway.chatFolders.first { it.initialized }
                    fixture.freezeChatId = 101L
                    val pending = async {
                        if (search) gateway.searchGlobalMessages("old query").getOrThrow()
                        else gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                    }
                    fixture.delayedReply.await()
                    fixture.emitAuth("authorizationStateClosing")
                    gateway.chatFolders.first { !it.initialized }
                    pending.join()
                    assertTrue(pending.isCancelled)
                    fixture.emitAuth("authorizationStateReady")
                    gateway.login.first { it == LoginStep.Ready }
                    fixture.emitFolders(listOf(10 to "Next account"), mainPos = 0)
                    gateway.chatFolders.first { it.folders.singleOrNull()?.title == "Next account" }
                    fixture.releaseDelayedReply()
                    assertTrue(gateway.activeChats.value.isEmpty())
                    assertTrue(gateway.folderChats.value[10].orEmpty().isEmpty())
                }
            } finally { gateway.shutdown() }
        }
        exercise(search = false)
        exercise(search = true)
    }

}
