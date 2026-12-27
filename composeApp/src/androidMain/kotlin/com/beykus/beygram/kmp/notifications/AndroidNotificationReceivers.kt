package com.beykus.beygram.kmp.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.asStateFlow

private const val REPLY_TIMEOUT_MS = 7_000L

class AndroidNotificationRuntime private constructor(private val context: Context) {
    val preferences = AndroidNotificationPreferencesStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val secondaryPreferences = ConcurrentHashMap<String, AndroidNotificationPreferencesStore>()
    private val renderers = ConcurrentHashMap<String,AndroidNotificationRenderer>()
    private val invalidations = MutableStateFlow(0L)
    val revision = invalidations.asStateFlow()
    private val bindingChanges = MutableStateFlow(0L)
    val ownerBindingRevision = bindingChanges.asStateFlow()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private class Binding(val controller: NotificationsController,val epoch: Long,val accountId: String,val store: AndroidNotificationPreferencesStore,
        val hostToken: Any?, val hostCurrent: () -> Boolean)
    @Volatile private var binding: Binding? = null
    private val lastBindings = mutableMapOf<String,Pair<WeakReference<NotificationsController>,Long>>()

    init { scope.launch {
        for (ignored in wake) {
            try { flushActive() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* isolate failed storage/native operation; no secret logging */ }
        }
    } }

    fun preferencesForAccount(accountId: String): AndroidNotificationPreferencesStore {
        require(isValidNotificationAccountId(accountId))
        return if (accountId == "legacy") preferences else secondaryPreferences.computeIfAbsent(accountId) {
            preferences.registerAccount(it)
            AndroidNotificationPreferencesStore(context,it)
        }
    }

    internal fun existingPreferencesForAccount(accountId: String): AndroidNotificationPreferencesStore? = when {
        !isValidNotificationAccountId(accountId) -> null
        accountId == "legacy" -> preferences
        else -> secondaryPreferences[accountId] ?: if (accountId in preferences.knownAccounts()) preferencesForAccount(accountId) else null
    }

    private fun renderer(accountId: String) = renderers.computeIfAbsent(accountId) {
        AndroidNotificationRenderer(context,preferencesForAccount(it),it)
    }

    private fun liveOwner(active: Binding): NotificationOwner? {
        if (binding !== active || !active.hostCurrent() || active.controller.notificationIdentityVerified?.value != true ||
            active.controller.notificationSessionRetired?.value == true) return null
        return active.controller.notificationOwner?.value?.takeIf { it.userId > 0L && it.authEpoch == active.epoch && active.controller.notificationOwnerCurrent(it) }
    }

    private fun current(active: Binding,owner: NotificationOwner,stored: StoredNotificationSession): Boolean =
        liveOwner(active) == owner && active.store.currentSession() == stored

    /** Shared final gate for generic trigger alerts: no native call or disk IO.
     * The current Android host is legacy; future hosts must pass their exact slot. */
    fun isActiveNotificationOwner(controller: NotificationsController,owner: NotificationOwner,accountId: String = "legacy",hostToken: Any? = null): Boolean {
        val active = binding ?: return false
        if (active.controller !== controller || active.accountId != accountId || active.epoch != owner.authEpoch ||
            (hostToken != null && active.hostToken !== hostToken)) return false
        val stored = active.store.currentSession() ?: return false
        return stored.owner == owner.userId && current(active,owner,stored) && binding === active
    }

    @Synchronized
    private fun establish(active: Binding): Pair<NotificationOwner,StoredNotificationSession>? {
        if (binding !== active) return null
        val owner = liveOwner(active) ?: return null
        val prefs = active.store
        val previous = prefs.currentSession()
        if (previous?.owner != owner.userId) renderer(active.accountId).cancelAllOwned()
        val stored = prefs.bindVerifiedOwner(owner.userId) ?: return null
        val proof = (owner to stored).takeIf { current(active,owner,stored) }
        if (proof != null && previous != stored) bindingChanges.update { it+1 }
        return proof
    }

