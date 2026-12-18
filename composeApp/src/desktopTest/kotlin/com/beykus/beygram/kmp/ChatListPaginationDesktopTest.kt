package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatListFilterTarget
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
import kotlinx.serialization.json.JsonNull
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

private data class FixtureChat(
    val id: Long,
    val title: String,
    var mainOrder: Long,
    var mainPinned: Boolean,
    val folderOrders: MutableMap<Int, Pair<Long, Boolean>> = mutableMapOf(),
    var lastMessage: JsonObject? = null,
)

private class ChatListPaginationFixture(
    private val total: Int = 4,
) : TdLib {
    val requests = mutableListOf<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    private val chats = linkedMapOf<Long, FixtureChat>()
    private val loaded = mutableMapOf<String, MutableSet<Long>>()

    init {
        for (i in 1..total) {
            val id = i.toLong()
            chats[id] = FixtureChat(
                id = id,
                title = "Chat $id",
                mainOrder = (total - i + 1) * 100L,
                mainPinned = false,
            )
        }
    }

    fun configureChat(id: Long, mainOrder: Long? = null, mainPinned: Boolean? = null, folder: Int? = null, folderOrder: Long? = null, folderPinned: Boolean? = null) {
        val chat = chats.getValue(id)
        if (mainOrder != null) chat.mainOrder = mainOrder
        if (mainPinned != null) chat.mainPinned = mainPinned
        if (folder != null && folderOrder != null) {
            chat.folderOrders[folder] = folderOrder to (folderPinned == true)
        }
    }

    private fun listKey(json: JsonObject): Pair<String, Int?> {
        val list = json["chat_list"]?.jsonObject ?: return "main" to null
        return when (list["@type"]?.jsonPrimitive?.content) {
            "chatListFolder" -> "folder:${list.getValue("chat_folder_id").jsonPrimitive.int}" to list.getValue("chat_folder_id").jsonPrimitive.int
            else -> "main" to null
        }
    }

    private fun orderFor(chat: FixtureChat, folderId: Int?): Long = if (folderId == null) chat.mainOrder else chat.folderOrders[folderId]?.first ?: 0L
    private fun pinnedFor(chat: FixtureChat, folderId: Int?): Boolean = if (folderId == null) chat.mainPinned else chat.folderOrders[folderId]?.second == true

    private fun sortedIds(folderId: Int?): List<Long> = chats.values
        .filter { orderFor(it, folderId) > 0L }
        .sortedWith(compareByDescending<FixtureChat> { pinnedFor(it, folderId) }.thenByDescending { orderFor(it, folderId) }.thenByDescending { it.id })
        .map { it.id }

    private fun chatJson(chat: FixtureChat): JsonObject = buildJsonObject {
        put("@type", "chat")
        put("id", chat.id)
        put("title", chat.title)
        put("type", buildJsonObject { put("@type", "chatTypePrivate"); put("user_id", chat.id) })
        put("positions", buildJsonArray {
            if (chat.mainOrder > 0L || chat.mainPinned) {
                add(buildJsonObject {
                    put("@type", "chatPosition")
                    put("list", buildJsonObject { put("@type", "chatListMain") })
                    put("order", chat.mainOrder)
                    put("is_pinned", chat.mainPinned)
                })
            }
            for ((folderId, pos) in chat.folderOrders) {
                add(buildJsonObject {
                    put("@type", "chatPosition")
                    put("list", buildJsonObject { put("@type", "chatListFolder"); put("chat_folder_id", folderId) })
                    put("order", pos.first)
                    put("is_pinned", pos.second)
                })
            }
        })
        chat.lastMessage?.let { put("last_message", it) }
        for ((key, type) in listOf(
            "permissions" to "chatPermissions",
            "notification_settings" to "chatNotificationSettings",
            "available_reactions" to "chatAvailableReactionsAll",
            "video_chat" to "videoChat",
        )) put(key, buildJsonObject { put("@type", type) })
    }

    fun emitAuth(type: String) {
        events.trySend("""{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}""")
    }

    fun emitFolders(ids: List<Pair<Int, String>>) {
        val event = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatFolders")
            put("main_chat_list_position", 0)
            put("are_tags_enabled", false)
            put("chat_folders", buildJsonArray {
                ids.forEach { (id, title) ->
                    add(buildJsonObject {
                        put("@type", "chatFolderInfo")
                        put("id", id)
                        put("name", buildJsonObject {
                            put("@type", "chatFolderName")
                            put("text", buildJsonObject { put("@type", "formattedText"); put("text", title) })
                            put("animate_custom_emoji", false)
                        })
                        put("icon", buildJsonObject { put("@type", "chatFolderIcon"); put("name", "Custom") })
                        put("color_id", 1)
                        put("is_shareable", false)
                        put("has_my_invite_links", false)
                    })
                }
            })
        }
        events.trySend(event.toString())
    }

    fun emitChatPosition(chatId: Long, order: Long, pinned: Boolean = false, folderId: Int? = null) {
        val chat = chats.getValue(chatId)
        if (folderId == null) {
            chat.mainOrder = order
            chat.mainPinned = pinned
        } else {
            if (order <= 0L) chat.folderOrders.remove(folderId) else chat.folderOrders[folderId] = order to pinned
        }
        val event = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatPosition")
            put("chat_id", chatId)
            put("position", buildJsonObject {
                put("@type", "chatPosition")
                put("list", if (folderId == null) buildJsonObject { put("@type", "chatListMain") }
                    else buildJsonObject { put("@type", "chatListFolder"); put("chat_folder_id", folderId) })
                put("order", order)
                put("is_pinned", pinned)
            })
        }
        events.trySend(event.toString())
    }

    fun emitLastMessage(chatId: Long, content: JsonObject) {
        val chat = chats.getValue(chatId)
        val message = buildJsonObject {
            put("@type", "message")
            put("id", 900L + chatId)
            put("chat_id", chatId)
            put("is_outgoing", false)
            put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 5L) })
            put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) })
            put("content", content)
        }
        chat.lastMessage = message
        val event = buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatLastMessage")
            put("chat_id", chatId)
            put("last_message", message)
            put("positions", buildJsonArray {
                if (chat.mainOrder > 0L || chat.mainPinned) add(buildJsonObject {
                    put("@type", "chatPosition")
                    put("list", buildJsonObject { put("@type", "chatListMain") })
                    put("order", chat.mainOrder)
                    put("is_pinned", chat.mainPinned)
                })
                for ((folderId, pos) in chat.folderOrders) add(buildJsonObject {
                    put("@type", "chatPosition")
                    put("list", buildJsonObject { put("@type", "chatListFolder"); put("chat_folder_id", folderId) })
                    put("order", pos.first)
                    put("is_pinned", pos.second)
                })
            })
        }
        events.trySend(event.toString())
    }

    override fun createClientId() = 1

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> { put("@type", "optionValueString"); put("value", "1.8.71") }
                "loadChats" -> {
                    val (key, folderId) = listKey(json)
                    val limit = json["limit"]?.jsonPrimitive?.int ?: 50
                    val loadedSet = loaded.getOrPut(key) { mutableSetOf() }
                    val candidates = sortedIds(folderId).filterNot { it in loadedSet }.take(limit)
                    if (candidates.isEmpty()) {
                        put("@type", "error"); put("code", 404); put("message", "No more chats")
                    } else {
                        loadedSet += candidates
                        put("@type", "ok")
                    }
                }
                "getChats" -> {
                    val (key, folderId) = listKey(json)
                    val limit = json["limit"]?.jsonPrimitive?.int ?: 50
                    val loadedSet = loaded.getOrPut(key) { mutableSetOf() }
                    val ids = sortedIds(folderId).filter { it in loadedSet }.take(limit)
                    put("@type", "chats")
                    put("total_count", ids.size)
                    put("chat_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
                }
                "getChat" -> {
                    val id = json.getValue("chat_id").jsonPrimitive.content.toLong()
                    chatJson(chats.getValue(id)).forEach { (k, v) -> put(k, v) }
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

class ChatListPaginationDesktopTest {
    private fun content(kind: String, caption: String = ""): JsonObject = buildJsonObject {
        put("@type", kind)
        when (kind) {
            "messagePhoto" -> put("photo", buildJsonObject { put("@type", "photo"); put("sizes", buildJsonArray { }) })
            "messageVideo" -> put("video", buildJsonObject { put("@type", "video") })
            "messageVideoNote" -> put("video_note", buildJsonObject { put("@type", "videoNote") })
            "messageVoiceNote" -> put("voice_note", buildJsonObject { put("@type", "voiceNote") })
            "messageSticker" -> put("sticker", buildJsonObject { put("@type", "sticker") })
            "messageDocument" -> put("document", buildJsonObject { put("@type", "document") })
            "messageText" -> put("text", buildJsonObject { put("@type", "formattedText"); put("text", caption) })
        }
        if (kind != "messageText" && kind != "messageVideoNote" && kind != "messageSticker") {
            put("caption", buildJsonObject { put("@type", "formattedText"); put("text", caption) })
        }
    }

    @Test
    fun loadChatsPagesIncrementallyAndKeepsPinnedOrderInMainAndFolders(): Unit = runBlocking {
        val fixture = ChatListPaginationFixture(total = 4)
        fixture.configureChat(1, folder = 10, folderOrder = 50, folderPinned = false)
        fixture.configureChat(2, folder = 10, folderOrder = 90, folderPinned = true)
        fixture.configureChat(3, folder = 10, folderOrder = 70, folderPinned = false)
        val gateway = TdGateway("fixture-pagination", fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(15_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }
                    // First LoadChats page loads two of four chats; the rest are still on the server.
                    assertEquals(listOf(1L, 2L), gateway.chatsInList(ChatListFilterTarget.Main, limit = 2).map { it.id })
                    assertEquals(listOf(1L, 2L), gateway.activeChats.value.map { it.id })
                    assertTrue(gateway.mainLoadState.value.loadedOnce)
                    assertTrue(gateway.mainLoadState.value.hasMore)

                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertEquals(listOf(1L, 2L, 3L, 4L), gateway.activeChats.value.map { it.id })

                    // Pinned chats stay on top in All, and order updates re-sort without reloading.
                    fixture.emitChatPosition(chatId = 4, order = 900, pinned = true)
                    gateway.activeChats.first { it.firstOrNull()?.id == 4L }
                    fixture.emitChatPosition(chatId = 4, order = 50, pinned = false)
                    gateway.activeChats.first { it.firstOrNull()?.id == 1L }
                    assertEquals(listOf(1L, 2L, 3L, 4L), gateway.activeChats.value.map { it.id })

                    // A final LoadChats step reports 404 -> hasMore=false, list stays stable.
                    gateway.loadMoreMainChats(2).getOrThrow()
                    assertFalse(gateway.mainLoadState.value.hasMore)
                    assertEquals(listOf(1L, 2L, 3L, 4L), gateway.activeChats.value.map { it.id })
                    val loadRequests = fixture.requests.filter { it["@type"]?.jsonPrimitive?.content == "loadChats" }
                    assertTrue(loadRequests.size >= 3)
                    assertTrue(loadRequests.all { it["chat_list"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "chatListMain" })

                    // Folders use their own per-list order and pinned flag.
                    fixture.emitFolders(listOf(10 to "Work"))
                    gateway.chatFolders.first { it.initialized && it.folders.any { f -> f.id == 10 } }
                    gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                    val folder = gateway.activeChats.value
                    // Folder position 90 for chat 2 is pinned, then chat 3 (70), then chat 1 (50).
                    assertEquals(listOf(2L, 3L, 1L), folder.map { it.id })
                    assertTrue(folder.first().isPinned)
                    assertFalse(folder[1].isPinned)
                    fixture.emitChatPosition(chatId = 1, order = 120, pinned = true, folderId = 10)
                    gateway.activeChats.first { it.firstOrNull()?.id == 1L }
                    assertTrue(gateway.activeChats.value.first().isPinned)
                }
            }
        } finally {
            gateway.shutdown()
        }
    }

    @Test
    fun lastMessagePreviewNamesMediaKindsInsteadOfBareMediaPlaceholder() {
        val json = Json {
            classDiscriminator = "@type"
            ignoreUnknownKeys = true
            explicitNulls = false
            coerceInputValues = true
        }
        val file = """{"@type":"file","id":1,"size":0,"expected_size":0,"local":{"@type":"localFile","path":"","can_be_downloaded":false,"can_be_deleted":false,"is_downloading_active":false,"is_downloading_completed":false,"download_offset":0,"downloaded_prefix_size":0,"downloaded_size":0},"remote":{"@type":"remoteFile","id":"","unique_id":"","is_uploading_active":false,"is_uploading_completed":false,"uploaded_size":0}}"""
        val video = """{"@type":"video","duration":10,"width":10,"height":10,"file_name":"v.mp4","mime_type":"video/mp4","has_stickers":false,"supports_streaming":true,"video":$file}"""
        val voiceNote = """{"@type":"voiceNote","duration":5,"waveform":"","mime_type":"audio/ogg","voice":$file}"""
        val videoNote = """{"@type":"videoNote","duration":5,"waveform":"","length":10,"video":$file}"""
        val sticker = """{"@type":"sticker","id":1,"set_id":0,"width":10,"height":10,"emoji":"😀","format":{"@type":"stickerFormatWebp"},"full_type":{"@type":"stickerFullTypeRegular"},"sticker":$file}"""
        val document = """{"@type":"document","file_name":"a.bin","mime_type":"application/octet-stream","document":$file}"""
        val expected = listOf(
            """{"@type":"messagePhoto","photo":{"@type":"photo","sizes":[]},"caption":{"@type":"formattedText","text":""}}""" to "Фото",
            """{"@type":"messageVideo","video":$video,"caption":{"@type":"formattedText","text":""}}""" to "Видео",
            """{"@type":"messageVideoNote","video_note":$videoNote}""" to "Кружочек",
            """{"@type":"messageVoiceNote","voice_note":$voiceNote,"caption":{"@type":"formattedText","text":""}}""" to "Голосовое",
            """{"@type":"messageSticker","sticker":$sticker}""" to "Стикер",
            """{"@type":"messageDocument","document":$document,"caption":{"@type":"formattedText","text":""}}""" to "Файл",
        )
        for ((raw, label) in expected) {
            val body = json.decodeFromString(io.xbot.tdlib.api.MessageContent.serializer(), raw)
            assertEquals(label, body.previewText())
            assertTrue(body.previewText() != "[Media]")
        }
        val captioned = json.decodeFromString(
            io.xbot.tdlib.api.MessageContent.serializer(),
            """{"@type":"messagePhoto","photo":{"@type":"photo","sizes":[]},"caption":{"@type":"formattedText","text":"My caption"}}""",
        )
        assertEquals("My caption", captioned.previewText())
        val text = json.decodeFromString(
            io.xbot.tdlib.api.MessageContent.serializer(),
            """{"@type":"messageText","text":{"@type":"formattedText","text":"Plain text"}}""",
        )
        assertEquals("Plain text", text.previewText())
    }
}
