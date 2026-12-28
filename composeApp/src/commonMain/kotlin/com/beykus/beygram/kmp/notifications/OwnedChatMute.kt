package com.beykus.beygram.kmp.notifications

import io.xbot.tdlib.api.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An unknown chat or inherited scope is not an unmuted chat. */
data class ChatMuteView(val muted: Boolean, val revision: Long, val profileAllowed: Boolean)
data class ChatMuteSnapshot(
    val owner: NotificationOwner? = null,
    val chats: Map<Long, ChatMuteView> = emptyMap(),
    val pending: Set<Long> = emptySet(),
)

interface ChatMuteGateway {
    val chatMuteSnapshot: StateFlow<ChatMuteSnapshot>
    suspend fun refreshMissingChatMutes(owner: NotificationOwner, chatIds: List<Long>, current: () -> Boolean)
    suspend fun refreshProfileMute(owner: NotificationOwner, chatId: Long, current: () -> Boolean)
    suspend fun changeChatMute(
        owner: NotificationOwner, chatId: Long, expected: ChatMuteView,
        fromProfile: Boolean, current: () -> Boolean,
    ): Result<Unit>
}

/**
 * UI projection of native chat/scope notification settings. The gateway holds its
 * identity lock for every method, including read ticket allocation and dispatch.
 * Existing foreground/background alert configuration is not changed by this view.
 * A later authoritative observation (even of the same value) fences an older read.
 */
internal class OwnedChatMuteController {
    private data class Fact(
        val settings: ChatNotificationSettings,
        val scope: ScopeKey?,
        val type: ChatType?,
        val profileAllowed: Boolean,
        val revision: Long,
    )
    private data class ScopeFact(val muteFor: Int, val revision: Long)
    internal data class Ticket(val owner: NotificationOwner, val sequence: Long)
    internal data class Before(
        val settings: ChatNotificationSettings,
        val chartype: ChatType,
        val scope: ScopeKey,
        val view: ChatMuteView,
    )
    private var sequence = 0L
    private var owner: NotificationOwner? = null
    private val facts = mutableMapOf<Long, Fact>()
    private val denied = mutableMapOf<Long, Long>()
    private val scopes = mutableMapOf<ScopeKey, ScopeFact>()
    private val pending = mutableMapOf<Long, Any>()
    /** Reservations belong to an exact owner and in-flight read, not a row
     * forever. A canceled mount must not consume the next mount's chance. */
    internal class MissingRead { val finished = CompletableDeferred<Boolean>() }
    internal data class ReadClaim(val read: MissingRead, val leader: Boolean)
    private val missingChats = mutableMapOf<Long, MissingRead>()
    private val missingScopes = mutableMapOf<ScopeKey, MissingRead>()
    private val deniedPrivateUsers = mutableSetOf<Long>()
    private val _snapshot = MutableStateFlow(ChatMuteSnapshot())
    val snapshot = _snapshot.asStateFlow()

    fun clear() {
        owner = null
        facts.clear()
        denied.clear()
        scopes.clear()
        pending.clear()
        // Wake joiners of retired reads; their owner gate prevents retargeting.
        missingChats.values.forEach { it.finished.complete(true) }
        missingScopes.values.forEach { it.finished.complete(true) }
        missingChats.clear()
        missingScopes.clear()
        deniedPrivateUsers.clear()
        _snapshot.value = ChatMuteSnapshot()
    }

    fun activate(value: NotificationOwner) {
        clear()
        owner = value
        publish()
    }

    fun ticket(value: NotificationOwner): Ticket? =
        if (owner == value && value.userId > 0L) Ticket(value, ++sequence) else null

    fun chatMetadataMissing(value: NotificationOwner, chatId: Long): Boolean =
        owner == value && chatId != 0L && facts[chatId]?.scope == null

    fun claimMissingChat(value: NotificationOwner, chatId: Long): ReadClaim? {
        if (!chatMetadataMissing(value, chatId)) return null
        missingChats[chatId]?.let { return ReadClaim(it, false) }
        if (missingChats.size >= MAX_MISSING_READS) return null
        return MissingRead().let { missingChats[chatId] = it; ReadClaim(it, true) }
    }