    @Synchronized
    fun attachController(controller: NotificationsController,authEpoch: Long,accountId: String = "legacy",
        hostToken: Any? = null, hostCurrent: () -> Boolean = { true }) {
        require(isValidNotificationAccountId(accountId))
        if (!hostCurrent()) return
        val prior = binding
        // The tokenless compatibility path cannot replace a live designated host.
        if (hostToken == null && prior != null && prior.hostToken != null && prior.hostCurrent()) return
        if (prior != null && prior.controller === controller && prior.epoch == authEpoch && prior.accountId == accountId && prior.hostToken === hostToken) {
            establish(prior); wake.trySend(Unit); return
        }
        // Withdraw only this old renderer; never retire another account's preferences/queue.
        prior?.let { renderer(it.accountId).cancelAllOwned(clearReplyFailures=false) }
        val last = lastBindings[accountId]
        val prefs = preferencesForAccount(accountId)
        if (last != null && last.first.get() === controller && last.second != authEpoch) {
            prefs.authorized = false // A changed auth epoch of this actual gateway is not a switch.
            renderer(accountId).cancelAllOwned()
        }
        val next = Binding(controller,authEpoch,accountId,prefs,hostToken,hostCurrent)
        lastBindings[accountId] = WeakReference(controller) to authEpoch
        binding = next
        bindingChanges.update { it+1 }
        establish(next)
        wake.trySend(Unit)
    }

    @Synchronized
    fun detachController(controller: NotificationsController? = null,authEpoch: Long? = null,accountId: String = "legacy",hostToken: Any? = null) {
        val active = binding ?: return
        if (active.accountId == accountId && active.hostToken === hostToken && (controller == null || active.controller === controller) &&
            (authEpoch == null || active.epoch == authEpoch)) {
            binding = null
            bindingChanges.update { it+1 }
            renderer(accountId).cancelAllOwned(clearReplyFailures=false)
        }
    }

