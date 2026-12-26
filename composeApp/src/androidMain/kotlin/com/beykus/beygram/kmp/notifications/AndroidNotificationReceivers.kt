package com.beykus.beygram.kmp.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.beykus.beygram.kmp.Telegram
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val REPLY_TIMEOUT_MS = 7_000L

class AndroidNotificationRuntime private constructor(private val context: Context) {
    val preferences = AndroidNotificationPreferencesStore(context)
    private val renderer = AndroidNotificationRenderer(context, preferences)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val secondaryPreferences = ConcurrentHashMap<String, AndroidNotificationPreferencesStore>()
    private val invalidations = MutableStateFlow(0L)

    @Volatile
    private var controller: NotificationsController? = null
    private var lastController: WeakReference<NotificationsController>? = null
    @Volatile
    private var lastAuthEpoch: Long? = null

    /** Check the live gateway as well as Compose's observed snapshot. */
    private fun identityHeld(active: NotificationsController? = controller): Boolean =
        active?.notificationIdentityVerified?.value == false ||
            (active as? Telegram)?.authEpoch?.value?.let { it != lastAuthEpoch } == true

    fun preferencesForAccount(accountId: String): AndroidNotificationPreferencesStore =
        if (accountId == "legacy") preferences
        else secondaryPreferences.computeIfAbsent(accountId) {
            preferences.registerAccount(it)
            AndroidNotificationPreferencesStore(context, it)
        }

    @Synchronized
    fun attachController(controller: NotificationsController, authEpoch: Long) {
        val changedSession = lastAuthEpoch != null &&
            (lastAuthEpoch != authEpoch || lastController?.get() !== controller)
        if (changedSession) {
            // Invalidate native notifications and reply tokens even if Ready never changed.
            preferences.authorized = false
            renderer.cancelAllOwned()
        }
        lastController = WeakReference(controller)
        lastAuthEpoch = authEpoch
        this.controller = controller
        flushQueuedReplies(controller, authEpoch)
    }

    @Synchronized
    fun detachController(controller: NotificationsController? = null, authEpoch: Long? = null) {
        if ((controller == null || this.controller === controller) &&
            (authEpoch == null || lastAuthEpoch == authEpoch)
        ) {
            this.controller = null
        }
    }

    private fun flushQueuedReplies(active: NotificationsController, authEpoch: Long) {
        scope.launch {
            val accounts = listOf("legacy") + preferences.knownAccounts()
            for (accountId in accounts) {
                val prefs = preferencesForAccount(accountId)
                if (!prefs.authorized) {
                    prefs.queuedReplies().forEach { prefs.removeQueuedReply(it.id) }
                    continue
                }
                for (queued in prefs.queuedReplies()) {
                    if (controller !== active || lastAuthEpoch != authEpoch || identityHeld(active)) return@launch
                    if (prefs.replyToken() != queued.session) {
                        prefs.removeQueuedReply(queued.id)
                        continue
                    }
                    val result = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                        active.replyFromNotification(
                            queued.chatId,
                            queued.text,
                            queued.replyToMessageId,
                            queued.topicId,
                        )
                    }
                    prefs.removeQueuedReply(queued.id)
                    if (result?.isSuccess == true) {
                        dismiss(accountId, queued.groupId, queued.maxId)
                    } else {
                        renderer.markReplyFailed(queued.groupId, queued.maxId)
                        invalidations.update { it + 1 }
                    }
                }
            }
        }
    }

    fun render(
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
        authorized: Boolean,
        identityVerified: Boolean = true,
        authEpoch: Long? = null,
    ) {
        if (authEpoch != null && authEpoch != lastAuthEpoch) return
        if (authorized && (!identityVerified || identityHeld())) {
            // A temporary GetMe hold only withdraws native content. It must not
            // rotate the session token or reset handled/dismissed alert counters.
            renderer.cancelAllOwned(clearReplyFailures = false)
            return
        }
        preferences.authorized = authorized
        renderer.render(state, config, presentation, authorized)
    }

    fun dismiss(accountId: String, groupId: Int, maxId: Int) {
        if (!isValidNotificationAccountId(accountId) || groupId <= 0 || maxId <= 0 || identityHeld()) return
        val prefs = preferencesForAccount(accountId)
        prefs.dismiss(groupId, maxId)
        renderer.cancelGroup(groupId)
        invalidations.update { it + 1 }
        val active = controller ?: return
        scope.launch {
            if (!identityHeld(active) && active.dismissNotificationGroup(groupId, maxId).isSuccess) {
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
        val completed = AtomicBoolean(false)
        val finishOnce = {
            if (completed.compareAndSet(false, true)) finished()
        }
        scope.launch {
            try {
                withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                    if (chatId == 0L || groupId <= 0 || maxId <= 0 || text.isBlank()) return@withTimeoutOrNull
                    val prefs = preferencesForAccount(accountId)
                    if (!prefs.authorized || prefs.replyToken() != session || identityHeld()) return@withTimeoutOrNull
                    val active = controller
                    if (active == null) {
                        // The process may have been restarted for this broadcast; keep the reply for attachController.
                        prefs.queueReply(
                            QueuedNotificationReply(
                                id = UUID.randomUUID().toString(),
                                chatId = chatId,
                                groupId = groupId,
                                maxId = maxId,
                                replyToMessageId = replyToMessageId,
                                topicId = topicId,
                                text = text,
                                session = session,
                            )
                        )
                        return@withTimeoutOrNull
                    }
                    val res = active.replyFromNotification(chatId, text, replyToMessageId, topicId)
                    if (res.isSuccess) {
                        dismiss(accountId, groupId, maxId)
                    } else {
                        renderer.markReplyFailed(groupId, maxId)
                        invalidations.update { it + 1 }
                    }
                }
            } finally {
                finishOnce()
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
        if (!AndroidNotificationIntents.valid(context, intent)) return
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