    fun finishMissingChat(value: NotificationOwner, chatId: Long, read: MissingRead, cancelled: Boolean) {
        if (owner == value && missingChats[chatId] === read) missingChats.remove(chatId)
        read.finished.complete(cancelled)
    }

    fun claimMissingScope(value: NotificationOwner, key: ScopeKey): ReadClaim? {
        if (owner != value || key in scopes) return null
        missingScopes[key]?.let { return ReadClaim(it, false) }
        return MissingRead().let { missingScopes[key] = it; ReadClaim(it, true) }
    }

    fun finishMissingScope(value: NotificationOwner, key: ScopeKey, read: MissingRead, cancelled: Boolean) {
        if (owner == value && missingScopes[key] === read) missingScopes.remove(key)
        read.finished.complete(cancelled)
    }

    fun observeChat(ticket: Ticket, requested: Long, chat: Chat) {
        if (owner != ticket.owner || requested == 0L || requested != chat.id ||
            chat.notificationSettings.muteFor < 0 ||
            ticket.sequence <= maxOf(facts[chat.id]?.revision ?: 0L, denied[chat.id] ?: 0L)) return
        if (chat.id !in facts && chat.id !in denied && facts.size + denied.size >= MAX_TRACKED_CHAT_MUTES) return
        denied.remove(chat.id)
        facts[chat.id] = Fact(chat.notificationSettings, scopeKeyOf(chat), chat.type,
            chat.profileMuteEligible(ticket.owner.userId) &&
                ((chat.type as? ChatTypePrivate)?.userId?.let { it !in deniedPrivateUsers } != false), ticket.sequence)
        publishChat(chat.id)
    }

    fun observeMissing(ticket: Ticket, chatId: Long) {
        if (owner != ticket.owner || chatId == 0L ||
            ticket.sequence <= maxOf(facts[chatId]?.revision ?: 0L, denied[chatId] ?: 0L)) return
        if (chatId !in facts && chatId !in denied && facts.size + denied.size >= MAX_TRACKED_CHAT_MUTES) return
        facts.remove(chatId)
        denied[chatId] = ticket.sequence
        publishChat(chatId)
    }

    fun observeScope(ticket: Ticket, key: ScopeKey, settings: ScopeNotificationSettings) {
        if (owner != ticket.owner || settings.muteFor < 0 ||
            ticket.sequence <= (scopes[key]?.revision ?: 0L)) return
        scopes[key] = ScopeFact(settings.muteFor, ticket.sequence)
        publishScope(key)
    }

    fun receive(value: NotificationOwner, update: Update) {
        if (owner != value) return
        when (update) {
            is UpdateNewChat -> ticket(value)?.let { observeChat(it, update.chat.id, update.chat) }
            is UpdateScopeNotificationSettings -> ticket(value)?.let {
                observeScope(it, scopeKeyOf(update.scope), update.notificationSettings)
            }
            is UpdateChatNotificationSettings -> {
                if (update.chatId == 0L || update.notificationSettings.muteFor < 0) return
                val old = facts[update.chatId]
                if (old == null && (update.chatId in denied || facts.size + denied.size >= MAX_TRACKED_CHAT_MUTES)) return
                facts[update.chatId] = Fact(update.notificationSettings, old?.scope, old?.type,
                    old?.profileAllowed == true, ++sequence)
                publishChat(update.chatId)
            }
            is UpdateChatHasProtectedContent -> {
                // A fresh full GetChat is required to re-enable a profile action
                // after a protection change. The independent list action remains.
                facts[update.chatId]?.let {
                    facts[update.chatId] = it.copy(profileAllowed = false, revision = ++sequence)
                    publishChat(update.chatId)
                }
            }
            is UpdateUser -> {
                // A denied role receipt belongs to the exact private peer;
                // never let a delayed older GetUser re-enable the profile action.
                if (!update.user.haveAccess || update.user.type is UserTypeDeleted || update.user.type is UserTypeBot) {
                    val affected = facts.filterValues { (it.type as? ChatTypePrivate)?.userId == update.user.id }.keys.toList()
                    if (affected.isNotEmpty()) deniedPrivateUsers.add(update.user.id)
                    affected.forEach { id ->
                        facts[id]?.let { facts[id] = it.copy(profileAllowed = false, revision = ++sequence) }
                        publishChat(id)
                    }
                } else if (update.user.type is UserTypeRegular) {
                    // A later available user receipt permits a fresh full Chat
                    // to re-attest the profile; do not restore by user alone.
                    deniedPrivateUsers.remove(update.user.id)
                }
            }
            is UpdateChatBlockList -> {
                facts[update.chatId]?.let {
                    facts[update.chatId] = it.copy(profileAllowed = false, revision = ++sequence)
                    publishChat(update.chatId)
                }
            }
            else -> Unit
        }
    }

