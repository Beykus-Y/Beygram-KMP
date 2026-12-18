package com.beykus.beygram.kmp.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class AndroidNotificationRuntime private constructor(private val context: Context) {
    val preferences = AndroidNotificationPreferencesStore(context)
    private val renderer = AndroidNotificationRenderer(context, preferences)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val secondaryPreferences = ConcurrentHashMap<String, AndroidNotificationPreferencesStore>()
    private val invalidations = MutableStateFlow(0L)

    @Volatile
    private var controller: NotificationsController? = null

    fun preferencesForAccount(accountId: String): AndroidNotificationPreferencesStore =
        if (accountId == "legacy") preferences
        else secondaryPreferences.computeIfAbsent(accountId) {
            AndroidNotificationPreferencesStore(context, it)
        }

    fun attachController(controller: NotificationsController) {
        this.controller = controller
    }

    fun render(
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
        authorized: Boolean,
    ) {
        preferences.authorized = authorized
        renderer.render(state, config, presentation, authorized)
    }

    fun dismiss(accountId: String, groupId: Int, maxId: Int) {
        if (!isValidNotificationAccountId(accountId) || groupId <= 0 || maxId <= 0) return
        val prefs = preferencesForAccount(accountId)
        prefs.dismiss(groupId, maxId)
        renderer.cancelGroup(groupId)
        invalidations.update { it + 1 }
        val active = controller ?: return
        scope.launch {
            if (active.dismissNotificationGroup(groupId, maxId).isSuccess) {
                prefs.acknowledge(groupId, maxId)
            }
        }
    }

    fun reply(
        accountId: String,
        chatId: Long,
        groupId: Int,
        maxId: Int,
        replyToMessageId: Long,
        topicId: Long,
        text: String,
        session: String,
        finished: () -> Unit,
    ) {
        scope.launch {
            try {
                if (chatId == 0L || groupId <= 0 || maxId <= 0 || text.isBlank()) return@launch
                val prefs = preferencesForAccount(accountId)
                if (!prefs.authorized || prefs.replyToken() != session) return@launch
                val active = controller ?: return@launch
                val res = active.replyFromNotification(chatId, text, replyToMessageId, topicId)
                if (res.isSuccess) {
                    dismiss(accountId, groupId, maxId)
                } else {
                    renderer.markReplyFailed(groupId, maxId)
                    invalidations.update { it + 1 }
                }
            } finally {
                finished()
            }
        }
    }

    fun cancelAll() {
        renderer.cancelAllOwned()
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

class NotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidNotificationIntents.DISMISS) return
        val accountId = AndroidNotificationIntents.accountForDismissIntent(intent) ?: return
        val group = intent.getIntExtra(AndroidNotificationIntents.GROUP_ID, 0)
        val newest = intent.getIntExtra(AndroidNotificationIntents.MAX_ID, 0)
        AndroidNotificationRuntime.get(context).dismiss(accountId, group, newest)
    }
}

class NotificationReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidNotificationIntents.REPLY) return
        val accountId = AndroidNotificationIntents.replyAccount(intent) ?: return
        val session = AndroidNotificationIntents.replySession(context, intent, accountId) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(AndroidNotificationIntents.REPLY_TEXT)
            ?.toString()
            ?: ""
        val pending = goAsync()
        AndroidNotificationRuntime.get(context).reply(
            accountId = accountId,
            chatId = intent.getLongExtra(AndroidNotificationIntents.CHAT_ID, 0L),
            groupId = intent.getIntExtra(AndroidNotificationIntents.GROUP_ID, 0),
            maxId = intent.getIntExtra(AndroidNotificationIntents.MAX_ID, 0),
            replyToMessageId = intent.getLongExtra(AndroidNotificationIntents.REPLY_TO, 0L),
            topicId = intent.getLongExtra(AndroidNotificationIntents.TOPIC, 0L),
            text = text,
            session = session,
            finished = { pending.finish() },
        )
    }
}
