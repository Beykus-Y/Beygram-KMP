package com.beykus.beygram.kmp.notifications

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** Probe changes do not erase same-account denial history. Client/epoch/media generation do. */
internal class TriggerNativeScope(val client: TdClient,val account: Long,val epoch: Long,val generation: Long) {
    override fun equals(other: Any?): Boolean = other is TriggerNativeScope &&
        client === other.client && account == other.account && epoch == other.epoch && generation == other.generation
    override fun hashCode(): Int = 31 * (31 * (31 * client.hashCode() + account.hashCode()) + epoch.hashCode()) + generation.hashCode()
}

/** Receipt-time mode authority. Invalid/expired relative durations are never
 * refreshed from older cache metadata. Inherit is a selection, not an unmute. */
internal enum class TriggerMuteMode { Individual, Unmuted, Inherit }
internal data class TriggerMuteProof(val mode: TriggerMuteMode,val receipt: Long,val observedMonoMs: Long,val muteFor: Int) {
    fun permitsDate(date: Long): Boolean = date > receipt
    fun window(): TriggerMuteWindow? {
        val durationMs = muteFor.toLong()*1000L
        if (mode != TriggerMuteMode.Individual || muteFor <= 0 || receipt <= 0 ||
            receipt > Long.MAX_VALUE-muteFor.toLong() || observedMonoMs > Long.MAX_VALUE-durationMs) return null
        return TriggerMuteWindow(receipt+muteFor,observedMonoMs+durationMs)
    }
}
internal data class TriggerMuteWindow(val wallUntil: Long,val monoUntil: Long) {
    fun current(wall: Long,mono: Long): Boolean = wall < wallUntil && mono < monoUntil
    fun intersect(other: TriggerMuteWindow) = TriggerMuteWindow(minOf(wallUntil,other.wallUntil),minOf(monoUntil,other.monoUntil))
}

/** Receives actual UpdateNewMessage events, not TDLib notification groups (muted chats are silent).
 * Metadata probes are bounded and use the exact ingress client; no read/presence API is sent.
 */
