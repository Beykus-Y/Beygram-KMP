package com.beykus.beygram.kmp.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persists UI preferences only, never authorization, routes, or pending Telegram actions. */
class AndroidNotificationPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state = _state.asStateFlow()

    private fun read() = NotificationPreferences(
        enabled = preferences.getBoolean("enabled", false),
        background = preferences.getBoolean("background", false),
        previews = preferences.getBoolean("previews", false),
        archiveSound = preferences.getBoolean("archive_sound", false),
    )

    fun update(value: NotificationPreferences) {
        preferences.edit().putBoolean("enabled", value.enabled).putBoolean("background", value.background)
            .putBoolean("previews", value.previews).putBoolean("archive_sound", value.archiveSound).apply()
        _state.value = value
    }

    var permissionAsked: Boolean
        get() = preferences.getBoolean("permission_asked", false)
        set(value) { preferences.edit().putBoolean("permission_asked", value).apply() }
}