    private fun view(fact: Fact): ChatMuteView? {
        val scope = fact.scope ?: return null
        val inherited = if (fact.settings.useDefaultMuteFor) scopes[scope] ?: return null else null
        val muted = effectiveMute(fact.settings, inherited?.muteFor) ?: return null
        return ChatMuteView(muted, maxOf(fact.revision, inherited?.revision ?: 0L), fact.profileAllowed)
    }

    fun before(value: NotificationOwner, chatId: Long): Before? {
        if (owner != value) return null
        val fact = facts[chatId] ?: return null
        return Before(fact.settings, fact.type ?: return null, fact.scope ?: return null, view(fact) ?: return null)
    }

    fun scope(value: NotificationOwner, chatId: Long): ScopeKey? =
        if (owner == value && facts[chatId]?.settings?.useDefaultMuteFor == true) facts[chatId]?.scope else null

    fun begin(value: NotificationOwner, chatId: Long, expected: ChatMuteView,
        fromProfile: Boolean, token: Any): Boolean {
        if (owner != value || chatId in pending || before(value, chatId)?.view != expected ||
            (fromProfile && !expected.profileAllowed)) return false
        pending[chatId] = token
        _snapshot.value = _snapshot.value.copy(pending = pending.keys.toSet())
        return true
    }

    fun reserved(value: NotificationOwner, chatId: Long, token: Any): Boolean =
        owner == value && pending[chatId] === token

    fun finish(value: NotificationOwner, chatId: Long, token: Any) {
        if (!reserved(value, chatId, token)) return
        pending.remove(chatId)
        _snapshot.value = _snapshot.value.copy(pending = pending.keys.toSet())
    }

    // Ack cannot establish mute. Only an authoritative post-dispatch chat
    // snapshot/update of the requested explicit setting can confirm it.
    fun confirmed(value: NotificationOwner, chatId: Long, desired: Boolean, since: Long): Boolean {
        if (owner != value) return false
        val fact = facts[chatId] ?: return false
        return fact.revision > since && !fact.settings.useDefaultMuteFor &&
            (fact.settings.muteFor > 0) == desired
    }

    private fun publishChat(chatId: Long) {
        val current = _snapshot.value
        val next = facts[chatId]?.let(::view)
        if (next != current.chats[chatId]) _snapshot.value = current.copy(chats =
            if (next == null) current.chats - chatId else current.chats + (chatId to next))
    }

    private fun publishScope(key: ScopeKey) {
        val current = _snapshot.value
        val next = current.chats.toMutableMap()
        for ((id, fact) in facts) if (fact.scope == key && fact.settings.useDefaultMuteFor) {
            val state = view(fact)
            if (state == null) next.remove(id) else next[id] = state
        }
        if (next != current.chats) _snapshot.value = current.copy(chats = next)
    }

    private fun publish() {
        _snapshot.value = ChatMuteSnapshot(owner, facts.mapNotNull { (id, fact) ->
            view(fact)?.let { id to it }
        }.toMap(), pending.keys.toSet())
    }

    private companion object {
        const val MAX_TRACKED_CHAT_MUTES = 5_000
        const val MAX_MISSING_READS = 64
    }
}

private fun Chat.profileMuteEligible(owner: Long): Boolean =
    !hasProtectedContent && blockList == null && when (val t = type) {
        is ChatTypePrivate -> t.userId > 0 && t.userId != owner
        is ChatTypeBasicGroup, is ChatTypeSupergroup -> true
        else -> false
    }
