package com.beykus.beygram.kmp.android

import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic native JSON boundary for real TdGateway/serial-account tests.
 * No network, JNI, actual account, credentials, or external provider. */
internal class AndroidAccountsNativeFixture(
    val ownersByPath: ConcurrentHashMap<String,Long> = ConcurrentHashMap(),
) : TdLib {
    data class Pending(val client: Int,val request: JSONObject)
    private val next = AtomicInteger()
    private val events = Channel<String>(Channel.UNLIMITED)
    val requests = CopyOnWriteArrayList<Pair<Int,JSONObject>>()
    val globalHistoryResponses = CopyOnWriteArrayList<String>()
    private val startedClients = ConcurrentHashMap.newKeySet<Int>()
    private val loadedMainLists = ConcurrentHashMap.newKeySet<Int>()
    private val pathByClient = ConcurrentHashMap<Int,String>()
    private val pendingOwner = ConcurrentHashMap<Int,Long>()
    private val namesByOwner = ConcurrentHashMap<Long,Pair<String,String>>()
    private val biosByOwner = ConcurrentHashMap<Long,String>()
    @Volatile var ownBioFixture = false
    private val drafts = ConcurrentHashMap<String,JSONObject>()
    private val muteSettings = ConcurrentHashMap<String,JSONObject>()
    @Volatile var muteFixture = false
    private val renameFoldersByOwner = ConcurrentHashMap<Long,JSONObject>()
    @Volatile var currentClientId = 0
    @Volatile var globalHistoryFixture = false
    @Volatile var botCommandFixture = false
    @Volatile var deferClose = false
    @Volatile var pendingClose: Pending? = null
    @Volatile var deferDraft = false
    @Volatile var pendingDraft: Pending? = null
    val createCount get() = next.get()

    fun requestsOf(kind: String) = requests.filter { it.second.optString("@type") == kind }
    override fun createClientId(): Int = next.incrementAndGet().also { currentClientId = it }

    private fun td(kind: String,vararg fields: Pair<String,Any?>): JSONObject =
        JSONObject().put("@type",kind).apply { fields.forEach { (key,value) -> put(key,value ?: JSONObject.NULL) } }

    private fun respond(client: Int, request: JSONObject, body: JSONObject) {
        body.put("@client_id",client)
        if (request.has("@extra")) body.put("@extra",request.get("@extra"))
        check(events.trySend(body.toString()).isSuccess)
        if (globalHistoryFixture && request.optString("@type") == "getChatHistory" && request.optLong("chat_id") == 43L) {
            val rows = body.optJSONArray("messages")
            val ids = if (rows == null) emptyList() else (0 until rows.length()).map { rows.optJSONObject(it)?.optLong("id") }
            globalHistoryResponses += "type=${body.optString("@type")} count=${body.optInt("total_count")} ids=$ids extra=${body.has("@extra")}"
        }
    }

    private fun emitAuth(client: Int,state: String) {
        val auth = td(state)
        if (state == "authorizationStateWaitCode") auth.put("code_info",td("authenticationCodeInfo",
            "phone_number" to "+10000000000",
            "type" to td("authenticationCodeTypeTelegramMessage","length" to 5)))
        check(events.trySend(td("updateAuthorizationState","@client_id" to client,"authorization_state" to auth).toString()).isSuccess)
    }

    fun emitRenameFixtureFolder(title: String) {
        val client = currentClientId
        val owner = owner(client)
        check(owner > 0L)
        val folder = td("chatFolder",
            "name" to td("chatFolderName", "text" to td("formattedText","text" to title)),
            "icon" to td("chatFolderIcon","name" to "Work"),
            "color_id" to 4, "pinned_chat_ids" to JSONArray().put(42L),
            "included_chat_ids" to JSONArray().put(44L),
            "excluded_chat_ids" to JSONArray().put(45L), "include_groups" to true)
        renameFoldersByOwner[owner] = folder
        check(events.trySend(td("updateChatFolders","@client_id" to client,
            "main_chat_list_position" to 0, "are_tags_enabled" to true,
            "chat_folders" to JSONArray().put(renameFolderInfo(folder))).toString()).isSuccess)
    }

    private fun renameFolderInfo(folder: JSONObject) = td("chatFolderInfo","id" to 10,
        "name" to folder.getJSONObject("name"), "icon" to folder.getJSONObject("icon"),
        "color_id" to folder.getInt("color_id"), "is_shareable" to folder.optBoolean("is_shareable"),
        "has_my_invite_links" to false)

    private fun ok() = td("ok")
    private fun missing() = td("error","code" to 404,"message" to "Offline fixture unavailable")
    private fun owner(client: Int) = pathByClient[client]?.let { ownersByPath[it] } ?: 0L
    private fun chat(client: Int,id: Long): JSONObject {
        val result = td("chat","id" to id,"title" to if (globalHistoryFixture && id == 43L) "Global target fixture"
            else if (owner(client) == 900001L) "Primary fixture" else "Secondary fixture",
            "type" to td("chatTypePrivate","user_id" to id),
            "positions" to JSONArray().put(td("chatPosition","list" to td("chatListMain"),"order" to 100L,"is_pinned" to false)),
            "permissions" to td("chatPermissions"),"notification_settings" to if (muteFixture)
                muteSettings["${owner(client)}:$id"]?.let { JSONObject(it.toString()) }
                    ?: td("chatNotificationSettings","use_default_mute_for" to true,"sound_id" to 721L,"show_preview" to true)
                else td("chatNotificationSettings"),
            "available_reactions" to td("chatAvailableReactionsAll"),"video_chat" to td("videoChat"))
        pathByClient[client]?.let { drafts[it] }?.let { result.put("draft_message",it) }
        return result
    }

    private fun globalMessage(chat: Long, id: Long): JSONObject = td("message",
        "id" to id, "chat_id" to chat, "can_be_saved" to true, "date" to 1700000000,
        "sender_id" to td("messageSenderUser", "user_id" to 9L),
        "content" to td("messageText", "text" to td("formattedText", "text" to when (id) {
            20L -> "Android global target"
            19L -> "Android global neighbor"
            100L -> "Android latest target"
            else -> "Android context fixture"
        })))

    private fun applyDraft(client: Int,request: JSONObject) {
        val path = requireNotNull(pathByClient[client])
        val value = request.optJSONObject("draft_message")
        if (value == null) drafts.remove(path) else drafts[path] = value
    }

    fun answerDraft() {
        val p = checkNotNull(pendingDraft)
        pendingDraft = null
        applyDraft(p.client,p.request)
        respond(p.client,p.request,ok())
    }

    fun completeClose() {
        val p = checkNotNull(pendingClose)
        pendingClose = null
        respond(p.client,p.request,ok())
        emitAuth(p.client,"authorizationStateClosed")
    }

    override fun send(clientId: Int,request: String) {
        val json = JSONObject(request)
        requests += clientId to json
        fun answer(body: JSONObject) = respond(clientId,json,body)
        when (json.getString("@type")) {
            "getOption" -> when (json.optString("name")) {
                "version" -> {
                    answer(td("optionValueString","value" to "1.8.71"))
                    if (startedClients.add(clientId)) emitAuth(clientId,"authorizationStateWaitTdlibParameters")
                }
                "online" -> answer(td("optionValueBoolean","value" to false))
                "bio_length_max" -> if (ownBioFixture) answer(td("optionValueInteger","value" to 70L)) else answer(ok())
                else -> answer(ok())
            }
            "setTdlibParameters" -> {
                val path = json.getString("database_directory")
                pathByClient[clientId] = path
                answer(ok())
                emitAuth(clientId,if (ownersByPath.containsKey(path)) "authorizationStateReady" else "authorizationStateWaitPhoneNumber")
            }
            "setAuthenticationPhoneNumber" -> {
                val number = json.getString("phone_number")
                pendingOwner[clientId] = if (number.endsWith("1")) 900001L else 900002L
                answer(ok()); emitAuth(clientId,"authorizationStateWaitCode")
            }
            "checkAuthenticationCode" -> {
                ownersByPath[requireNotNull(pathByClient[clientId])] = requireNotNull(pendingOwner[clientId])
                answer(ok()); emitAuth(clientId,"authorizationStateReady")
            }
            "getMe" -> {
                val user = owner(clientId)
                val name = namesByOwner[user] ?: ((if (user==900001L) "Primary" else "Secondary") to "Fixture")
                if (user <= 0L) answer(missing()) else answer(td("user","id" to user,
                    "first_name" to name.first,
                    "last_name" to name.second,"phone_number" to "+10000000000","have_access" to true,
                    "status" to td("userStatusEmpty"),"type" to td("userTypeRegular")))
            }
            "setName" -> {
                val user=owner(clientId)
                if (user<=0L) answer(missing()) else {
                    namesByOwner[user]=json.getString("first_name") to json.optString("last_name")
                    answer(ok())
                }
            }
            "getChatFolder" -> {
                val folder = renameFoldersByOwner[owner(clientId)]
                if (json.optInt("chat_folder_id") != 10 || folder == null) answer(missing())
                else answer(JSONObject(folder.toString()))
            }
            "editChatFolder" -> {
                val ownerId = owner(clientId)
                if (json.optInt("chat_folder_id") != 10 || renameFoldersByOwner[ownerId] == null) answer(missing())
                else {
                    val folder = JSONObject(json.getJSONObject("folder").toString()).put("@type","chatFolder")
                    renameFoldersByOwner[ownerId] = folder
                    answer(renameFolderInfo(folder))
                }
            }
            "getUserFullInfo" -> {
                val user=owner(clientId)
                val requested=json.optLong("user_id")
                if (ownBioFixture && user>0L && requested==user) answer(td("userFullInfo",
                    "bio" to td("formattedText","text" to (biosByOwner[user] ?: "Android bio fixture")),
                    "gift_settings" to td("giftSettings","accepted_gift_types" to td("acceptedGiftTypes"))))
                else if (botCommandFixture && requested == 42L && requested != user) answer(td("userFullInfo",
                    "gift_settings" to td("giftSettings", "accepted_gift_types" to td("acceptedGiftTypes")),
                    "bot_info" to td("botInfo", "commands" to JSONArray()
                        .put(td("botCommand","command" to "help","description" to "Find assistance","is_ephemeral" to false))
                        .put(td("botCommand","command" to "start","description" to "Start bot","is_ephemeral" to false))
                        .put(td("botCommand","command" to "temp","description" to "Ephemeral","is_ephemeral" to true)))))
                else answer(missing())
            }
            "setBio" -> {
                val user=owner(clientId)
                if (ownBioFixture && user>0L) {
                    // TDLib accepts an omitted default string for explicit SetBio("").
                    val value=json.opt("bio")
                    if (value == null || value == JSONObject.NULL || value is String) {
                        biosByOwner[user]=(value as? String).orEmpty()
                        answer(ok())
                    } else answer(td("error","code" to 400,"message" to "Fixture bio must be a string"))
                } else answer(missing())
            }
            "getUser" -> if (botCommandFixture && json.optLong("user_id") == 42L) answer(td("user",
                "id" to 42L, "first_name" to "Offline bot", "have_access" to true,
                "status" to td("userStatusEmpty"), "type" to td("userTypeBot"))) else answer(missing())
            "getSecretChat" -> answer(missing())
            "loadChats" -> {
                // GetChats exposes exactly one finite Main row per client.
                // TDLib signals an exhausted list with 404, not endless OK
                // responses with an unchanged window (which re-arm UI paging).
                val archive = json.optJSONObject("chat_list")?.optString("@type") == "chatListArchive"
                if (archive || !loadedMainLists.add(clientId)) answer(missing()) else answer(ok())
            }
            "getChats" -> {
                val archive = json.optJSONObject("chat_list")?.optString("@type") == "chatListArchive"
                answer(td("chats","total_count" to if (archive) 0 else 1,"chat_ids" to if (archive) JSONArray() else JSONArray().put(42L)))
            }
            "getChat" -> answer(chat(clientId,json.getLong("chat_id")))
            "getScopeNotificationSettings" -> if (muteFixture) answer(td("scopeNotificationSettings","mute_for" to 600)) else answer(ok())
            "setChatNotificationSettings" -> if (muteFixture) {
                val id = json.getLong("chat_id")
                muteSettings["${owner(clientId)}:$id"] = JSONObject(json.getJSONObject("notification_settings").toString())
                answer(ok())
            } else answer(ok())
            "getChatHistory" -> {
                val rows = JSONArray()
                if (globalHistoryFixture && json.getLong("chat_id") == 43L) {
                    if (json.optLong("from_message_id") == 0L) rows.put(globalMessage(43L, 100L))
                    else if (json.optInt("offset") == -15 && json.optLong("from_message_id") == 20L) {
                        rows.put(globalMessage(43L, 21L)).put(globalMessage(43L, 20L)).put(globalMessage(43L, 19L))
                    }
                }
                answer(td("messages", "total_count" to rows.length(), "messages" to rows))
            }
            "getMessage" -> if (globalHistoryFixture && json.optLong("chat_id") == 43L &&
                json.optLong("message_id") in listOf(19L, 20L, 21L, 100L))
                answer(globalMessage(43L, json.getLong("message_id"))) else if (globalHistoryFixture) answer(missing()) else answer(ok())
            "searchMessages" -> if (globalHistoryFixture) {
                val rows = JSONArray()
                if (json.optString("query") == "global needle") rows.put(globalMessage(43L, 20L))
                answer(td("foundMessages", "total_count" to rows.length(), "next_offset" to "", "messages" to rows))
            } else answer(ok())
            "searchChats", "searchChatsOnServer", "searchPublicChats" -> if (globalHistoryFixture)
                answer(td("chats", "total_count" to 0, "chat_ids" to JSONArray())) else answer(ok())
            "setChatDraftMessage" -> if (deferDraft) {
                deferDraft = false
                check(pendingDraft == null)
                pendingDraft = Pending(clientId,json)
            } else {
                applyDraft(clientId,json); answer(ok())
            }
            "close" -> if (deferClose) {
                check(pendingClose == null)
                pendingClose = Pending(clientId,json)
            } else {
                answer(ok()); emitAuth(clientId,"authorizationStateClosed")
            }
            // Any unexpected write/reply stays observable and is NEVER accepted.
            "sendMessage", "logOut" -> answer(td("error","code" to 403,"message" to "Fixture rejects real mutations"))
            else -> answer(ok())
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
    fun finish() { events.close() }
}
