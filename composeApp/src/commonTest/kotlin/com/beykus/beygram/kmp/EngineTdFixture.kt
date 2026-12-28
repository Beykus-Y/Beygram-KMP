package com.beykus.beygram.kmp

import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.time.Duration

internal fun tdFileJson(
    id: Int,
    size: Int = 100,
    downloaded: Int = 0,
    active: Boolean = false,
    complete: Boolean = false,
    path: String = "",
): JsonObject = buildJsonObject {
    put("@type", "file")
    put("id", id)
    put("size", size)
    put("expected_size", size)
    put("local", buildJsonObject {
        put("@type", "localFile")
        put("path", path)
        put("can_be_downloaded", true)
        put("can_be_deleted", false)
        put("is_downloading_active", active)
        put("is_downloading_completed", complete)
        put("download_offset", 0)
        put("downloaded_prefix_size", downloaded)
        put("downloaded_size", downloaded)
    })
    put("remote", buildJsonObject {
        put("@type", "remoteFile")
        put("id", "remote-$id")
        put("unique_id", "unique-$id")
        put("is_uploading_active", false)
        put("is_uploading_completed", true)
        put("uploaded_size", size)
    })
}

internal fun tdFormattedText(text: String = ""): JsonObject = buildJsonObject {
    put("@type", "formattedText")
    put("text", text)
}

internal fun tdMessageBase(id: Long, chatId: Long, content: JsonObject, outgoing: Boolean = false): JsonObject = buildJsonObject {
    put("@type", "message")
    put("id", id)
    put("chat_id", chatId)
    put("is_outgoing", outgoing)
    put("date", 1_700_000_000)
    put("can_be_saved", true)
    put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 5L) })
    put("content", content)
}

internal fun tdTextContent(text: String): JsonObject = buildJsonObject {
    put("@type", "messageText")
    put("text", tdFormattedText(text))
}

internal fun tdVoiceMessageJson(id: Long, chatId: Long, fileId: Int = 27, size: Int = 100): JsonObject = tdMessageBase(
    id, chatId, buildJsonObject {
        put("@type", "messageVoiceNote")
        put("voice_note", buildJsonObject {
            put("@type", "voiceNote")
            put("duration", 5)
            put("waveform", "")
            put("mime_type", "audio/ogg")
            put("voice", tdFileJson(fileId, size = size, path = "voice-fixture.ogg"))
        })
        put("caption", tdFormattedText(""))
    },
)

internal fun tdPhotoMessageJson(id: Long, chatId: Long, fileId: Int = 27, size: Int = 100): JsonObject = tdMessageBase(
    id, chatId, buildJsonObject {
        put("@type", "messagePhoto")
        put("photo", buildJsonObject {
            put("@type", "photo")
            put("sizes", buildJsonArray {
                add(buildJsonObject {
                    put("@type", "photoSize")
                    put("type", "m")
                    put("width", 120)
                    put("height", 80)
                    put("photo", tdFileJson(fileId, size = size, path = "photo-fixture.jpg"))
                })
            })
        })
        put("caption", tdFormattedText("Photo caption"))
    },
)

/**
 * Configurable scripted TdLib used by gateway integration tests. Unlike the minimal protocol fixtures it supports
 * multiple client ids (client recreation after AuthorizationStateClosed), deferred GetChat/CancelDownloadFile
 * responses, deferred online failures and connection/auth update injection.
 */
