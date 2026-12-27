package com.beykus.beygram.kmp.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val AccountIdPattern = Regex("^[a-zA-Z0-9_-]{1,64}$")
private const val QUEUED_REPLIES_KEY = "v2_queued_replies"
private const val KNOWN_ACCOUNTS_KEY = "known_accounts"
private const val MAX_QUEUED_REPLIES = 16

internal data class QueuedNotificationReply(
    val id: String,
    val chatId: Long,
    val groupId: Int,
    val maxId: Int,
    val replyToMessageId: Long,
    val topicId: Long,
    val text: String,
    val session: String,
    val owner: Long = 0L,
)

internal data class StoredNotificationSession(val owner: Long,val replyToken: String,val intentToken: String)

internal fun isValidNotificationAccountId(accountId: String): Boolean =
    AccountIdPattern.matches(accountId)

internal fun notificationPreferencesName(accountId: String): String {
    require(isValidNotificationAccountId(accountId))
    return if (accountId == "legacy") "notifications" else "notifications_$accountId"
}

class AndroidNotificationPreferencesStore(
    context: Context,
    private val accountId: String = "legacy",
) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(
        notificationPreferencesName(accountId),
        Context.MODE_PRIVATE,
    )
    @Volatile private var boundSession: StoredNotificationSession? = readBoundSession()
    private val _state = MutableStateFlow(read())
    val state = _state.asStateFlow()

    /** Existing unbound preferences/queues are quarantined in their old format.
     * Only a positive GetMe can create a bound durable session. */
    internal fun currentSession(): StoredNotificationSession? = boundSession

    private fun readBoundSession(): StoredNotificationSession? {
        val owner = preferences.getLong("verified_owner",0L)
        val reply = preferences.getString("reply_token",null)
        val intent = preferences.getString("intent_token",null)
        return if (owner > 0L && authorized && !reply.isNullOrBlank() && !intent.isNullOrBlank())
            StoredNotificationSession(owner,reply,intent) else null
    }

    @Synchronized
    internal fun bindVerifiedOwner(owner: Long): StoredNotificationSession? {
        if (owner <= 0L) return null
        currentSession()?.takeIf { it.owner == owner }?.let { return it }
        boundSession = null // revoke before disk IO; native gate reads volatile proof only
        val editor = preferences.edit()
        retireBoundData(editor)
        val reply = UUID.randomUUID().toString()
        val intent = UUID.randomUUID().toString()
        if (!editor.putLong("verified_owner",owner).putBoolean("authorized",true)
                .putString("reply_token",reply).putString("intent_token",intent).commit()) return null
        boundSession = readBoundSession()?.takeIf { it.owner == owner && it.replyToken == reply && it.intentToken == intent }
        return boundSession
    }

    @Synchronized
    internal fun intentToken(): String = checkNotNull(currentSession()).intentToken

    @Synchronized
    internal fun replyToken(): String = checkNotNull(currentSession()).replyToken

    private fun retireBoundData(editor: android.content.SharedPreferences.Editor) {
        preferences.all.keys.filter { it.startsWith("v2_handled_") || it.startsWith("v2_dismissed_") || it.startsWith("v2_pending_") }
            .forEach(editor::remove)
        // Unattributable legacy queue entries remain untouched in queued_replies.
        editor.remove(QUEUED_REPLIES_KEY)
    }

    private fun read() = NotificationPreferences(
        enabled = preferences.getBoolean("enabled", true),
        background = preferences.getBoolean("background", true),
        previews = preferences.getBoolean("previews", true),
        archiveSound = preferences.getBoolean("archive_sound", false),
    )

    fun update(value: NotificationPreferences) {
        preferences.edit()
            .putBoolean("enabled", value.enabled)
            .putBoolean("background", value.background)
            .putBoolean("previews", value.previews)
            .putBoolean("archive_sound", value.archiveSound)
            .apply()
        _state.value = value
    }

    var permissionAsked: Boolean
        get() = preferences.getBoolean("permission_asked", false)
        set(value) { preferences.edit().putBoolean("permission_asked", value).apply() }

    var authorized: Boolean
        get() = preferences.getBoolean("authorized", false)
        set(value) { synchronized(this) {
            if (value) return@synchronized // Only bindVerifiedOwner may establish verified authorization.
            boundSession = null
            val editor = preferences.edit()
            retireBoundData(editor)
            editor.remove("verified_owner").putBoolean("authorized",false)
                .putString("reply_token",UUID.randomUUID().toString())
                .putString("intent_token",UUID.randomUUID().toString()).commit()
        } }

    @Synchronized
    internal fun retireForRemoval() {
        boundSession = null
        check(preferences.edit().clear().commit()) {
            "Не удалось сохранить состояние уведомлений перед удалением"
        }
    }

    fun handled(groupId: Int): Int = preferences.getInt("v2_handled_$groupId", 0)

    fun handled(groupId: Int, maxId: Int) {
        if (maxId > handled(groupId)) preferences.edit().putInt("v2_handled_$groupId", maxId).apply()
    }

    fun dismissed(groupId: Int): Int = preferences.getInt("v2_dismissed_$groupId", 0)

    @Synchronized
    fun dismiss(groupId: Int, maxId: Int): Boolean =
        preferences.edit()
            .putInt("v2_dismissed_$groupId", maxOf(dismissed(groupId), maxId))
            .putInt("v2_pending_$groupId", maxOf(preferences.getInt("v2_pending_$groupId", 0), maxId))
            .commit()

    fun pendingDismissals(): Map<Int, Int> = preferences.all.mapNotNull { (key, value) ->
        key.removePrefix("v2_pending_").toIntOrNull()?.takeIf { key.startsWith("v2_pending_") }?.let { it to (value as? Int ?: 0) }
    }.toMap()

    internal fun registerAccount(accountId: String) {
        if (accountId == "legacy") return
        val existing = preferences.getStringSet(KNOWN_ACCOUNTS_KEY, emptySet()).orEmpty()
        if (accountId in existing) return
        preferences.edit().putStringSet(KNOWN_ACCOUNTS_KEY, existing + accountId).apply()
    }

    internal fun knownAccounts(): Set<String> =
        preferences.getStringSet(KNOWN_ACCOUNTS_KEY, emptySet()).orEmpty().filter { isValidNotificationAccountId(it) }.toSet()

    fun acknowledge(groupId: Int, maxId: Int) {
        if (preferences.getInt("v2_pending_$groupId", 0) <= maxId) {
            preferences.edit().remove("v2_pending_$groupId").apply()
        }
    }

    private fun writeReplies(editor: android.content.SharedPreferences.Editor,items: List<QueuedNotificationReply>) {
        if (items.isEmpty()) { editor.remove(QUEUED_REPLIES_KEY); return }
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().put("id",item.id).put("chatId",item.chatId).put("groupId",item.groupId)
                .put("maxId",item.maxId).put("replyToMessageId",item.replyToMessageId).put("topicId",item.topicId)
                .put("text",item.text).put("session",item.session).put("owner",item.owner))
        }
        editor.putString(QUEUED_REPLIES_KEY,array.toString())
    }

    @Synchronized
    internal fun queueReply(reply: QueuedNotificationReply): Boolean = saveReply(reply,false)

    @Synchronized
    internal fun restoreClaimedReply(reply: QueuedNotificationReply): Boolean = saveReply(reply,true)

    private fun saveReply(reply: QueuedNotificationReply,claimed: Boolean): Boolean {
        val current = currentSession() ?: return false
        if (reply.owner != current.owner || reply.session != current.replyToken) return false
        val before = queuedReplies()
        if (before.any { it.id == reply.id }) return true
        if (!claimed && before.size >= MAX_QUEUED_REPLIES-1) return false
        if (before.size >= MAX_QUEUED_REPLIES) return false
        val editor = preferences.edit()
        writeReplies(editor,if (claimed) listOf(reply)+before else before+reply)
        return editor.commit() && queuedReplies().any { it.id == reply.id }
    }

    @Synchronized
    internal fun queuedReplies(): List<QueuedNotificationReply> {
        val raw = preferences.getString(QUEUED_REPLIES_KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val text = item.optString("text", "")
                    val session = item.optString("session", "")
                    if (text.isBlank() || session.isBlank()) continue
                    add(
                        QueuedNotificationReply(
                            id = item.optString("id", ""),
                            chatId = item.optLong("chatId", 0L),
                            groupId = item.optInt("groupId", 0),
                            maxId = item.optInt("maxId", 0),
                            replyToMessageId = item.optLong("replyToMessageId", 0L),
                            topicId = item.optLong("topicId", 0L),
                            text = text,
                            session = session,
                            owner = item.optLong("owner",0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList()).filter { it.id.isNotBlank() && it.chatId != 0L && it.groupId > 0 && it.maxId > 0 }
    }

    @Synchronized
    internal fun removeQueuedReply(id: String): Boolean {
        val before = queuedReplies()
        if (before.none { it.id == id }) return false
        val editor = preferences.edit()
        writeReplies(editor,before.filterNot { it.id == id })
        return editor.commit() && queuedReplies().none { it.id == id }
    }
}
