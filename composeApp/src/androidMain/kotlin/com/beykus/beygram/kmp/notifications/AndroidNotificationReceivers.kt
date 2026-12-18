package com.beykus.beygram.kmp.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.UUID

/** One process-bound publisher for the current single-account app. No persisted auth is trusted. */
class AndroidNotificationRuntime private constructor(context: Context) {
    val preferences = AndroidNotificationPreferencesStore(context)
    private val renderer = AndroidNotificationRenderer(context)

    private data class Binding(
        val owner: Any,
        val controller: NotificationsController,
        val session: NotificationSession,
        val token: String = UUID.randomUUID().toString(),
    )

    private var active: Binding? = null

    @Synchronized
    internal fun attach(owner: Any, controller: NotificationsController, session: NotificationSession) {
        if (controller.notificationsState.value.session != session || session.generation <= 0 || session.userId <= 0) return
        val binding = active
        if (binding == null || binding.owner !== owner || binding.session != session || binding.controller !== controller) {
            active = null
            renderer.cancelAllOwned()
            active = Binding(owner, controller, session)
        }
    }

    @Synchronized
    internal fun detach(owner: Any) {
        if (active?.owner !== owner) return
        active = null
        renderer.cancelAllOwned()
    }

    @Synchronized
    internal fun render(
        owner: Any,
        controller: NotificationsController,
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
    ) {
        val binding = active ?: return
        fun current(): Boolean = active === binding && config.enabled && state.session == binding.session &&
            controller.notificationsState.value === state
        if (binding.owner !== owner || binding.controller !== controller || !current()) return
        renderer.render(state, config, presentation, binding.token, ::current)
    }

    @Synchronized
    internal fun open(token: String, chatId: Long, groupId: Int, maxId: Int, topicId: Long): NotificationOpenTarget? {
        val binding = active?.takeIf { it.token == token } ?: return null
        return binding.controller.notificationsState.value.openTarget(binding.session, groupId, maxId, chatId, topicId)
    }

    @Synchronized
    internal fun dismissLocal(token: String, groupId: Int, maxId: Int) {
        val binding = active?.takeIf { it.token == token } ?: return
        val current = binding.controller.notificationsState.value
        if (current.session != binding.session) return
        val valid = current.groups.singleOrNull { it.groupId == groupId }?.notices?.maxOfOrNull { it.id }
        if (valid != maxId) return
        renderer.dismissLocal(groupId, maxId)
    }

    companion object {
        @Volatile
        private var instance: AndroidNotificationRuntime? = null

        fun get(context: Context): AndroidNotificationRuntime =
            instance ?: synchronized(this) {
                instance ?: AndroidNotificationRuntime(context.applicationContext).also { instance = it }
            }
    }
}

/** Handles an immutable app-issued swipe token in this process only. Does not call TDLib. */
class NotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AndroidNotificationIntents.handleDismiss(context, intent)
    }
}
