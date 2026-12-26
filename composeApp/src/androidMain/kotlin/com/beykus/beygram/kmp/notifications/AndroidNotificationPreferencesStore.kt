package com.beykus.beygram.kmp.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val AccountIdPattern = Regex("^[a-zA-Z0-9_-]{1,64}$")
private const val QUEUED_REPLIES_KEY = "queued_replies"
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
)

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
    private val _state = MutableStateFlow(read())
    val state = _state.asStateFlow()

    @Synchronized
    internal fun intentToken(): String =
        preferences.getString("intent_token", null)
            ?: UUID.randomUUID().toString().also { preferences.edit().putString("intent_token", it).apply() }

    /** The token of the signed-in session. Reply actions and queued replies carry it; a sign-out replaces it. */
    @Synchronized
    internal fun replyToken(): String =
        preferences.getString("reply_token", null)
            ?: UUID.randomUUID().toString().also { preferences.edit().putString("reply_token", it).apply() }

    @Synchronized
    private fun rotateReplyToken() {
        preferences.edit().putString("reply_token", UUID.randomUUID().toString()).apply()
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
        set(value) {
            if (!value && authorized) {
                val editor = preferences.edit()
                preferences.all.keys
                    .filter { it.startsWith("handled_") || it.startsWith("dismissed_") || it.startsWith("pending_") }
                    .forEach(editor::remove)
                editor.remove(QUEUED_REPLIES_KEY)
                // Chat-open and dismiss intents are also scoped to a verified
                // session. Temporary identity holds never enter this branch.
                editor.putString("intent_token", UUID.randomUUID().toString())
                editor.apply()
                rotateReplyToken()
            }
            preferences.edit().putBoolean("authorized", value).apply()
        }

    @Synchronized
    internal fun retireForRemoval() {
        check(preferences.edit().clear().commit()) {
            "Не удалось сохранить состояние уведомлений перед удалением"
        }
    }

    fun handled(groupId: Int): Int = preferences.getInt("handled_$groupId", 0)

    fun handled(groupId: Int, maxId: Int) {
        if (maxId > handled(groupId)) preferences.edit().putInt("handled_$groupId", maxId).apply()
    }

    fun dismissed(groupId: Int): Int = preferences.getInt("dismissed_$groupId", 0)

    fun dismiss(groupId: Int, maxId: Int) {
        preferences.edit()
            .putInt("dismissed_$groupId", maxOf(dismissed(groupId), maxId))
            .putInt("pending_$groupId", maxOf(preferences.getInt("pending_$groupId", 0), maxId))
            .apply()
    }

    fun pendingDismissals(): Map<Int, Int> = preferences.all.mapNotNull { (key, value) ->
        key.removePrefix("pending_").toIntOrNull()?.takeIf { key.startsWith("pending_") }?.let { it to (value as? Int ?: 0) }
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
        if (preferences.getInt("pending_$groupId", 0) <= maxId) {
            preferences.edit().remove("pending_$groupId").apply()
        }
    }

    @Synchronized
    internal fun queueReply(reply: QueuedNotificationReply) {
        val updated = (queuedReplies() + reply).takeLast(MAX_QUEUED_REPLIES)
        val array = JSONArray()
        updated.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("chatId", item.chatId)
                    .put("groupId", item.groupId)
                    .put("maxId", item.maxId)
                    .put("replyToMessageId", item.replyToMessageId)
                    .put("topicId", item.topicId)
                    .put("text", item.text)
                    .put("session", item.session)
            )
        }
        preferences.edit().putString(QUEUED_REPLIES_KEY, array.toString()).apply()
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
                        )
                    )
                }
            }
        }.getOrDefault(emptyList()).filter { it.id.isNotBlank() && it.chatId != 0L && it.groupId > 0 && it.maxId > 0 }
    }

    @Synchronized
    internal fun removeQueuedReply(id: String) {
        val remaining = queuedReplies().filterNot { it.id == id }
        if (remaining.isEmpty()) {
            preferences.edit().remove(QUEUED_REPLIES_KEY).apply()
        } else {
            val array = JSONArray()
            remaining.forEach { item ->
                array.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("chatId", item.chatId)
                        .put("groupId", item.groupId)
                        .put("maxId", item.maxId)
                        .put("replyToMessageId", item.replyToMessageId)
                        .put("topicId", item.topicId)
                        .put("text", item.text)
                        .put("session", item.session)
                )
            }
            preferences.edit().putString(QUEUED_REPLIES_KEY, array.toString()).apply()
        }
    }
}
