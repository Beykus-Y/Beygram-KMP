package com.beykus.beygram.kmp.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

private val AccountIdPattern = Regex("^[a-zA-Z0-9_-]{1,64}$")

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
                editor.apply()
                rotateReplyToken()
            }
            preferences.edit().putBoolean("authorized", value).apply()
        }

    @Synchronized
    internal fun retireForRemoval() {
        check(preferences.edit().clear().commit()) {
            "Unable to flush notification session before deletion"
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

    fun acknowledge(groupId: Int, maxId: Int) {
        if (preferences.getInt("pending_$groupId", 0) <= maxId) {
            preferences.edit().remove("pending_$groupId").apply()
        }
    }
}