internal class TdTriggerWords(
    private val session: TriggerWordsSession,
    private val scope: CoroutineScope,
    private val nowSeconds: () -> Long,
    private val liveIdentity: (TdClient) -> TriggerIdentity?,
    private val privacyRevision: (Long,Long) -> Long,
    private val allowed: (Long,Long) -> Boolean,
    private val presentation: () -> NotificationPresentation,
    private val commitUnderAuthority: suspend (TriggerNativeScope,TriggerIdentity,() -> Unit) -> Unit,
    private val onChatPrivacyDenied: (TriggerNativeScope, TriggerIdentity, Chat) -> Unit,
) {
    constructor(
        session: TriggerWordsSession, scope: CoroutineScope, nowSeconds: () -> Long,
        liveIdentity: (TdClient) -> TriggerIdentity?, privacyRevision: (Long,Long) -> Long,
        allowed: (Long,Long) -> Boolean, presentation: () -> NotificationPresentation,
        commitUnderAuthority: suspend (TriggerNativeScope,TriggerIdentity,() -> Unit) -> Unit,
    ) : this(session, scope, nowSeconds, liveIdentity, privacyRevision, allowed, presentation,
        commitUnderAuthority, { _, _, _ -> })
    private data class Invalidation(val serial: Long,val chat: Long?,val messages: Set<Long>? = null) {
        fun affects(chatId: Long,messageId: Long): Boolean =
            chat == null || (chat == chatId && (messages == null || messageId in messages))
    }
    private data class InvalidationLedger(
        val serial: Long = 0,val floor: Long = 0,val events: List<Invalidation> = emptyList(),
        val scope: TriggerNativeScope? = null,
        val deniedMessages: Map<TriggerMessageKey,Long> = emptyMap(),
        val deniedChats: Map<Long,Int> = emptyMap(),
        val chatMutes: Map<Long,TriggerMuteProof> = emptyMap(),
        val scopeMutes: Map<NotificationSettingsScope,TriggerMuteProof> = emptyMap(),
        val clearedChatFloors: Map<Long,Long> = emptyMap(),
        val blockedUntilScopeReset: Boolean = false,
        val replayFloor: Long = -1,
        val quarantineUntil: Long = -1,
    )
    private val ledger = MutableStateFlow(InvalidationLedger())
    private val changes = MutableStateFlow(0L)
    val metadataChanges = changes.asStateFlow()
    private val probes = Semaphore(4)
    private val monotonicOrigin = TimeSource.Monotonic.markNow()
    private fun monoMs() = monotonicOrigin.elapsedNow().inWholeMilliseconds

    private fun metadataCurrent(stamp: Long,native: TriggerNativeScope,chat: Long,message: Long,date: Long): Boolean {
        val current = ledger.value
        val now = nowSeconds()
        val denied = current.deniedMessages[TriggerMessageKey(chat,message)]
        val chatMute = current.chatMutes[chat]
        val modeAllows = chatMute == null || (chatMute.permitsDate(date) && when (chatMute.mode) {
            TriggerMuteMode.Unmuted -> false
            TriggerMuteMode.Inherit -> true
            TriggerMuteMode.Individual -> chatMute.window()?.current(now,monoMs()) == true
        })
        return current.scope == native && modeAllows && stamp >= current.floor && stamp <= current.serial &&
            !current.blockedUntilScopeReset && chat !in current.deniedChats &&
            now > current.quarantineUntil && date > current.replayFloor &&
            date > (current.clearedChatFloors[chat] ?: -1L) &&
            (denied == null || (now >= denied && now-denied > TRIGGER_MAX_AGE_SECONDS)) &&
            current.events.none { it.serial > stamp && it.affects(chat,message) }
    }

    fun observesReceipt(update: Update): Boolean = update is UpdateNewMessage || when (update) {
        is UpdateScopeNotificationSettings, is UpdateChatNotificationSettings,
        is UpdateChatHasProtectedContent, is UpdateChatMessageAutoDeleteTime, is UpdateNewChat,
        is UpdateMessageEphemeralContent, is UpdateMessageContent, is UpdateMessageEdited -> true
        is UpdateDeleteMessages -> !update.fromCache
        else -> false
    }

    private fun eventTarget(update: Update): Pair<Long?,Set<Long>?>? = when (update) {
        is UpdateScopeNotificationSettings, is UpdateAuthorizationState -> null to null
        is UpdateChatNotificationSettings -> update.chatId to null
        is UpdateChatHasProtectedContent -> update.chatId to null
        is UpdateChatMessageAutoDeleteTime -> update.chatId to null
        is UpdateNewChat -> update.chat.id to null
        is UpdateNewMessage -> update.message.takeIf { it.id > 0L && it.chatId != 0L &&
            (!it.canEnterGhostArchive() || it.autoDeleteIn != 0.0 || it.selfDestructIn != 0.0) }
            ?.let { it.chatId to setOf(it.id) }
        is UpdateMessageEphemeralContent -> update.chatId to setOf(update.messageId)
        is UpdateMessageContent -> update.chatId to setOf(update.messageId)
        is UpdateMessageEdited -> update.chatId to setOf(update.messageId)
        is UpdateDeleteMessages -> if (!update.fromCache) {
            update.chatId to update.messageIds.takeIf { it.size <= 512 }?.toSet()
        } else null
        else -> null
    }

    private fun InvalidationLedger.append(chat: Long?,messages: Set<Long>?): InvalidationLedger {
        val next = serial+1
        val all = events + Invalidation(next,chat,messages)
        val dropped = all.size - 256
        return copy(serial=next,floor=if (dropped>0) all[dropped-1].serial else floor,events=all.takeLast(256))
    }

    private fun InvalidationLedger.withChatFlag(chat: Long,flag: Int,denied: Boolean): InvalidationLedger {
        val previous = deniedChats[chat] ?: 0
        val next = if (denied) previous or flag else previous and flag.inv()
        if (next == previous) return this
        if (next == 0) {
            // Explicit unprotection admits new messages, not stale messages
            // received while the chat was protected.
            val now = nowSeconds()
            val retained = clearedChatFloors.filterValues { at -> now < at || now-at <= TRIGGER_MAX_AGE_SECONDS }
            if (chat !in retained && retained.size >= MAX_CHAT_DENIALS) return copy(
                deniedChats=deniedChats-chat,clearedChatFloors=retained,
                replayFloor=maxOf(replayFloor,now),quarantineUntil=maxOf(quarantineUntil,quarantineEnd(now)),
            )
            return copy(deniedChats=deniedChats-chat,clearedChatFloors=retained+(chat to maxOf(retained[chat] ?: now,now)))
        }
        if (chat !in deniedChats && deniedChats.size >= MAX_CHAT_DENIALS) return copy(blockedUntilScopeReset=true)
        return copy(deniedChats=deniedChats+(chat to next))
    }

    /** Never evict a live mode or let stale GetChat reset an expired/muted/unmuted proof.
     * Overflow closes this native scope rather than forgetting authoritative facts. */
    private fun InvalidationLedger.withChatMute(chat: Long,proof: TriggerMuteProof): InvalidationLedger {
        if (chat !in chatMutes && chatMutes.size >= MAX_CHAT_DENIALS) return copy(blockedUntilScopeReset=true)
        val floor = maxOf(proof.receipt,chatMutes[chat]?.receipt ?: proof.receipt)
        // On wall-clock rollback do not move the age floor forward as a duration origin.
        // Mark positive evidence expired until a future authoritative receipt can establish it.
        val next = if (floor != proof.receipt) proof.copy(receipt=floor,muteFor=0) else proof
        return copy(chatMutes=chatMutes+(chat to next))
    }

    private fun InvalidationLedger.withScopeMute(settingScope: NotificationSettingsScope,proof: TriggerMuteProof): InvalidationLedger {
        val floor = maxOf(proof.receipt,scopeMutes[settingScope]?.receipt ?: proof.receipt)
        val next = if (floor != proof.receipt) proof.copy(receipt=floor,muteFor=0) else proof
        return copy(scopeMutes=scopeMutes+(settingScope to next))
    }

    private fun modeProof(inherited: Boolean,muteFor: Int,now: Long,mono: Long) =
        TriggerMuteProof(if (inherited) TriggerMuteMode.Inherit else if (muteFor>0) TriggerMuteMode.Individual else TriggerMuteMode.Unmuted,
            now,mono,muteFor)

    private fun chatScope(chat: Chat): NotificationSettingsScope? = when (val type = chat.type) {
        is ChatTypePrivate -> NotificationSettingsScopePrivateChats
        is ChatTypeBasicGroup -> NotificationSettingsScopeGroupChats
        is ChatTypeSupergroup -> if (type.isChannel) NotificationSettingsScopeChannelChats else NotificationSettingsScopeGroupChats
        is ChatTypeSecret -> null
    }


    /** Establish the ledger as soon as GetMe positively verifies this scope,
     * before any duplicate Ready can suspend its ownership. */
    fun activate(native: TriggerNativeScope) {
        val next = ledger.updateAndGet { old ->
            if (old.scope == native) old else InvalidationLedger(
                serial=old.serial+1,floor=old.serial+1,scope=native,
            )
        }
        changes.update { maxOf(it,next.serial) }
    }

    private fun InvalidationLedger.withNegativeChat(chat: Chat): InvalidationLedger {
        var next = this
        if (chat.hasProtectedContent) next = next.withChatFlag(chat.id,PROTECTED,true)
        if (chat.messageAutoDeleteTime != 0) next = next.withChatFlag(chat.id,TTL,true)
        if (chat.type is ChatTypeSecret) next = next.withChatFlag(chat.id,SECRET,true)
        return next
    }

    private fun quarantineEnd(now: Long) =
        if (now > Long.MAX_VALUE-TRIGGER_MAX_AGE_SECONDS) Long.MAX_VALUE else now+TRIGGER_MAX_AGE_SECONDS

    private fun InvalidationLedger.denyMessages(chat: Long,ids: Set<Long>?,now: Long): InvalidationLedger {
        val retained = deniedMessages.filterValues { at -> now < at || now-at <= TRIGGER_MAX_AGE_SECONDS }
        if (ids == null || ids.size > MAX_MESSAGE_DENIALS) return copy(
            deniedMessages=retained,replayFloor=maxOf(replayFloor,now),
            quarantineUntil=maxOf(quarantineUntil,quarantineEnd(now)),
        )
        val additional = ids.map { TriggerMessageKey(chat,it) }.filter { it !in retained }
        if (retained.size + additional.size > MAX_MESSAGE_DENIALS) return copy(
            deniedMessages=retained,replayFloor=maxOf(replayFloor,now),
            quarantineUntil=maxOf(quarantineUntil,quarantineEnd(now)),
        )
        return copy(deniedMessages=retained+ids.associate { id ->
            val key = TriggerMessageKey(chat,id)
            key to maxOf(retained[key] ?: now,now)
        })
    }

    /** Gateway calls under its short identity lock, before any native await.
     * Unverified facts do not become another account's facts. If the same owner
     * returns, an ambiguous hold closes recent replay, and privacy/mute events
     * during that hold conservatively quarantine the recent window.
     */
    fun observeReceipt(source: TdClient,native: TriggerNativeScope?,epoch: Long,generation: Long,update: Update): Long? {
        if (native != null && (native.client !== source || native.epoch != epoch || native.generation != generation)) return null
        val target = eventTarget(update)
        val now = nowSeconds()
        val mono = monoMs()
        val next = ledger.updateAndGet { old ->
            if (native == null) {
                val prior = old.scope
                if (prior == null || prior.client !== source || prior.epoch != epoch ||
                    prior.generation != generation || (target == null && update !is UpdateNewMessage)) old else {
                    val held = old.append(null,null).copy(replayFloor=maxOf(old.replayFloor,now))
                    val ambiguousChatDenial = when (update) {
                        is UpdateChatHasProtectedContent -> update.hasProtectedContent
                        is UpdateChatMessageAutoDeleteTime -> update.messageAutoDeleteTime != 0
                        is UpdateNewChat -> !update.chat.canEnterGhostArchive()
                        // Even a positive update can shorten an already-proven mute.
                        is UpdateChatNotificationSettings, is UpdateScopeNotificationSettings -> true
                        else -> false
                    }
                    // An unverified protective chat fact has no safe owner/chat
                    // attribution and may outlast the recent window. Close the prior
                    // same-owner scope until reset without assigning its specific ID.
                    if (ambiguousChatDenial) held.copy(blockedUntilScopeReset=true)
                    else if (update is UpdateAuthorizationState || (update is UpdateNewMessage && target == null)) held
                    else held.copy(quarantineUntil=maxOf(held.quarantineUntil,quarantineEnd(now)))
                }
            } else {
                val base = if (old.scope == native) old else InvalidationLedger(
                    serial=old.serial+1,floor=old.serial+1,scope=native,
                )
                if (target == null) base else {
                    val appended = base.append(target.first,target.second)
                    when (update) {
                        is UpdateAuthorizationState -> appended.copy(replayFloor=maxOf(appended.replayFloor,now))
                        is UpdateChatHasProtectedContent -> appended.withChatFlag(update.chatId,PROTECTED,update.hasProtectedContent)
                        is UpdateChatMessageAutoDeleteTime -> appended.withChatFlag(update.chatId,TTL,update.messageAutoDeleteTime != 0)
                        is UpdateNewChat -> appended.withNegativeChat(update.chat)
                        is UpdateChatNotificationSettings -> appended.withChatMute(update.chatId,modeProof(
                            update.notificationSettings.useDefaultMuteFor,update.notificationSettings.muteFor,now,mono))
                        is UpdateScopeNotificationSettings -> appended.withScopeMute(update.scope,modeProof(
                            false,update.notificationSettings.muteFor,now,mono))
                        is UpdateNewMessage, is UpdateMessageEphemeralContent, is UpdateMessageContent, is UpdateMessageEdited,
                        is UpdateDeleteMessages -> appended.denyMessages(checkNotNull(target.first),target.second,now)
                        else -> appended
                    }
                }
            }
        }
        changes.update { maxOf(it,next.serial) }
        return next.serial.takeIf { native != null && next.scope == native }
    }

    /** A negative authoritative/freshly probed chat fact is sticky; a later
     * cached positive GetChat can never clear it. Only explicit privacy updates
     * can clear corresponding flags, and an overflow remains closed until scope reset.
     */
    private fun recordChatDenial(native: TriggerNativeScope,chat: Chat) {
        val next = ledger.updateAndGet { old ->
            if (old.scope != native) old else old.append(chat.id,null).withNegativeChat(chat)
        }
        changes.update { maxOf(it,next.serial) }
    }

    fun receive(native: TriggerNativeScope,owner: TriggerIdentity,message: Message,receivedPrivacyRevision: Long,metadata: Long) {
        val client = native.client
        if (liveIdentity(client) != owner || message.isOutgoing || message.id <= 0L || message.chatId == 0L ||
            message.sendingState != null || message.schedulingState != null ||
            !message.canEnterGhostArchive() || message.autoDeleteIn != 0.0 || message.selfDestructIn != 0.0 ||
            !allowed(message.chatId,message.id) || !metadataCurrent(metadata,native,message.chatId,message.id,message.date.toLong()) ||
            !recentTrigger(message.date.toLong(),nowSeconds())) return
        val text = triggerText(message.content) ?: return
        val ruleRevision = session.matchRevision(owner,text) ?: return
        val chatId = message.chatId
        val messageId = message.id
        val date = message.date.toLong()
        if (!probes.tryAcquire()) return
        scope.launch {
            try {
                fun current(): Boolean =
                    liveIdentity(client) == owner && metadataCurrent(metadata,native,chatId,messageId,date) &&
                        privacyRevision(chatId,messageId) == receivedPrivacyRevision &&
                        allowed(chatId,messageId) && recentTrigger(date,nowSeconds())
                if (!current()) return@launch
                // Use the time at request start rather than response arrival. This
                // conservatively bounds a relative muteFor even with a slow reply.
                val chatObservation = nowSeconds() to monoMs()
                val chat = withTimeoutOrNull(3_000) { client.send(GetChat(chatId = chatId)) } ?: return@launch
                if (!current() || chat.id != chatId) return@launch
                if (!chat.canEnterGhostArchive()) {
                    commitUnderAuthority(native,owner) {
                        if (current()) {
                            recordChatDenial(native,chat)
                            onChatPrivacyDenied(native, owner, chat)
                        }
                    }
                    return@launch
                }
                val settingScope = chatScope(chat) ?: return@launch
                val facts = ledger.value
                if (facts.scope != native || !current()) return@launch
                val authoritativeChat = facts.chatMutes[chatId]
                val authoritativeScope = facts.scopeMutes[settingScope]
                val notification = chat.notificationSettings
                suspend fun inheritedWindow(): TriggerMuteWindow? {
                    if (authoritativeScope != null) {
                        if (!authoritativeScope.permitsDate(date)) return null
                        return authoritativeScope.window()
                    }
                    val scopeObservation = nowSeconds() to monoMs()
                    val defaults = withTimeoutOrNull(3_000) {
                        client.send(GetScopeNotificationSettings(scope = settingScope))
                    } ?: return null
                    return modeProof(false,defaults.muteFor,scopeObservation.first,scopeObservation.second).window()
                }
                val mute = when (authoritativeChat?.mode) {
                    // Individual native proof is independent of the default scope.
                    TriggerMuteMode.Individual -> authoritativeChat?.window()
                    TriggerMuteMode.Unmuted -> null
                    TriggerMuteMode.Inherit -> inheritedWindow()
                    null -> {
                        if (notification.useDefaultMuteFor) inheritedWindow()
                        else {
                            val cached = modeProof(false,notification.muteFor,chatObservation.first,chatObservation.second).window()
                            // Without authoritative per-chat mode, a cached individual
                            // claim cannot outweigh a known default unmute (or expiry).
                            // A positive scope proof limits the cached claim's lifetime.
                            if (authoritativeScope == null) cached
                            else if (cached != null) inheritedWindow()?.let(cached::intersect)
                            else null
                        }
                    }
                } ?: return@launch
                val muteUntil = mute.wallUntil
                val muteUntilMonoMs = mute.monoUntil
                fun muteCurrent() = mute.current(nowSeconds(),monoMs())
                if (!muteCurrent() || !current()) return@launch
                val shown = presentation()
                if (shown.foreground && chatId in shown.openedChats) return@launch
                val alert = TriggerAlert(owner,TriggerMessageKey(chatId,messageId),date,
                    receivedPrivacyRevision,metadata,ruleRevision,muteUntil,muteUntilMonoMs,native.generation)
                session.offer(alert,ruleRevision) { current() && muteCurrent() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Unknown metadata/transport must not silently authorize an alert.
            } finally { probes.release() }
        }
    }

    fun stillEligible(alert: TriggerAlert,native: TriggerNativeScope): Boolean =
        liveIdentity(native.client) == alert.identity && native.account == alert.identity.account &&
            native.epoch == alert.identity.epoch && native.generation == alert.generation &&
            session.currentIdentity() == alert.identity && session.state.value.identity == alert.identity &&
            session.state.value.revision == alert.ruleRevision &&
            metadataCurrent(alert.settingsRevision,native,alert.key.chat,alert.key.message,alert.date) &&
            nowSeconds() < alert.muteUntil && monoMs() < alert.muteUntilMonoMs && privacyRevision(alert.key.chat,alert.key.message) == alert.privacyRevision &&
            allowed(alert.key.chat,alert.key.message) && recentTrigger(alert.date,nowSeconds())

    private companion object {
        const val MAX_MESSAGE_DENIALS = 512
        const val MAX_CHAT_DENIALS = 256
        const val PROTECTED = 1
        const val TTL = 2
        const val SECRET = 4
    }
}

private fun triggerText(content: MessageContent): String? = when (content) {
    is MessageText -> content.text.text
    is MessagePhoto -> content.caption.text
    is MessageVideo -> content.caption.text
    is MessageAnimation -> content.caption.text
    is MessageAudio -> content.caption.text
    is MessageDocument -> content.caption.text
    is MessageVoiceNote -> content.caption.text
    else -> null
}?.takeIf { it.isNotBlank() }