    private suspend fun flushActive() {
        val active = binding ?: return
        val (owner,stored) = establish(active) ?: return
        val prefs = active.store
        // No iteration over registered accounts: the outbox belongs to one exact binding.
        for (queued in prefs.queuedReplies()) {
            if (!current(active,owner,stored)) return
            if (queued.owner != owner.userId || queued.session != stored.replyToken) continue
            // Claim durably before dispatch. If the native gate rejects before
            // dispatch, put it back unchanged; unknown delivery is never retried.
            val claimed = synchronized(this) {
                current(active,owner,stored) && prefs.removeQueuedReply(queued.id)
            }
            if (!claimed) continue
            val attempted = AtomicBoolean(false)
            val result = try { withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                active.controller.replyOwnedNotification(owner,queued.chatId,queued.text,queued.replyToMessageId,queued.topicId) {
                    current(active,owner,stored).also { if (it) attempted.set(true) }
                }
            } } catch (e: CancellationException) { throw e }
            catch (_: Exception) { OwnedNotificationResult.FailedOrAmbiguous }
            synchronized(this) {
                if (result == OwnedNotificationResult.NotDispatched || !attempted.get()) {
                    if (prefs.currentSession() == stored) prefs.restoreClaimedReply(queued)
                    return
                }
                if (prefs.currentSession() != stored) return
                if (result == OwnedNotificationResult.Accepted) {
                    prefs.dismiss(queued.groupId,queued.maxId)
                    renderer(active.accountId).cancelGroup(queued.groupId)
                } else if (current(active,owner,stored)) {
                    renderer(active.accountId).markReplyFailed(queued.groupId,queued.maxId)
                }
                invalidations.update { it+1 }
            }
        }
        for ((group,maxId) in prefs.pendingDismissals()) {
            if (!current(active,owner,stored)) return
            val result = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                active.controller.dismissOwnedNotification(owner,group,maxId) { current(active,owner,stored) }
            }
            synchronized(this) {
                if (result == OwnedNotificationResult.Accepted && prefs.currentSession() == stored)
                    prefs.acknowledge(group,maxId)
            }
            if (result == OwnedNotificationResult.NotDispatched) return
        }
    }

    @Synchronized
    fun render(
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
        authorized: Boolean,
        identityVerified: Boolean = true,
        authEpoch: Long? = null,
        controller: NotificationsController? = null,
        accountId: String = "legacy",
        expectedOwner: NotificationOwner? = null,
        hostToken: Any? = null,
    ) {
        val active = binding ?: return
        if (active.accountId != accountId || active.controller !== controller || authEpoch != active.epoch ||
            active.hostToken !== hostToken || !active.hostCurrent()) return
        val renderer = renderer(accountId)
        if (active.controller.notificationSessionRetired?.value == true) {
            val prefs = preferencesForAccount(accountId)
            if (prefs.authorized) prefs.authorized = false
            renderer.cancelAllOwned()
            return
        }
        val proof = if (authorized && identityVerified && expectedOwner != null && liveOwner(active) == expectedOwner) establish(active) else null
        if (proof == null) {
            // Before GetMe, a cached authorization flag is not an identity. A
            // temporary hold withdraws content without rotating or clearing the outbox.
            renderer.cancelAllOwned(clearReplyFailures=false)
            return
        }
        val (owner,stored) = proof
        renderer.render(state,config,presentation,true) { current(active,owner,stored) }
        wake.trySend(Unit)
    }

    /** Active opens require positive current GetMe, not just an old persisted token. */
    @Synchronized
    internal fun openOwner(accountId: String,token: String): NotificationOwner? {
        val active = binding ?: return null
        if (active.accountId != accountId) return null
        val owner = liveOwner(active) ?: return null
        val stored = active.store.currentSession() ?: return null
        return owner.takeIf { stored.owner == owner.userId && stored.intentToken == token && current(active,owner,stored) }
    }

    @Synchronized
    fun dismiss(accountId: String,groupId: Int,maxId: Int,token: String? = null) {
        if (!isValidNotificationAccountId(accountId) || groupId <= 0 || maxId <= 0 || token == null) return
        val prefs = existingPreferencesForAccount(accountId) ?: return
        val stored = prefs.currentSession() ?: return
        if (stored.intentToken != token) return
        val active = binding
        // Cold/inactive dismissals only enter their own account's outbox. A
        // temporarily held active account cannot accept stale live actions.
        if (active?.accountId == accountId && liveOwner(active)?.userId != stored.owner) return
        if (!prefs.dismiss(groupId,maxId)) return
        renderer(accountId).cancelGroup(groupId)
        invalidations.update { it+1 }
        wake.trySend(Unit)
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
        // No native IO on the BroadcastReceiver thread; queue only the matching
        // durable account/session. Inactive account queues are left untouched.
        scope.launch {
            try {
                synchronized(this@AndroidNotificationRuntime) {
                    if (!isValidNotificationAccountId(accountId) || chatId == 0L || groupId <= 0 || maxId <= 0 ||
                        text.isBlank() || text.length > 4096 || topicId !in 0L..Int.MAX_VALUE.toLong()) return@synchronized
                    val prefs = existingPreferencesForAccount(accountId) ?: return@synchronized
                    val stored = prefs.currentSession() ?: return@synchronized
                    if (stored.replyToken != session) return@synchronized
                    val active = binding
                    if (active?.accountId == accountId && liveOwner(active)?.userId != stored.owner) return@synchronized
                    if (prefs.queueReply(QueuedNotificationReply(UUID.randomUUID().toString(),chatId,groupId,maxId,
                            replyToMessageId,topicId,text,session,stored.owner))) wake.trySend(Unit)
                    else { renderer(accountId).markReplyFailed(groupId,maxId); invalidations.update { it+1 } }
                }
            } finally { finished() }
        }
    }

    @Synchronized
    fun cancelAll() {
        binding?.let { renderer(it.accountId).cancelAllOwned() }
    }

    companion object {
        @Volatile private var instance: AndroidNotificationRuntime? = null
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
        AndroidNotificationRuntime.get(context).dismiss(accountId, group, newest, AndroidNotificationIntents.intentToken(intent))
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