internal class EngineTdFixture(
    var autoReadyOnStart: Boolean = false,
) : TdLib {
    data class Pending(val clientId: Int, val extra: JsonElement?, val request: JsonObject)

    private var nextClientId = 0
    private val requestLog = MutableStateFlow<List<JsonObject>>(emptyList())
    val requests: List<JsonObject> get() = requestLog.value
    private val events = Channel<String>(Channel.UNLIMITED)
    @Volatile var currentClientId = 0
    @Volatile var closeChannelOnClose = false
    @Volatile var selfUserId = 99L
    @Volatile var selfFirstName = "Self"
    @Volatile var selfLastName = "User"
    @Volatile var rejectNextSetName = false
    @Volatile var selfBio: String? = null // opt-in to a real full-info receipt
    @Volatile var omitSelfBioField = false
    @Volatile var bioLengthMax: Long? = null
    @Volatile var rejectNextSetBio = false
    @Volatile var deferNextSelfBio = false
    @Volatile var deferredSelfBio: Pair<Pending, JsonObject>? = null
    @Volatile var deferNextGetMe = false
    @Volatile var deferredGetMe: Pair<Pending, JsonObject>? = null
    @Volatile var selfAvatarFileId = 300
    @Volatile var failNextOnlineOptions = 0
    private val successfulOnlineOptions = MutableStateFlow<List<Boolean>>(emptyList())
    val onlineOptions: List<Boolean> get() = successfulOnlineOptions.value
    private val attemptedOnlineOptions = MutableStateFlow<List<Boolean>>(emptyList())
    val onlineAttempts: List<Boolean> get() = attemptedOnlineOptions.value
    @Volatile var deferNextOnlineOption = false
    val chatIds = mutableListOf<Long>()
    // Archive-only fixtures use immutable snapshots; existing tests' Main list is unchanged.
    val archivedChatIds = MutableStateFlow<List<Long>>(emptyList())
    val restoredArchiveChatIds = MutableStateFlow<List<Long>>(emptyList())
    val archiveFolderPositions = mutableMapOf<Long, Map<Int, Long>>()
    // Opt-in actual GetChatFolder/EditChatFolder boundary for rename tests.
    val renameFolders = MutableStateFlow<Map<Int, JsonObject>>(emptyMap())
    @Volatile var applyFolderRename = true
    @Volatile var emitFolderRenameUpdate = false
    @Volatile var deferNextGetFolder = false
    @Volatile var deferredGetFolder: Pair<Pending, JsonObject>? = null
    @Volatile var autoArchiveMoveOnRequest = false
    @Volatile var rejectArchiveMove = false
    @Volatile var archiveNoMore = false
    val chatPinPositions = MutableStateFlow<Map<Pair<Long, Int?>, Pair<Long, Boolean>>>(emptyMap())
    @Volatile var autoChatPinOnRequest = false
    @Volatile var rejectChatPin = false
    val chatMarkedUnread = MutableStateFlow<Set<Long>>(emptySet())
    @Volatile var autoMarkUnreadOnRequest = false
    @Volatile var rejectMarkUnread = false
    @Volatile var emitMarkUnreadUpdate = true
    @Volatile var deferMarkUnreadReadback = false
    val contactIds = mutableListOf<Long>()
    val contactUsers = mutableMapOf<Long, Triple<String, String, String>>()
    // Opt-in bot metadata only; existing contact/profile fixtures are unchanged.
    val botUsers = MutableStateFlow<Set<Long>>(emptySet())
    val botFullInfo = MutableStateFlow<Map<Long, JsonObject>>(emptyMap())
    @Volatile var deferBotFullInfoId: Long? = null
    @Volatile var failNextBotFullInfoCode: Int? = null
    @Volatile var pendingBotFullInfo: Pair<Pending, JsonObject>? = null
    val searchContactIds = mutableListOf<Long>()
    @Volatile var importContactUserId = 0L
    @Volatile var deferNextContacts = false
    @Volatile var deferredContacts: Pair<Pending, JsonObject>? = null
    val failGetChatIds = mutableSetOf<Long>()
    val chatTitles = mutableMapOf<Long, String>()
    // Optional dense chat-list fixtures; unrelated tests keep their old native rows.
    val chatLastMessages = mutableMapOf<Long, JsonObject>()
    val chatUnreadCounts = mutableMapOf<Long, Int>()
    val draftMessages = MutableStateFlow<Map<Long, JsonObject>>(emptyMap())
    @Volatile var deferNextDraftWrite = false
    @Volatile var pendingDraftWrite: Pending? = null
    @Volatile var failNextDraftWrite = false
    @Volatile var deferNextDraftSend = false
    @Volatile var pendingDraftSend: Pending? = null
    @Volatile var nextDraftSendResponse: JsonObject? = null
    @Volatile var nextAttachmentSendResponse: JsonObject? = null
    val chatProtected = mutableSetOf<Long>()
    val chatSecret = mutableSetOf<Long>()
    val chatAutoDelete = mutableMapOf<Long, Int>()
    val chatHistories = mutableMapOf<Long, MutableList<JsonObject>>()
    data class MusicSearchFixturePage(val messages: List<JsonObject>, val nextOffset: String = "")
    val musicSearchPages = mutableMapOf<Pair<String, String>, MusicSearchFixturePage>()
    data class ReactionPageKey(val chat: Long, val message: Long, val filter: String, val offset: String)
    data class ReactionFixturePage(val rows: List<JsonObject>, val nextOffset: String = "")
    val reactionParticipantPages = MutableStateFlow<Map<ReactionPageKey, ReactionFixturePage>>(emptyMap())
    @Volatile var deferNextReactionParticipants = false
    @Volatile var deferredReactionParticipants: Pair<Pending, JsonObject>? = null
    data class CallSearchFixturePage(val messages: List<JsonObject>, val nextOffset: String = "")
    val callSearchPages = MutableStateFlow<Map<String, CallSearchFixturePage>>(emptyMap())
    @Volatile var failNextCallSearch = false
    @Volatile var deferNextCallSearch = false
    @Volatile var deferredCallSearch: Pair<Pending, JsonObject>? = null
    data class ChatSearchFixturePage(val messages: List<JsonObject>, val nextId: Long, val total: Int = messages.size)
    val chatSearchPages = mutableMapOf<Triple<Long, String, Long>, ChatSearchFixturePage>()
    @Volatile var deferNextChatSearch = false
    @Volatile var deferredChatSearch: Pair<Pending, JsonObject>? = null
    @Volatile var deferNextContextHistory = false
    @Volatile var deferredContextHistory: Pair<Pending, JsonObject>? = null
    data class PinnedFixturePage(val rows: List<JsonObject>, val nextId: Long)
    val pinnedFixturePages = MutableStateFlow<Map<Triple<Long, String, Long>, PinnedFixturePage>>(emptyMap())
    val pinnedContextPages = MutableStateFlow<Map<Pair<Long, Long>, List<JsonObject>>>(emptyMap())
    val pinPermissions = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())
    @Volatile var deferNextPinProperties = false
    @Volatile var deferredPinProperties: Pair<Pending, JsonObject>? = null
    @Volatile var deferNextPinnedContext = false
    @Volatile var deferredPinnedContext: Pair<Pending, JsonObject>? = null
    @Volatile var deferNextGetMessage = false
    @Volatile var deferredGetMessage: Pair<Pending,JsonObject>? = null
    @Volatile var deferNextMusicDownload = false
    @Volatile var deferredMusicDownload: Pair<Pending,JsonObject>? = null
    private val completeMusicFiles = MutableStateFlow<Map<Int,JsonObject>>(emptyMap())
    @Volatile var deferGlobalSearchUserId: Long? = null
    @Volatile var deferredGlobalSearchUser: Pair<Pending, JsonObject>? = null
    val deferredGetChatIds = mutableSetOf<Long>()
    val deferredGetChats = mutableMapOf<Long, Pending>()
    val downloadRequests = mutableListOf<JsonObject>()
    val cancelRequests = mutableListOf<JsonObject>()
    @Volatile var deferCancel = false
    val cancelStarted = CompletableDeferred<Unit>()
    val pendingCancels = mutableListOf<Pending>()
    @Volatile var rejectLogOut = false
    @Volatile var deferLogOut = false
    @Volatile var deferredLogOut: Pending? = null
    @Volatile var deferQr = false
    @Volatile var deferredQr: Pending? = null
    @Volatile var deferClose = false
    @Volatile var deferredClose: Pending? = null
    @Volatile var restoreReadyOnConfigure = false
    @Volatile var restoreQrOnConfigure = false
    val openContentRequests = mutableListOf<JsonObject>()
    val logOutRequests = mutableListOf<JsonObject>()
    val closeRequests = mutableListOf<JsonObject>()
    val muteRequests = mutableListOf<JsonObject>()
    val fixtureChatNotificationSettings = MutableStateFlow<Map<Long, JsonObject>>(emptyMap())
    val fixtureScopeNotificationSettings = MutableStateFlow<Map<String, JsonObject>>(emptyMap())
    val fixtureMuteChatTypes = MutableStateFlow<Map<Long, JsonObject>>(emptyMap())
    @Volatile var applyMuteOnRequest = false
    @Volatile var emitMuteOnRequest = false
    @Volatile var rejectMuteRequest = false
    @Volatile var deferNextMuteReadback = false
    @Volatile var deferMuteScope: String? = null
    @Volatile var deferredMuteScope: Pair<Pending, JsonObject>? = null

    fun setFixtureMuteSettings(chatId: Long, settings: JsonObject, emit: Boolean = true) {
        fixtureChatNotificationSettings.update { it + (chatId to settings) }
        if (emit) emitUpdate(buildJsonObject {
            put("@type", "updateChatNotificationSettings")
            put("chat_id", chatId)
            put("notification_settings", settings)
        })
    }

    fun setFixtureMuteScope(scope: String, muteFor: Int, emit: Boolean = true) {
        val settings = buildJsonObject {
            put("@type", "scopeNotificationSettings")
            put("mute_for", muteFor)
        }
        fixtureScopeNotificationSettings.update { it + (scope to settings) }
        if (emit) emitUpdate(buildJsonObject {
            put("@type", "updateScopeNotificationSettings")
            put("scope", buildJsonObject { put("@type", scope) })
            put("notification_settings", settings)
        })
    }

    fun answerDeferredMuteScope() {
        val (pending, body) = checkNotNull(deferredMuteScope)
        deferredMuteScope = null
        respond(pending.clientId, pending.extra, body)
    }

    fun requestsOf(type: String): List<JsonObject> =
        requests.filter { it["@type"]?.jsonPrimitive?.content == type }

    suspend fun awaitRequest(
        type: String,
        predicate: (JsonObject) -> Boolean = { true },
        timeoutMs: Long = 4_000,
    ): JsonObject = kotlinx.coroutines.withTimeout(timeoutMs) {
        while (true) {
            requestsOf(type).firstOrNull(predicate)?.let { return@withTimeout it }
            kotlinx.coroutines.delay(10)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    suspend fun awaitDeferredGetChat(chatId: Long, timeoutMs: Long = 4_000) {
        kotlinx.coroutines.withTimeout(timeoutMs) {
            while (chatId !in deferredGetChats) kotlinx.coroutines.delay(10)
        }
    }

    fun chatJson(id: Long): JsonObject = buildJsonObject {
        put("@type", "chat")
        put("id", id)
        put("title", chatTitles[id] ?: "Chat $id")
        chatLastMessages[id]?.let { put("last_message", it) }
        chatUnreadCounts[id]?.let { put("unread_count", it) }
        put("is_marked_as_unread", id in chatMarkedUnread.value)
        put("has_protected_content", id in chatProtected)
        put("message_auto_delete_time", chatAutoDelete[id] ?: 0)
        draftMessages.value[id]?.let { put("draft_message", it) }
        put("type", fixtureMuteChatTypes.value[id] ?: buildJsonObject {
            put("@type", if (id in chatSecret) "chatTypeSecret" else "chatTypePrivate")
            if (id in chatSecret) put("secret_chat_id", 11)
            put("user_id", id)
        })
        put("positions", buildJsonArray {
            if (id !in archivedChatIds.value) {
                val position = chatPinPositions.value[id to null]
                add(archivePositionJson("chatListMain", position?.first ?: 200L - id, pinned = position?.second == true))
            }
            if (id in archivedChatIds.value) add(archivePositionJson("chatListArchive", 1_000L + id))
            archiveFolderPositions[id].orEmpty().forEach { (folder, order) ->
                val position = chatPinPositions.value[id to folder]
                add(archivePositionJson("chatListFolder", position?.first ?: order, folder, position?.second == true))
            }
        })
        for ((key, type) in listOf(
            "permissions" to "chatPermissions",
            "notification_settings" to "chatNotificationSettings",
            "available_reactions" to "chatAvailableReactionsAll",
            "video_chat" to "videoChat",
        )) put(key, if (key == "notification_settings")
            fixtureChatNotificationSettings.value[id] ?: buildJsonObject { put("@type", type) }
            else buildJsonObject { put("@type", type) })
    }

    private fun archivePositionJson(type: String, order: Long, folder: Int? = null, pinned: Boolean = false): JsonObject = buildJsonObject {
        put("@type", "chatPosition")
        put("list", buildJsonObject {
            put("@type", type)
            if (folder != null) put("chat_folder_id", folder)
        })
        put("order", order)
        put("is_pinned", pinned)
    }

    fun setFixtureChatPinned(id: Long, folder: Int?, pinned: Boolean, emitPosition: Boolean = true) {
        val ordinaryOrder = if (folder == null) 200L - id else archiveFolderPositions.getValue(id).getValue(folder)
        val order = if (pinned) 10_000L + id else ordinaryOrder
        chatPinPositions.update { it + ((id to folder) to (order to pinned)) }
        if (emitPosition) emitUpdate(buildJsonObject {
            put("@type", "updateChatPosition")
            put("chat_id", id)
            put("position", archivePositionJson(if (folder == null) "chatListMain" else "chatListFolder",
                order, folder, pinned))
        })
    }

    fun setFixtureMarkedUnread(id: Long, marked: Boolean, emitMarker: Boolean = true) {
        chatMarkedUnread.update { if (marked) it + id else it - id }
        if (emitMarker) emitUpdate(buildJsonObject {
            put("@type", "updateChatIsMarkedAsUnread")
            put("chat_id", id)
            put("is_marked_as_unread", marked)
        })
    }

    /** Explicit TDLib server update after native AddChatToList acknowledgement. */
    fun moveArchivePosition(id: Long, archived: Boolean) {
        archivedChatIds.update { old -> if (archived) (old + id).distinct() else old - id }
        restoredArchiveChatIds.update { old -> if (archived) old - id else (old + id).distinct() }
        emitUpdate(buildJsonObject {
            put("@type", "updateChatPosition")
            put("chat_id", id)
            put("position", archivePositionJson("chatListMain", if (archived) 0L else 200L - id))
        })
        emitUpdate(buildJsonObject {
            put("@type", "updateChatPosition")
            put("chat_id", id)
            put("position", archivePositionJson("chatListArchive", if (archived) 1_000L + id else 0L))
        })
    }

    fun emitArchiveFixtureFolder(id: Int, title: String = "Fixture folder") =
        emitArchiveFixtureFolders(listOf(id to title))

    fun emitArchiveFixtureFolders(folders: List<Pair<Int, String>>) {
        emitUpdate(buildJsonObject {
            put("@type", "updateChatFolders")
            put("main_chat_list_position", 0)
            put("are_tags_enabled", false)
            put("chat_folders", buildJsonArray {
                folders.forEach { (id, title) -> add(buildJsonObject {
                    put("@type", "chatFolderInfo")
                    put("id", id)
                    put("name", buildJsonObject {
                        put("@type", "chatFolderName")
                        put("text", tdFormattedText(title))
                        put("animate_custom_emoji", false)
                    })
                    put("icon", buildJsonObject { put("@type", "chatFolderIcon"); put("name", "Custom") })
                    put("color_id", 1)
                    put("is_shareable", false)
                    put("has_my_invite_links", false)
                }) }
            })
        })
    }

    fun renameFolderInfo(id: Int, folder: JsonObject): JsonObject = buildJsonObject {
        put("@type", "chatFolderInfo")
        put("id", id)
        put("name", folder.getValue("name"))
        put("icon", folder.getValue("icon"))
        put("color_id", folder.getValue("color_id"))
        put("is_shareable", folder["is_shareable"] ?: JsonPrimitive(false))
        put("has_my_invite_links", false)
    }

    fun emitRenameFolders() {
        emitUpdate(buildJsonObject {
            put("@type", "updateChatFolders")
            put("main_chat_list_position", 0)
            put("are_tags_enabled", true)
            put("chat_folders", buildJsonArray {
                renameFolders.value.forEach { (id, folder) -> add(renameFolderInfo(id, folder)) }
            })
        })
    }

    fun answerDeferredGetFolder() {
        val (pending, body) = checkNotNull(deferredGetFolder)
        deferredGetFolder = null
        respond(pending.clientId, pending.extra, body)
    }

    private fun fixtureListIds(request: JsonObject): List<Long> {
        val list = request["chat_list"] as? JsonObject
        return when (list?.get("@type")?.jsonPrimitive?.content) {
            "chatListArchive" -> archivedChatIds.value
            "chatListFolder" -> {
                val folder = list?.get("chat_folder_id")?.jsonPrimitive?.int
                if (folder == null || archiveFolderPositions.isEmpty()) chatIds.toList()
                else archiveFolderPositions.filterValues { it.containsKey(folder) }.keys.toList()
            }
            else -> (chatIds + restoredArchiveChatIds.value).distinct() - archivedChatIds.value.toSet()
        }
    }

    private fun respond(clientId: Int, extra: JsonElement?, body: JsonObject) {
        val obj = buildJsonObject {
            put("@client_id", clientId)
            if (extra != null && extra !is JsonNull) put("@extra", extra)
            body.forEach { (key, value) -> put(key, value) }
        }
        events.trySend(obj.toString())
    }

    private fun ok() = buildJsonObject { put("@type", "ok") }

    private fun error(code: Int, message: String) = buildJsonObject {
        put("@type", "error")
        put("code", code)
        put("message", message)
    }

    private fun optionString(value: String) = buildJsonObject {
        put("@type", "optionValueString")
        put("value", value)
    }

    fun answerDeferredGetMe(fail: Boolean = false) {
        val (pending, user) = deferredGetMe ?: error("No deferred GetMe")
        deferredGetMe = null
        respond(pending.clientId, pending.extra, if (fail) error(500, "Identity unavailable") else user)
    }

    fun answerDeferredSelfBio() {
        val (pending,body) = checkNotNull(deferredSelfBio)
        deferredSelfBio = null
        respond(pending.clientId,pending.extra,body)
    }

    fun answerDeferredGetMessage() {
        val (pending,body) = checkNotNull(deferredGetMessage)
        deferredGetMessage = null
        respond(pending.clientId,pending.extra,body)
    }
    fun answerDeferredMusicDownload() {
        val (pending,body) = checkNotNull(deferredMusicDownload)
        deferredMusicDownload = null
        respond(pending.clientId,pending.extra,body)
    }
    fun answerOk(pending: Pending) = respond(pending.clientId, pending.extra, ok())

    fun answerDeferredCallSearch() {
        val (pending, page) = checkNotNull(deferredCallSearch)
        deferredCallSearch = null
        respond(pending.clientId, pending.extra, page)
    }

    fun answerDeferredChatSearch() {
        val (pending, page) = checkNotNull(deferredChatSearch)
        deferredChatSearch = null
        respond(pending.clientId, pending.extra, page)
    }

    fun answerDeferredContextHistory() {
        val (pending, page) = checkNotNull(deferredContextHistory)
        deferredContextHistory = null
        respond(pending.clientId, pending.extra, page)
    }

    fun answerDeferredContacts() {
        val (pending, users) = checkNotNull(deferredContacts)
        deferredContacts = null
        respond(pending.clientId, pending.extra, users)
    }

    private fun contactUsersJson(ids: List<Long>): JsonObject = buildJsonObject {
        put("@type", "users")
        put("total_count", ids.size)
        put("user_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
    }

    private fun contactUserJson(id: Long, fields: Triple<String, String, String>): JsonObject = buildJsonObject {
        put("@type", "user")
        put("id", id)
        put("first_name", fields.first)
        put("last_name", fields.second)
        put("phone_number", fields.third)
        put("have_access", true)
        put("is_contact", true)
        put("status", buildJsonObject { put("@type", "userStatusEmpty") })
        put("type", buildJsonObject { put("@type", "userTypeRegular") })
    }

    // Realistic full user receipt based on the same JSON as a successful
    // GetUser. Keep the fixture cache unchanged so the next native read can
    // deliberately return stale positive metadata.
    fun emitReactionUserDenied(id: Long, firstName: String) {
        val user = JsonObject(contactUserJson(id, Triple(firstName, "", "")) + mapOf(
            "have_access" to JsonPrimitive(false),
            "type" to buildJsonObject { put("@type", "userTypeDeleted") },
        ))
        emitUpdate(buildJsonObject { put("@type", "updateUser"); put("user", user) })
    }

    fun completeBotFullInfo() {
        val (pending, body) = checkNotNull(pendingBotFullInfo)
        pendingBotFullInfo = null
        respond(pending.clientId, pending.extra, body)
    }

    fun emitBotFullInfo(id: Long, body: JsonObject) {
        emitUpdate(buildJsonObject {
            put("@type", "updateUserFullInfo")
            put("user_id", id)
            put("user_full_info", body)
        })
    }

    fun emitDraft(chatId: Long, draft: JsonObject?, apply: Boolean = true) {
        if (apply) draftMessages.update { if (draft == null) it - chatId else it + (chatId to draft) }
        emitUpdate(buildJsonObject {
            put("@type", "updateChatDraftMessage")
            put("chat_id", chatId)
            put("draft_message", draft ?: JsonNull)
            put("positions", chatJson(chatId).getValue("positions"))
        })
    }

    private fun applyDraftWrite(request: JsonObject) {
        val chatId = request.getValue("chat_id").jsonPrimitive.long
        val draft = request["draft_message"] as? JsonObject
        draftMessages.update { if (draft == null) it - chatId else it + (chatId to draft) }
    }

    private fun draftSendMessage(request: JsonObject): JsonObject {
        nextDraftSendResponse?.let {
            nextDraftSendResponse = null
            return it
        }
        val chatId = request.getValue("chat_id").jsonPrimitive.long
        val text = request.getValue("input_message_content").jsonObject.getValue("text").jsonObject
            .getValue("text").jsonPrimitive.content
        return tdMessageBase(9L, chatId, tdTextContent(text), outgoing = true)
    }

    fun answerDeferredDraftSend() {
        val pending = pendingDraftSend ?: error("No pending draft send")
        pendingDraftSend = null
        respond(pending.clientId, pending.extra, draftSendMessage(pending.request))
    }

    fun answerDeferredDraft(fail: Boolean = false, apply: Boolean = true) {
        val pending = pendingDraftWrite ?: error("No pending draft write")
        pendingDraftWrite = null
        if (!fail && apply) applyDraftWrite(pending.request)
        respond(pending.clientId, pending.extra, if (fail) error(500, "Draft fixture failure") else ok())
    }

    fun answerDeferredPinProperties() {
        val (pending, body) = checkNotNull(deferredPinProperties)
        deferredPinProperties = null
        respond(pending.clientId, pending.extra, body)
    }

    fun answerDeferredPinnedContext() {
        val (pending, body) = checkNotNull(deferredPinnedContext)
        deferredPinnedContext = null
        respond(pending.clientId, pending.extra, body)
    }

    fun emitPinned(chatId: Long, messageId: Long, pinned: Boolean) {
        chatHistories[chatId]?.let { rows ->
            val index = rows.indexOfFirst { it["id"]?.jsonPrimitive?.long == messageId }
            if (index >= 0) rows[index] = JsonObject(rows[index] + ("is_pinned" to JsonPrimitive(pinned)))
        }
        emitUpdate(buildJsonObject {
            put("@type", "updateMessageIsPinned")
            put("chat_id", chatId)
            put("message_id", messageId)
            put("is_pinned", pinned)
        })
    }

    fun answerDeferredGlobalSearchUser() {
        val (pending, body) = checkNotNull(deferredGlobalSearchUser)
        deferredGlobalSearchUser = null
        respond(pending.clientId, pending.extra, body)
    }
    fun answerDeferredReactionParticipants() {
        val (pending, body) = checkNotNull(deferredReactionParticipants)
        deferredReactionParticipants = null
        respond(pending.clientId, pending.extra, body)
    }

    fun answerDeferredGetChat(chatId: Long, chat: JsonObject = chatJson(chatId)) {
        val pending = deferredGetChats.remove(chatId) ?: error("No deferred GetChat for $chatId")
        respond(pending.clientId, pending.extra, chat)
    }

    fun answerPendingCancel(pending: Pending = pendingCancels.removeAt(0)) =
        respond(pending.clientId, pending.extra, ok())

    fun emitUpdate(update: JsonObject,clientId: Int = currentClientId) {
        val routed = buildJsonObject {
            put("@client_id", clientId)
            update.forEach { (key, value) -> put(key, value) }
        }
        check(events.trySend(routed.toString()).isSuccess)
    }

    fun emitAuth(state: String, clientId: Int = currentClientId, qrLink: String = "tg://login?token=fixture") {
        val auth = buildJsonObject {
            put("@type", state)
            when (state) {
                "authorizationStateWaitCode" -> put("code_info", buildJsonObject {
                    put("@type", "authenticationCodeInfo")
                    put("phone_number", "+10000000000")
                    put("type", buildJsonObject {
                        put("@type", "authenticationCodeTypeTelegramMessage")
                        put("length", 5)
                    })
                })
                "authorizationStateWaitOtherDeviceConfirmation" -> put("link", qrLink)
                "authorizationStateWaitEmailAddress" -> {
                    put("allow_apple_id", false)
                    put("allow_google_id", false)
                }
                else -> Unit
            }
        }
        val obj = buildJsonObject {
            put("@client_id", clientId)
            put("@type", "updateAuthorizationState")
            put("authorization_state", auth)
        }
        check(events.trySend(obj.toString()).isSuccess)
    }

    fun emitConnectionState(type: String) {
        emitUpdate(buildJsonObject {
            put("@type", "updateConnectionState")
            put("state", buildJsonObject { put("@type", type) })
        })
    }

    fun emitDelete(chatId: Long, ids: List<Long>, fromCache: Boolean = false, permanent: Boolean = true) {
        emitUpdate(buildJsonObject {
            put("@type", "updateDeleteMessages")
            put("chat_id", chatId)
            put("message_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
            put("is_permanent", permanent)
            put("from_cache", fromCache)
        })
    }

    fun emitChatTitle(chatId: Long, title: String) {
        chatTitles[chatId] = title
        emitUpdate(buildJsonObject {
            put("@type", "updateChatTitle")
            put("chat_id", chatId)
            put("title", title)
        })
    }

    fun emitChatPhoto(chatId: Long) {
        emitUpdate(buildJsonObject {
            put("@type", "updateChatPhoto")
            put("chat_id", chatId)
            put("photo", buildJsonObject {
                put("@type", "chatPhotoInfo")
                put("small", tdFileJson(900 + chatId.toInt(), path = "avatar-$chatId.jpg"))
                put("big", tdFileJson(900 + chatId.toInt(), path = "avatar-big-$chatId.jpg"))
                put("has_animation", false)
                put("is_personal", false)
            })
        })
    }

    fun emitChatHasProtectedContent(chatId: Long, hasProtected: Boolean) {
        if (hasProtected) chatProtected += chatId else chatProtected -= chatId
        emitUpdate(buildJsonObject {
            put("@type", "updateChatHasProtectedContent")
            put("chat_id", chatId)
            put("has_protected_content", hasProtected)
        })
    }

    fun emitChatAutoDelete(chatId: Long, seconds: Int) {
        chatAutoDelete[chatId] = seconds
        emitUpdate(buildJsonObject {
            put("@type", "updateChatMessageAutoDeleteTime")
            put("chat_id", chatId)
            put("message_auto_delete_time", seconds)
        })
    }

    fun emitNewMessage(message: JsonObject) {
        emitUpdate(buildJsonObject {
            put("@type", "updateNewMessage")
            put("message", message)
        })
    }

    fun emitEdited(chatId: Long, id: Long) {
        emitUpdate(buildJsonObject {
            put("@type", "updateMessageEdited")
            put("chat_id", chatId)
            put("message_id", id)
            put("edit_date", 1)
            put("reply_markup", JsonNull)
        })
    }

    fun emitContent(chatId: Long, id: Long, text: String) {
        emitUpdate(buildJsonObject {
            put("@type", "updateMessageContent")
            put("chat_id", chatId)
            put("message_id", id)
            put("new_content", tdTextContent(text))
        })
    }

    fun emitFile(file: ChatMediaFile) {
        emitUpdate(buildJsonObject {
            put("@type", "updateFile")
            put("file", tdFileJson(file.id, size = (file.bytes ?: 0).toInt(), downloaded = file.downloaded.toInt(),
                active = file.active, complete = file.complete, path = file.privatePath))
        })
    }

    fun emitCompleteFile(fileId: Int, path: String, size: Int) {
        completeMusicFiles.update { it + (fileId to tdFileJson(fileId,size=size,downloaded=size,complete=true,path=path)) }
        emitUpdate(buildJsonObject {
            put("@type", "updateFile")
            put("file", tdFileJson(fileId, size = size, downloaded = size, active = false, complete = true, path = path))
        })
    }

    fun completeQr(fail: Boolean) {
        val pending = checkNotNull(deferredQr)
        deferredQr = null
        respond(pending.clientId, pending.extra, if (fail) error(400, "Fixture QR request rejected") else ok())
    }

    fun completeClose(fail: Boolean = false) {
        val pending = checkNotNull(deferredClose)
        deferredClose = null
        respond(pending.clientId, pending.extra, if (fail) error(400, "Fixture Close rejected") else ok())
        if (!fail) emitAuth("authorizationStateClosed", pending.clientId)
    }

    fun completeLogOut(fail: Boolean) {
        val pending = checkNotNull(deferredLogOut)
        deferredLogOut = null
        respond(pending.clientId, pending.extra, if (fail) error(400, "Fixture LogOut rejected") else ok())
    }

    fun removeHistoryMessage(chatId: Long, messageId: Long) {
        chatHistories[chatId]?.removeAll { it["id"]?.jsonPrimitive?.long == messageId }
    }

    override fun createClientId(): Int = (++nextClientId).also { currentClientId = it }

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        // Preserve the actual client routing for lifecycle assertions. A late
        // request from an old client must not redefine the latest created client.
        requestLog.update { it + JsonObject(json + ("@client_id" to JsonPrimitive(clientId))) }
        val kind = json.getValue("@type").jsonPrimitive.content
        val extra = json["@extra"]
        fun answer(body: JsonObject) = respond(clientId, extra, body)
        when (kind) {
            "getOption" -> {
                when (json["name"]?.jsonPrimitive?.content) {
                    "version" -> {
                        answer(optionString("1.8.71"))
                        emitAuth(if (autoReadyOnStart) "authorizationStateReady" else "authorizationStateWaitTdlibParameters", clientId)
                    }
                    "bio_length_max" -> answer(bioLengthMax?.let { limit -> buildJsonObject {
                        put("@type", "optionValueInteger")
                        put("value",limit)
                    }} ?: ok())
                    "online" -> answer(buildJsonObject {
                        put("@type", "optionValueBoolean")
                        put("value", onlineOptions.lastOrNull() ?: false)
                    })
                    else -> answer(ok())
                }
            }
            "setOption" -> {
                if (json["name"]?.jsonPrimitive?.content == "online") {
                    val value = json["value"]?.jsonObject?.get("value")?.let { element ->
                        if (element is JsonNull) false else element.jsonPrimitive.boolean
                    } ?: false
                    val deferred = deferNextOnlineOption
                    deferNextOnlineOption = false
                    attemptedOnlineOptions.update { it + value }
                    if (deferred) {
                        // Model a request already delivered to TDLib with an unanswered RPC.
                        // A cancelled caller must still reconcile the next policy.
                    } else if (failNextOnlineOptions > 0) {
                        failNextOnlineOptions--
                        answer(error(500, "Temporary online failure"))
                    } else {
                        successfulOnlineOptions.update { it + value }
                        answer(ok())
                    }
                } else {
                    answer(ok())
                }
            }
            "setTdlibParameters" -> {
                answer(ok())
                emitAuth(when {
                    restoreReadyOnConfigure -> "authorizationStateReady"
                    restoreQrOnConfigure -> "authorizationStateWaitOtherDeviceConfirmation"
                    else -> "authorizationStateWaitPhoneNumber"
                }, clientId)
            }
            "requestQrCodeAuthentication" -> {
                if (deferQr) deferredQr = Pending(clientId, extra, json)
                else answer(ok())
            }
            "setAuthenticationPhoneNumber" -> {
                answer(ok())
                emitAuth("authorizationStateWaitCode", clientId)
            }
            "checkAuthenticationCode" -> {
                answer(ok())
                emitAuth("authorizationStateReady", clientId)
            }
            "checkAuthenticationPassword" -> {
                answer(ok())
                emitAuth("authorizationStateReady", clientId)
            }
            "logOut" -> {
                logOutRequests += json
                if (deferLogOut) deferredLogOut = Pending(clientId, extra, json)
                else if (rejectLogOut) answer(error(400, "LogOut rejected")) else answer(ok())
            }
            "close" -> {
                closeRequests += json
                if (deferClose) deferredClose = Pending(clientId, extra, json)
                else {
                    answer(ok())
                    emitAuth("authorizationStateClosed", clientId)
                    if (closeChannelOnClose) events.close()
                }
            }
            "getMe" -> {
                val file = tdFileJson(selfAvatarFileId, size = 100, path = "self-avatar.jpg")
                val user = buildJsonObject {
                    put("@type", "user")
                    put("id", selfUserId)
                    put("first_name", selfFirstName)
                    put("last_name", selfLastName)
                    put("phone_number", "+10000000001")
                    put("have_access", true)
                    put("status", buildJsonObject { put("@type", "userStatusEmpty") })
                    put("profile_photo", buildJsonObject {
                        put("@type", "profilePhoto")
                        put("id", 1L)
                        put("small", file)
                        put("big", file)
                        put("has_animation", false)
                        put("is_personal", false)
                    })
                    put("type", buildJsonObject { put("@type", "userTypeRegular") })
                }
                if (deferNextGetMe) {
                    deferNextGetMe = false
                    deferredGetMe = Pending(clientId, extra, json) to user
                } else answer(user)
            }
            "setName" -> {
                if (rejectNextSetName) {
                    rejectNextSetName=false
                    answer(error(400,"Fixture name rejected"))
                } else {
                    selfFirstName=json.getValue("first_name").jsonPrimitive.content
                    selfLastName=json["last_name"]?.jsonPrimitive?.content.orEmpty()
                    answer(ok())
                }
            }
            "getUserFullInfo" -> {
                val id = json.getValue("user_id").jsonPrimitive.long
                if (id == selfUserId) {
                    val bio = selfBio
                    val body = if (bio != null) buildJsonObject {
                        put("@type","userFullInfo")
                        if (!omitSelfBioField) put("bio",tdFormattedText(bio))
                        // Pinned TDLib 1.8.71 UserFullInfo requires concrete gift settings.
                        put("gift_settings",buildJsonObject {
                            put("@type","giftSettings")
                            put("accepted_gift_types",buildJsonObject { put("@type","acceptedGiftTypes") })
                        })
                    } else error(404,"Not found")
                    if (deferNextSelfBio) {
                        deferNextSelfBio = false
                        deferredSelfBio = Pending(clientId,extra,json) to body
                    } else answer(body)
                } else {
                    val failure = failNextBotFullInfoCode.takeIf { id in botUsers.value }
                    if (failure != null) failNextBotFullInfoCode = null
                    val body = if (failure != null) error(failure, "Fixture transient bot metadata failure")
                        else botFullInfo.value[id] ?: error(404, "Not found")
                    if (deferBotFullInfoId == id) {
                        deferBotFullInfoId = null
                        pendingBotFullInfo = Pending(clientId, extra, json) to body
                    } else answer(body)
                }
            }
            "setBio" -> {
                if (rejectNextSetBio || selfBio == null) {
                    rejectNextSetBio = false
                    answer(error(400,"Fixture bio rejected"))
                } else {
                    // The pinned generated SetBio defaults to "" and TdJson omits defaults.
                    // TDLib JSON extracts an absent field as null, leaving the string default.
                    val value = json["bio"]
                    if (value == null || value == JsonNull || (value is JsonPrimitive && value.isString)) {
                        selfBio = (value as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
                        answer(ok())
                    } else answer(error(400,"Fixture bio must be a string"))
                }
            }
            "getContacts" -> {
                val users = contactUsersJson(contactIds.toList())
                if (deferNextContacts) {
                    deferNextContacts = false
                    deferredContacts = Pending(clientId, extra, json) to users
                } else answer(users)
            }
            "searchContacts" -> {
                val limit = json.getValue("limit").jsonPrimitive.int
                answer(contactUsersJson(searchContactIds.take(limit)))
            }
            "getUser" -> {
                val id = json.getValue("user_id").jsonPrimitive.long
                val fields = contactUsers[id]
                val body = if (id in botUsers.value) JsonObject(contactUserJson(id, Triple("Fixture bot", "", "")) +
                    ("type" to buildJsonObject { put("@type", "userTypeBot") }))
                else if (fields == null) error(404, "USER_NOT_FOUND") else contactUserJson(id, fields)
                if (deferGlobalSearchUserId == id) {
                    deferGlobalSearchUserId = null
                    deferredGlobalSearchUser = Pending(clientId, extra, json) to body
                } else answer(body)
            }
            "importContacts" -> {
                val contact = json.getValue("contacts").jsonArray.single().jsonObject
                val id = importContactUserId
                if (id > 0) {
                    contactUsers[id] = Triple(
                        contact.getValue("first_name").jsonPrimitive.content,
                        contact["last_name"]?.jsonPrimitive?.content.orEmpty(),
                        contact.getValue("phone_number").jsonPrimitive.content,
                    )
                    if (id !in contactIds) contactIds += id
                }
                answer(buildJsonObject {
                    put("@type", "importedContacts")
                    put("user_ids", buildJsonArray { add(JsonPrimitive(id)) })
                    put("importer_count", buildJsonArray { add(JsonPrimitive(0)) })
                })
            }
            "addContact" -> {
                val id = json.getValue("user_id").jsonPrimitive.long
                val contact = json.getValue("contact").jsonObject
                contactUsers[id] = Triple(contact["first_name"]?.jsonPrimitive?.content.orEmpty(),
                    contact["last_name"]?.jsonPrimitive?.content.orEmpty(),
                    contact["phone_number"]?.jsonPrimitive?.content.orEmpty())
                if (id !in contactIds) contactIds += id
                answer(ok())
            }
            "removeContacts" -> {
                val ids = json.getValue("user_ids").jsonArray.map { it.jsonPrimitive.long }
                contactIds.removeAll(ids.toSet())
                answer(ok())
            }
            "createPrivateChat" -> {
                val id = json.getValue("user_id").jsonPrimitive.long
                if (id !in contactUsers) answer(error(404, "USER_NOT_FOUND"))
                else answer(chatJson(id))
            }
            "loadChats" -> {
                val type = (json["chat_list"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content
                if (fixtureListIds(json).isEmpty() || (type == "chatListArchive" && archiveNoMore) ||
                    autoArchiveMoveOnRequest) answer(error(404, "No more chats")) else answer(ok())
            }
            "getChats" -> {
                val ids = fixtureListIds(json)
                answer(buildJsonObject {
                    put("@type", "chats")
                    put("total_count", ids.size)
                    put("chat_ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
                })
            }
            "getChatFolder" -> {
                val id = json.getValue("chat_folder_id").jsonPrimitive.int
                val body = renameFolders.value[id] ?: error(404, "Fixture folder unavailable")
                if (deferNextGetFolder) {
                    deferNextGetFolder = false
                    deferredGetFolder = Pending(clientId, extra, json) to body
                } else answer(body)
            }
            "editChatFolder" -> {
                val id = json.getValue("chat_folder_id").jsonPrimitive.int
                val old = renameFolders.value[id]
                if (old == null) answer(error(404, "Fixture folder unavailable"))
                else {
                    val requested = json.getValue("folder").jsonObject
                    // Generated concrete nested DTO may omit its discriminator.
                    val actual = JsonObject(requested + ("@type" to JsonPrimitive("chatFolder")))
                    if (applyFolderRename) {
                        renameFolders.update { it + (id to actual) }
                        if (emitFolderRenameUpdate) emitRenameFolders()
                    }
                    // Ack may intentionally disagree with authoritative readback.
                    answer(renameFolderInfo(id, actual))
                }
            }
            "toggleChatIsPinned" -> {
                val list = json.getValue("chat_list").jsonObject
                val kind = list.getValue("@type").jsonPrimitive.content
                val id = json.getValue("chat_id").jsonPrimitive.long
                val folder = list["chat_folder_id"]?.jsonPrimitive?.int
                val valid = when (kind) {
                    "chatListMain" -> id in fixtureListIds(json)
                    "chatListFolder" -> folder != null && archiveFolderPositions[id]?.containsKey(folder) == true
                    else -> false
                }
                if (!valid || rejectChatPin) answer(error(400, "Fixture pin rejected"))
                else {
                    // Pinned TDLib 1.8.71 Kotlin serializer uses encodeDefaults=false;
                    // ToggleChatIsPinned.isPinned defaults to false (unpin omits the field).
                    if (autoChatPinOnRequest) setFixtureChatPinned(id, folder,
                        json["is_pinned"]?.jsonPrimitive?.boolean ?: false)
                    answer(ok())
                }
            }
            "toggleChatIsMarkedAsUnread" -> {
                val id = json.getValue("chat_id").jsonPrimitive.long
                val marked = json["is_marked_as_unread"]?.jsonPrimitive?.boolean ?: false
                if (rejectMarkUnread || !marked || id !in chatIds) answer(error(400, "Fixture unread rejected"))
                else {
                    if (autoMarkUnreadOnRequest) setFixtureMarkedUnread(id, true, emitMarkUnreadUpdate)
                    if (deferMarkUnreadReadback) deferredGetChatIds += id
                    answer(ok())
                }
            }
            "addChatToList" -> {
                if (rejectArchiveMove) answer(error(403, "Archive move rejected"))
                else {
                    answer(ok())
                    val kind = (json["chat_list"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content
                    if (autoArchiveMoveOnRequest && (kind == "chatListArchive" || kind == "chatListMain")) {
                        moveArchivePosition(json.getValue("chat_id").jsonPrimitive.long, kind == "chatListArchive")
                    }
                }
            }
            "getChat" -> {
                val id = json.getValue("chat_id").jsonPrimitive.long
                when {
                    id in failGetChatIds -> answer(error(404, "Chat not found"))
                    id in deferredGetChatIds -> {
                        deferredGetChatIds.remove(id)
                        deferredGetChats[id] = Pending(clientId, extra, json)
                    }
                    else -> answer(chatJson(id))
                }
            }
            "sendMessage" -> {
                val kind = (json["input_message_content"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content
                val attachmentResponse = nextAttachmentSendResponse.takeIf { kind == "inputMessageDocument" || kind == "inputMessagePhoto" }
                if (attachmentResponse != null) {
                    nextAttachmentSendResponse = null
                    answer(attachmentResponse)
                } else if (kind == "inputMessageDocument") answer(error(400, "Fixture rejects document submission"))
                else if (kind != "inputMessageText") answer(ok()) // Preserve the fixture's prior non-text fallback.
                else if (deferNextDraftSend) {
                    deferNextDraftSend = false
                    pendingDraftSend = Pending(clientId, extra, json)
                } else answer(draftSendMessage(json))
            }
            "setChatDraftMessage" -> {
                if (deferNextDraftWrite) {
                    deferNextDraftWrite = false
                    pendingDraftWrite = Pending(clientId, extra, json)
                } else if (failNextDraftWrite) {
                    failNextDraftWrite = false
                    answer(error(500, "Draft fixture failure"))
                } else {
                    applyDraftWrite(json)
                    answer(ok())
                }
            }
            "searchCallMessages" -> {
                if (failNextCallSearch) {
                    failNextCallSearch = false
                    answer(error(500, "Call history fixture failure"))
                } else {
                    val offset = json["offset"]?.jsonPrimitive?.content.orEmpty()
                    val page = callSearchPages.value[offset] ?: CallSearchFixturePage(emptyList())
                    val response = buildJsonObject {
                        put("@type", "foundMessages"); put("total_count", page.messages.size)
                        put("next_offset", page.nextOffset)
                        put("messages", buildJsonArray { page.messages.forEach { add(it) } })
                    }
                    if (deferNextCallSearch) {
                        deferNextCallSearch = false
                        deferredCallSearch = Pending(clientId, extra, json) to response
                    } else answer(response)
                }
            }
            "searchMessages" -> {
                val query = json["query"]?.jsonPrimitive?.content.orEmpty()
                val offset = json["offset"]?.jsonPrimitive?.content.orEmpty()
                val page = musicSearchPages[query to offset] ?: MusicSearchFixturePage(emptyList())
                answer(buildJsonObject {
                    put("@type","foundMessages"); put("total_count",page.messages.size)
                    put("next_offset",page.nextOffset)
                    put("messages",buildJsonArray { page.messages.forEach { add(it) } })
                })
            }
            "searchChatMessages" -> {
                val chatId = json.getValue("chat_id").jsonPrimitive.long
                val query = json["query"]?.jsonPrimitive?.content.orEmpty()
                val cursor = json["from_message_id"]?.jsonPrimitive?.long ?: 0L
                val filter = json["filter"]?.jsonObject?.get("@type")?.jsonPrimitive?.content
                if (filter == "searchMessagesFilterPinned") {
                    val page = pinnedFixturePages.value[Triple(chatId, query, cursor)] ?: PinnedFixturePage(
                        chatHistories[chatId].orEmpty().filter { it["is_pinned"]?.jsonPrimitive?.boolean == true &&
                            (cursor == 0L || it.getValue("id").jsonPrimitive.long < cursor) &&
                            (query.isBlank() || it.toString().contains(query, ignoreCase = true)) }.sortedByDescending { it.getValue("id").jsonPrimitive.long }, 0L)
                    answer(buildJsonObject {
                        put("@type", "foundChatMessages")
                        put("total_count", page.rows.size)
                        put("messages", buildJsonArray { page.rows.forEach { add(it) } })
                        put("next_from_message_id", page.nextId)
                    })
                } else {
                    val page = chatSearchPages[Triple(chatId, query, cursor)] ?: ChatSearchFixturePage(emptyList(), 0)
                    val response = buildJsonObject {
                        put("@type", "foundChatMessages")
                        put("total_count", page.total)
                        put("next_from_message_id", page.nextId)
                        put("messages", buildJsonArray { page.messages.forEach { add(it) } })
                    }
                    if (deferNextChatSearch) {
                        deferNextChatSearch = false
                        deferredChatSearch = Pending(clientId, extra, json) to response
                    } else answer(response)
                }
            }
            "getMessageProperties" -> {
                val key = json.getValue("chat_id").jsonPrimitive.long to json.getValue("message_id").jsonPrimitive.long
                val body = buildJsonObject { put("@type", "messageProperties"); put("can_be_pinned", key in pinPermissions.value) }
                if (deferNextPinProperties) {
                    deferNextPinProperties = false
                    deferredPinProperties = Pending(clientId, extra, json) to body
                } else answer(body)
            }
            "pinChatMessage", "unpinChatMessage" -> {
                val chat = json.getValue("chat_id").jsonPrimitive.long
                val id = json.getValue("message_id").jsonPrimitive.long
                val key = chat to id
                if (key !in pinPermissions.value) answer(error(403, "Pin not permitted")) else {
                    emitPinned(chat, id, json.getValue("@type").jsonPrimitive.content == "pinChatMessage")
                    answer(ok())
                }
            }
            "getChatHistory" -> {
                val chatId = json.getValue("chat_id").jsonPrimitive.long
                val from = json["from_message_id"]?.jsonPrimitive?.long ?: 0L
                val offset = json["offset"]?.jsonPrimitive?.int ?: 0
                val limit = json["limit"]?.jsonPrimitive?.int ?: 50
                val all = chatHistories[chatId].orEmpty().sortedByDescending { it["id"]?.jsonPrimitive?.long ?: 0L }
                val messages = if (offset < 0 && pinnedContextPages.value.containsKey(chatId to from)) pinnedContextPages.value.getValue(chatId to from)
                else if (offset < 0 && from > 0) {
                    val anchor = all.indexOfFirst { (it["id"]?.jsonPrimitive?.long ?: 0L) <= from }
                    if (anchor < 0) emptyList() else all.drop((anchor + offset).coerceAtLeast(0)).take(limit)
                } else all.filter { from == 0L || (it["id"]?.jsonPrimitive?.long ?: 0L) < from }.take(limit)
                val response = buildJsonObject {
                    put("@type", "messages")
                    put("total_count", messages.size)
                    put("messages", buildJsonArray { messages.forEach { add(it) } })
                }
                if (offset < 0 && deferNextPinnedContext) {
                    deferNextPinnedContext = false
                    deferredPinnedContext = Pending(clientId, extra, json) to response
                } else if (offset < 0 && deferNextContextHistory) {
                    deferNextContextHistory = false
                    deferredContextHistory = Pending(clientId, extra, json) to response
                } else answer(response)
            }
            "getMessageAddedReactions" -> {
                val chatId = json.getValue("chat_id").jsonPrimitive.long
                val messageId = json.getValue("message_id").jsonPrimitive.long
                val reaction = json["reaction_type"] as? JsonObject
                val filter = when (reaction?.get("@type")?.jsonPrimitive?.content) {
                    "reactionTypeEmoji" -> reaction.getValue("emoji").jsonPrimitive.content
                    "reactionTypeCustomEmoji" -> "custom:" + reaction.getValue("custom_emoji_id").jsonPrimitive.long
                    else -> ""
                }
                val offset = json["offset"]?.jsonPrimitive?.content.orEmpty()
                val page = reactionParticipantPages.value[ReactionPageKey(chatId, messageId, filter, offset)]
                    ?: ReactionFixturePage(emptyList())
                val body = buildJsonObject {
                    put("@type", "addedReactions"); put("total_count", page.rows.size)
                    put("next_offset", page.nextOffset)
                    put("reactions", buildJsonArray { page.rows.forEach { add(it) } })
                }
                if (deferNextReactionParticipants) {
                    deferNextReactionParticipants = false
                    deferredReactionParticipants = Pending(clientId, extra, json) to body
                } else answer(body)
            }
            "getMessage" -> {
                val chatId = json.getValue("chat_id").jsonPrimitive.long
                val id = json.getValue("message_id").jsonPrimitive.long
                val found = chatHistories[chatId].orEmpty().firstOrNull { it["id"]?.jsonPrimitive?.long == id }
                val body = found ?: error(404,"Message not found")
                if (deferNextGetMessage) {
                    deferNextGetMessage = false
                    deferredGetMessage = Pending(clientId,extra,json) to body
                } else answer(body)
            }
            "openMessageContent" -> {
                openContentRequests += json
                answer(ok())
            }
            "getChatMessageCount" -> answer(buildJsonObject {
                put("@type", "messageCount")
                put("count", 0)
            })
            "getScopeNotificationSettings" -> {
                val kind = json.getValue("scope").jsonObject.getValue("@type").jsonPrimitive.content
                val body = fixtureScopeNotificationSettings.value[kind] ?: ok()
                if (deferMuteScope == kind) {
                    deferMuteScope = null
                    deferredMuteScope = Pending(clientId, extra, json) to body
                } else answer(body)
            }
            "setChatNotificationSettings" -> {
                muteRequests += json
                if (rejectMuteRequest) answer(error(403, "Fixture rejects mute"))
                else {
                    val id = json.getValue("chat_id").jsonPrimitive.long
                    if (deferNextMuteReadback) {
                        deferNextMuteReadback = false
                        deferredGetChatIds += id
                    }
                    if (applyMuteOnRequest) setFixtureMuteSettings(
                        id, json.getValue("notification_settings").jsonObject, emitMuteOnRequest,
                    )
                    answer(ok())
                }
            }
            "downloadFile" -> {
                downloadRequests += json
                val fileId = json.getValue("file_id").jsonPrimitive.content.toInt()
                val body = tdFileJson(fileId,size=100,downloaded=0,active=true,complete=false)
                if (deferNextMusicDownload) {
                    deferNextMusicDownload = false
                    deferredMusicDownload = Pending(clientId,extra,json) to body
                } else answer(body)
            }
            "getFile" -> answer(completeMusicFiles.value[json.getValue("file_id").jsonPrimitive.int] ?: error(404,"File not found"))
            "cancelDownloadFile" -> {
                cancelRequests += json
                if (deferCancel) {
                    pendingCancels += Pending(clientId, extra, json)
                    cancelStarted.complete(Unit)
                } else {
                    answer(ok())
                }
            }
            else -> answer(ok())
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")

    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}

    fun finish() {
        events.close()
    }
}

internal suspend fun loginEngineGatewayToReady(gateway: TdGateway) {
    gateway.start()
    gateway.login.first { it == LoginStep.AppKeys }
    gateway.configure(123, "fake-app-key")
    gateway.login.first { it == LoginStep.Phone }
    gateway.authenticate(LoginStep.Phone, "+10000000000")
    gateway.login.first { it == LoginStep.Code }
    gateway.authenticate(LoginStep.Code, "12345")
    gateway.login.first { it == LoginStep.Ready }
}
