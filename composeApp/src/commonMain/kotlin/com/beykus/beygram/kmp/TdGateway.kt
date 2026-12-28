package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ArchiveAccess
import com.beykus.beygram.kmp.folders.ArchiveOwnerChanged
import com.beykus.beygram.kmp.folders.ChatArchiveGateway
import com.beykus.beygram.kmp.folders.ChatArchiveSession
import com.beykus.beygram.kmp.calls.*
import com.beykus.beygram.kmp.bots.AdvertisedBotCommand
import com.beykus.beygram.kmp.bots.BotCommandMenuSession
import com.beykus.beygram.kmp.bots.BotCommandMetadata
import com.beykus.beygram.kmp.bots.mergeBotCommandMetadata
import com.beykus.beygram.kmp.bots.supportedBotCommands
import com.beykus.beygram.kmp.contacts.ContactAddressBook
import com.beykus.beygram.kmp.contacts.ContactDirectoryGateway
import com.beykus.beygram.kmp.contacts.ContactOwnerChanged
import com.beykus.beygram.kmp.contacts.TdAddressBook
import com.beykus.beygram.kmp.drafts.*
import com.beykus.beygram.kmp.folders.ChatFolderLoadState
import com.beykus.beygram.kmp.folders.ChatFoldersGateway
import com.beykus.beygram.kmp.folders.ChatFoldersSnapshot
import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.folders.ChatListPinGateway
import com.beykus.beygram.kmp.folders.ChatListUnreadGateway
import com.beykus.beygram.kmp.folders.ChatFolderRenameGateway
import com.beykus.beygram.kmp.folders.FolderRenameSession
import com.beykus.beygram.kmp.folders.NativeFolderRenameSession
import com.beykus.beygram.kmp.folders.FolderChatItem
import com.beykus.beygram.kmp.folders.TdChatFoldersController
import com.beykus.beygram.kmp.ghost.*
import com.beykus.beygram.kmp.search.ChatSearchGateway
import com.beykus.beygram.kmp.search.ChatSearchOwnerChanged
import com.beykus.beygram.kmp.search.ChatSearchSession
import com.beykus.beygram.kmp.search.ChatSearchWindow
import com.beykus.beygram.kmp.search.CHAT_SEARCH_CONTEXT_LIMIT
import com.beykus.beygram.kmp.search.CHAT_SEARCH_CONTEXT_OFFSET
import com.beykus.beygram.kmp.search.TdChatSearchSession
import com.beykus.beygram.kmp.pinned.*
import com.beykus.beygram.kmp.profiles.SelfProfileEditIdentity
import com.beykus.beygram.kmp.profiles.SelfProfileNameSession
import com.beykus.beygram.kmp.replies.*
import com.beykus.beygram.kmp.search.GlobalMessageSearchPage
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchPage
import com.beykus.beygram.kmp.search.TdGlobalSearchController
import com.beykus.beygram.kmp.stickers.RawMediaTransfer
import com.beykus.beygram.kmp.stickers.RichMediaMessage
import com.beykus.beygram.kmp.stickers.StickerAndVideoNoteGateway
import com.beykus.beygram.kmp.stickers.TdStickerAndVideoNoteController
import com.beykus.beygram.kmp.storage.StorageAndSessionsGateway
import com.beykus.beygram.kmp.voicerecorder.RecordedVoiceNote
import com.beykus.beygram.kmp.voicerecorder.TdVoiceNoteSender
import com.beykus.beygram.kmp.voicerecorder.VoiceRecorderGateway
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationsController
import com.beykus.beygram.kmp.notifications.NotificationsState
import com.beykus.beygram.kmp.notifications.NotificationOwner
import com.beykus.beygram.kmp.notifications.OwnedNotificationResult
import com.beykus.beygram.kmp.notifications.TdNotificationsController
import com.beykus.beygram.kmp.notifications.ChatMuteGateway
import com.beykus.beygram.kmp.notifications.ChatMuteView
import com.beykus.beygram.kmp.notifications.OwnedChatMuteController
import com.beykus.beygram.kmp.notifications.ScopeKey
import com.beykus.beygram.kmp.notifications.nativeMuteScope
import com.beykus.beygram.kmp.notifications.scopeKeyOf
import com.beykus.beygram.kmp.notifications.TriggerWordsSession
import com.beykus.beygram.kmp.notifications.TriggerIdentity
import com.beykus.beygram.kmp.notifications.TriggerNativeScope
import com.beykus.beygram.kmp.notifications.TriggerAlert
import com.beykus.beygram.kmp.notifications.TdTriggerWords
import com.beykus.beygram.kmp.notifications.platformTriggerDisk
import com.beykus.beygram.kmp.notifications.triggerWordsSupported
import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import com.beykus.beygram.kmp.interactions.participantReaction
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()

// Timer-bearing messages are never admissible, even if the chat currently has TTL=0
// and TDLib still reports canBeSaved. Exact zero also rejects negative/NaN timers.
private fun Message.canEnterMusicLibrary(): Boolean = canEnterGhostArchive() &&
    autoDeleteIn == 0.0 && selfDestructIn == 0.0 && schedulingState == null && sendingState == null

// A global search result is outside an already selected conversation. Its
// focused read-only route admits ordinary saved messages only, and never media grants.
private fun Message.canEnterGlobalSearchContext(): Boolean = canEnterGhostArchive() &&
    autoDeleteIn == 0.0 && selfDestructIn == 0.0 && schedulingState == null && sendingState == null

@OptIn(ExperimentalCoroutinesApi::class)
class TdGateway internal constructor(
    private val databaseDirectory: String,
    private val native: TdLib,
    private val ghostController: GhostModeController,
    private val persistGhost: Boolean,
    private val qrRefreshTimeoutMs: Long = QR_LOGIN_REFRESH_TIMEOUT_MS,
    private val qrCloseTimeoutMs: Long = QR_LOGIN_REQUEST_TIMEOUT_MS,
) : Telegram, ChatMediaGateway, ChatFoldersGateway, GlobalSearchGateway, StickerAndVideoNoteGateway, VoiceRecorderGateway, NotificationsController, ChatArchiveGateway, ContactDirectoryGateway, ChatDraftGateway, ChatSearchGateway, PinnedMessagesGateway, CallHistoryGateway, TimelineReplyGateway, PreviewConcealmentSource, ChatListPinGateway, ChatListUnreadGateway, ChatMuteGateway, ChatFolderRenameGateway, com.beykus.beygram.kmp.interactions.ReactionParticipantsGateway {
    constructor(databaseDirectory: String) : this(
        databaseDirectory,
        NativeTdLib,
        GhostModePersistence.load(platformGhostModeStorage(databaseDirectory)),
        persistGhost = true,
    )
    constructor(databaseDirectory: String, ghostController: GhostModeController) : this(
        databaseDirectory,
        NativeTdLib,
        ghostController,
        persistGhost = false,
    )
    constructor(databaseDirectory: String, native: TdLib) : this(
        databaseDirectory,
        native,
        GhostModePersistence.load(platformGhostModeStorage(databaseDirectory)),
        persistGhost = true,
    )
    constructor(databaseDirectory: String, native: TdLib, ghostController: GhostModeController) : this(
        databaseDirectory,
        native,
        ghostController,
        persistGhost = false,
    )

    /** Desktop host resolves its own private, per-account staged upload directory. */
    internal val attachmentDatabaseDirectory: String get() = databaseDirectory

    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clientFlow = MutableStateFlow(TdClient.create(native, lifetime))
    private val td: TdClient get() = clientFlow.value
    @Volatile private var shuttingDown = false
    @Volatile private var retiringAccount = false
    @Volatile private var updatesJob: Job? = null
    private val restartLock = Mutex()
    private val authActionLock = Mutex()
    private var unsupportedResetTarget: TdClient? = null

    private val _authorizationState = MutableStateFlow<AuthorizationState?>(null)
    private val _login = MutableStateFlow(LoginStep.Loading)
    private val _qrLogin = MutableStateFlow<QrLoginState>(QrLoginState.None)
    override val qrLogin: StateFlow<QrLoginState> = _qrLogin.asStateFlow()
    // Guarded by identityLock. Reopening retains only the application identity,
    // never the QR token; this is memory-only and scoped to this gateway/database.
    private var configuredIdentity: TelegramAppIdentity? = null
    private var qrRevision = 0L
    private var qrWatchdog: Job? = null
    private var qrResetTarget: TdClient? = null
    // Close may have been accepted even after Ready cleared the pending UI reset.
    // Remember only where to bootstrap a late Closed, never block normal auth on it.
    private var qrReopenTarget: TdClient? = null
    private var qrCloseRevision = 0L
    private var qrCloseFailed = false
    private var qrBootstrapTarget: TdClient? = null
    private var qrRetryAfterRestart = false
    private val _authEpoch = MutableStateFlow(0L)
    /** Bumped whenever the signed-in session leaves Ready or the self user changes. UI keys its session state by it. */
    override val authEpoch: StateFlow<Long> = _authEpoch.asStateFlow()
    private var lastSelfUserId: Long? = null
    private val archiveIdentity = MutableStateFlow(false)
    // Receipt-time barrier for full server folder changes (not unread/count updates).
    private val folderRenameReceipt = MutableStateFlow(0L)
    private val folderRenamePendingUpdate = MutableStateFlow<Any?>(null)
    private val folderRenameLock = Mutex()
    private class HeldFolderProbe(val source: TdClient, val probe: Long, val epoch: Long, val owner: Long)
    private val heldFolderProbe = MutableStateFlow<HeldFolderProbe?>(null)
    // Only the latest complete folder snapshot for the exact held probe is kept.
    // These payload fields are accessed only under identityLock.
    private val heldFolderUpdate = MutableStateFlow<UpdateChatFolders?>(null)
    private val documentOwner = MutableStateFlow<Long?>(null)
    private val draftReady = MutableStateFlow(false)
    override val draftIdentityVerified: StateFlow<Boolean> = draftReady.asStateFlow()
    override val draftOwnerRevision: StateFlow<Long> get() = identityProbeVersion.asStateFlow()
    private val textDrafts = TextDraftController(lifetime)
    /** A positive GetMe identity, never an inferred login state. */
    val verifiedDocumentOwner: StateFlow<Long?> = documentOwner.asStateFlow()
    override val pinnedOwner: StateFlow<Long?> = verifiedDocumentOwner
    override val pinnedOwnerRevision: StateFlow<Long> get() = identityProbeVersion.asStateFlow()
    override val callHistoryOwner: StateFlow<Long?> = verifiedDocumentOwner
    override val callHistoryProbe: StateFlow<Long> get() = identityProbeVersion.asStateFlow()
    private val callHistoryChanges = MutableStateFlow(0L)
    private data class CallHistoryAuthority(
        val client: TdClient, val owner: Long, val epoch: Long, val generation: Long,
        val deniedChats: Set<Long> = emptySet(),
        val deniedRows: Set<Pair<Long, Long>> = emptySet(),
        val exhausted: Boolean = false,
    )
    private val callHistoryAuthority = MutableStateFlow<CallHistoryAuthority?>(null)
    private class CallHistoryWatch(val source: TdClient, val owner: Long, val epoch: Long, val probe: Long, val generation: Long) {
        // In-flight ids are installed under identityLock. Published ids have
        // an immutable atomic snapshot for lock-free shared privacy checks.
        val published = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())
        var inFlight: Set<Pair<Long, Long>> = emptySet()
        fun affected(chat: Long, message: Long? = null) = affectedPublished(chat, message) ||
            if (message == null) inFlight.any { it.first == chat } else (chat to message) in inFlight
        fun affectedPublished(chat: Long, message: Long? = null) =
            if (message == null) published.value.any { it.first == chat } else (chat to message) in published.value
    }
    private val activeCallWatch = MutableStateFlow<CallHistoryWatch?>(null)
    override val callHistoryRevision: StateFlow<Long> = callHistoryChanges.asStateFlow()
    override val replyOwner: StateFlow<Long?> = verifiedDocumentOwner
    override val replyProbe: StateFlow<Long> get() = identityProbeVersion.asStateFlow()
    private class PinWatch(val chat: Long, val client: TdClient, val owner: Long, val epoch: Long, val probe: Long, val generation: Long, val replyView: Boolean = false, val reactionTarget: Long? = null) {
        val version = MutableStateFlow(0L)
        // Bounded exact dependencies of this one reaction session; retained only until close.
        val senderChats = MutableStateFlow<Set<Long>>(emptySet())
        val senderUsers = MutableStateFlow<Set<Long>>(emptySet())
    }
    private data class PinAuthority(val source: TdClient, val owner: Long, val epoch: Long, val facts: PinReceiptFacts)
    private data class HeldPinFacts(val source: TdClient, val epoch: Long, val facts: PinReceiptFacts)
    private data class PinReceipt(val source: TdClient, val owner: Long?, val epoch: Long, val probe: Long, val generation: Long)
    private class GlobalContextWatch(val receipt: PinReceipt, val chat: Long) {
        val revoked = MutableStateFlow(false)
        val closed = MutableStateFlow(false)
    }
    // Bounded prepared/mounted receipts. A stale prepared result cannot revoke
    // an unrelated mounted window. No message content is kept in this registry.
    private val activeGlobalContexts = MutableStateFlow<Set<GlobalContextWatch>>(emptySet())

    // One ordinary composer can own a command receipt. No bot commands are
    // stored in a global cache or associated with historic/search windows.
    private class BotCommandWatch(val receipt: PinReceipt, val chat: Long) {
        val retired = MutableStateFlow(false)
        val refreshRequested = MutableStateFlow(false)
        var botUserId: Long? = null // identityLock only
        var observedUserId: Long? = null
        var observedCommands: BotCommandMetadata? = null
        var publishedCommands: List<AdvertisedBotCommand>? = null
    }
    private val activeBotCommandWatch = MutableStateFlow<BotCommandWatch?>(null)
    private fun retireBotCommandWatch(watch: BotCommandWatch) {
        watch.refreshRequested.value = false
        watch.retired.value = true
        activeBotCommandWatch.compareAndSet(watch, null)
    }

    /** Caller holds the exact update receipt transaction. A different bot or
     * account must never retire or publish this composer's data. */
    private fun observeBotCommandUpdateLocked(receipt: PinReceipt, update: Update) {
        val watch = activeBotCommandWatch.value ?: return
        if (watch.receipt != receipt || !callPrivacyCurrent(receipt)) return
        val affected = when (update) {
            is UpdateUser -> update.user.id == watch.botUserId &&
                (!update.user.haveAccess || update.user.type !is UserTypeBot)
            is UpdateUserFullInfo -> if (update.userId != watch.botUserId) false else {
                val commands = supportedBotCommands(update.userFullInfo.botInfo?.commands.orEmpty().toList())
                watch.observedCommands = commands
                val changed = watch.publishedCommands?.let { it != commands.commands } == true
                // Only this exact native command-list revision is allowed to
                // request a fresh read on the still-mounted composer.
                if (changed) {
                    // Keep the retired observation in this single watch
                    // until a same-receipt replacement starts its fresh read.
                    // Further exact updates can still supersede this list.
                    watch.refreshRequested.value = true
                    watch.retired.value = true
                }
                false
            }
            is UpdateNewChat -> if (update.chat.id != watch.chat) false else {
                val userId = (update.chat.type as? ChatTypePrivate)?.userId
                watch.observedUserId = userId
                !update.chat.canEnterGhostArchive() || userId == null ||
                    (watch.botUserId != null && userId != watch.botUserId)
            }
            is UpdateChatHasProtectedContent -> update.chatId == watch.chat && update.hasProtectedContent
            is UpdateChatMessageAutoDeleteTime -> update.chatId == watch.chat && update.messageAutoDeleteTime != 0
            else -> false
        }
        if (affected) retireBotCommandWatch(watch)
    }
    private fun releaseGlobalContext(watch: GlobalContextWatch) {
        watch.closed.value = true
        activeGlobalContexts.update { it - watch }
    }
    private fun retireGlobalContext(watch: GlobalContextWatch) {
        watch.revoked.value = true
        releaseGlobalContext(watch)
    }
    private fun retireGlobalContext() { activeGlobalContexts.value.forEach(::retireGlobalContext) }
    // Caller holds identityLock in the existing receipt transaction. A privacy-
    // sensitive event anywhere in the same chat retires even an in-flight older
    // page; unrelated chats and ordinary incoming messages are not affected.
    private fun invalidateGlobalContextLocked(receipt: PinReceipt, update: Update, all: Boolean) {
        if (!callPrivacyCurrent(receipt)) return
        val matching = activeGlobalContexts.value.filter { it.receipt.source === receipt.source && it.receipt == receipt }
        matching.forEach { watch ->
        val chat = watch.chat
        if (all || when (update) {
            is UpdateMessageContent -> update.chatId == chat
            is UpdateMessageEdited -> update.chatId == chat
            is UpdateMessageEphemeralContent -> update.chatId == chat
            is UpdateDeleteMessages -> !update.fromCache && update.chatId == chat
            is UpdateChatHasProtectedContent -> update.chatId == chat && update.hasProtectedContent
            is UpdateChatMessageAutoDeleteTime -> update.chatId == chat && update.messageAutoDeleteTime != 0
            is UpdateNewChat -> update.chat.id == chat && !update.chat.canEnterGhostArchive()
            is UpdateNewMessage -> update.message.chatId == chat && isPrivacySensitivePinReceipt(update.message)
            else -> false
        }) retireGlobalContext(watch)
        }
    }
    private fun globalPrivacyFacts(receipt: PinReceipt, chat: Long): PinReceiptFacts? =
        pinAuthority.value?.takeIf { it.source === receipt.source && it.owner == receipt.owner && it.epoch == receipt.epoch }
            ?.facts?.takeIf { callPrivacyCurrent(receipt) && !pendingPinFor(receipt.source, chat) &&
                pendingSharedChatDenial(receipt)?.chat != chat && it.allowsReplyChat(chat) && chat !in revokedMediaChats.value }
    private data class SharedChatDenial(val receipt: PinReceipt, val chat: Long)
    // Only the single native receipt being committed under identityLock.
    // This is a transient publication barrier, not another retained ledger.
    private val sharedChatDenialInProgress = MutableStateFlow<SharedChatDenial?>(null)
    private fun pendingSharedChatDenial(receipt: PinReceipt): SharedChatDenial? =
        sharedChatDenialInProgress.value?.takeIf {
            it.receipt.source === receipt.source && it.receipt.owner == receipt.owner &&
                it.receipt.epoch == receipt.epoch && it.receipt.probe == receipt.probe &&
                it.receipt.generation == receipt.generation
        }
    private class PinUpdateGate(val client: TdClient, val chat: Long?)
    private data class PinUpdate(val gate: PinUpdateGate, val watches: List<PinWatch>)
    // Writes to these registries, receipt facts, revisions, and native dispatch are linearized
    // by identityLock. The old ledger survives a same-owner Ready hold and UI close/reopen.
    private val pinAuthority = MutableStateFlow<PinAuthority?>(null)
    private var heldPinFacts: HeldPinFacts? = null
    private val pendingPinUpdates = MutableStateFlow<Set<PinUpdateGate>>(emptySet())
    private val pinWatches = MutableStateFlow<Set<PinWatch>>(emptySet())
    private fun pendingPinFor(client: TdClient, chat: Long): Boolean = pendingPinUpdates.value.any {
        it.client === client && (it.chat == null || it.chat == chat)
    }
    private fun pinWatchCurrent(watch: PinWatch): Boolean = !shuttingDown && !retiringAccount && watch in pinWatches.value &&
        watch.client === td && watch.owner == documentOwner.value && watch.epoch == _authEpoch.value &&
        watch.probe == identityProbeVersion.value && currentMediaAccount(watch.generation) &&
        _authorizationState.value is AuthorizationStateReady && watch.client.authorizationState.value is AuthorizationStateReady &&
        pinAuthority.value?.let { it.source === watch.client && it.owner == watch.owner && it.epoch == watch.epoch && !it.facts.exhausted } == true
    private fun pinStable(watch: PinWatch, version: Long): Boolean = pinWatchCurrent(watch) &&
        !pendingPinFor(watch.client, watch.chat) && version % 2L == 0L && watch.version.value == version

    /** Called under identityLock only when a positive current GetMe was verified. */
    private fun activatePinAuthority(source: TdClient, owner: Long, epoch: Long) {
        val prior = pinAuthority.value?.takeIf { it.source === source && it.owner == owner && it.epoch == epoch }
        val held = heldPinFacts?.takeIf { it.source === source && it.epoch == epoch }
        val facts = (prior?.facts ?: PinReceiptFacts()).mergeHeld(held?.facts ?: PinReceiptFacts())
        pinAuthority.value = PinAuthority(source, owner, epoch, facts)
        heldPinFacts = null
    }

    private data class PinAffectedScope(val chat: Long?)
    private fun pinAffectedScope(update: Update): PinAffectedScope? {
        val chat = when (update) {
            is UpdateMessageIsPinned -> update.chatId
            is UpdateMessageContent -> update.chatId
            is UpdateMessageEdited -> update.chatId
            is UpdateMessageEphemeralContent -> update.chatId
            is UpdateDeleteMessages -> if (!update.fromCache) update.chatId else return null
            is UpdateChatHasProtectedContent -> update.chatId
            is UpdateChatMessageAutoDeleteTime -> update.chatId
            is UpdateChatPermissions -> update.chatId
            is UpdateNewChat -> update.chat.id
            is UpdateNewMessage -> if (update.message.isPinned || isPrivacySensitivePinReceipt(update.message)) update.message.chatId else return null
            is UpdateConnectionState -> if (update.state is ConnectionStateReady && connectionState.value != TdConnectionStatus.Ready) null else return null
            else -> return null
        }
        return PinAffectedScope(chat)
    }

    /** The caller holds identityLock with the Trigger Words receipt transaction. */
    private fun beginPinnedUpdateLocked(receipt: PinReceipt, update: Update, scope: PinAffectedScope): PinUpdate? {
        val chat = scope.chat
        if (receipt.source !== td || shuttingDown || retiringAccount) return null
        val ownerNow = documentOwner.value
        val epochNow = _authEpoch.value
        // A delayed receipt from a different account generation must not register a gate,
        // alter any view revision, or contribute facts, even if its owner was unknown.
        val disposition = classifyPinReceipt(receipt.owner, receipt.epoch, receipt.generation, receipt.probe,
            ownerNow, epochNow, mediaAccountRevision.value, identityProbeVersion.value)
        if (disposition == PinReceiptDisposition.Drop) return null
        val exact = disposition == PinReceiptDisposition.Exact
        val authority = pinAuthority.value?.takeIf { it.source === receipt.source && it.owner == ownerNow && it.epoch == epochNow }
        val facts = authority?.facts?.receive(update, conservative = !exact)
        val live = pinWatches.value.filter { it.client === receipt.source && pinWatchCurrent(it) }
        // Exhaustion affects every chat in the authority, not just the chat whose event filled the ledger.
        val all = chat == null || facts?.exhausted == true
        val gate = PinUpdateGate(receipt.source, if (all) null else chat)
        pendingPinUpdates.value = pendingPinUpdates.value + gate
        // Only a receipt that can change the active call metadata invalidates
        // that view. Another chat's edits and pin changes must not clear it.
        invalidateCallHistoryReceiptLocked(receipt, update, global = all)
        invalidateGlobalContextLocked(receipt, update, all)
        val senderPrivacyDenial = when (update) {
            is UpdateChatHasProtectedContent -> update.hasProtectedContent
            is UpdateChatMessageAutoDeleteTime -> update.messageAutoDeleteTime != 0
            is UpdateNewChat -> !update.chat.canEnterGhostArchive()
            else -> false
        }
        val watches = live.filter { all || it.chat == chat ||
            (senderPrivacyDenial && chat != null && chat in it.senderChats.value) }
        watches.forEach { it.version.update { value -> value + 1L } }
        if (authority != null && facts != null) {
            pinAuthority.value = authority.copy(facts = facts)
        } else {
            // No positive identity yet: accumulate only denials in the current account
            // generation. A same-epoch GetMe may replay them conservatively.
            val previous = heldPinFacts?.takeIf { it.source === receipt.source && it.epoch == epochNow }
            heldPinFacts = HeldPinFacts(receipt.source, epochNow,
                (previous?.facts ?: PinReceiptFacts()).receive(update, conservative = true))
        }
        return PinUpdate(gate, watches)
    }

    override suspend fun openPinnedMessages(chatId: Long, ownerRevision: Long): PinnedMessagesSession? {
        while (true) {
            if (retiringAccount || shuttingDown || documentOwner.value == null ||
                ownerRevision != identityProbeVersion.value) return null
            pendingPinUpdates.first { all -> all.none { it.client === td && (it.chat == null || it.chat == chatId) } }
            var retry = false
            val opened = identityLock.withLock {
                val owner = documentOwner.value ?: return@withLock null
                val client = td
                val generation = mediaAccountRevision.value
                val authority = pinAuthority.value ?: return@withLock null
                if (chatId == 0L || owner <= 0L || shuttingDown || retiringAccount || ownerRevision != identityProbeVersion.value ||
                    !currentMediaAccount(generation) || _authorizationState.value !is AuthorizationStateReady ||
                    client.authorizationState.value !is AuthorizationStateReady || authority.source !== client ||
                    authority.owner != owner || authority.epoch != _authEpoch.value || authority.facts.exhausted) return@withLock null
                if (pendingPinFor(client, chatId)) { retry = true; return@withLock null }
                val watch = PinWatch(chatId, client, owner, _authEpoch.value, ownerRevision, generation)
                val active = pinWatches.value.filter(::pinWatchCurrent).toSet()
                if (active.size >= 8) return@withLock null
                pinWatches.value = active + watch
                fun current() = pinWatchCurrent(watch)
                fun stable(version: Long) = pinStable(watch, version)
                suspend fun dispatch(request: TdFunction<out TdObject>, version: Long, mutation: Boolean): TdObject = supervisorScope {
                    val pending = identityLock.withLock {
                        if (!stable(version)) throw PinnedViewChanged()
                        async(start = CoroutineStart.UNDISPATCHED) { client.send(request) }
                    }
                    observeChatPrivacyResponse(PinReceipt(client, owner, watch.epoch, watch.probe, generation), request, pending).also {
                        if (!current() || (!mutation && !stable(version))) throw PinnedViewChanged()
                    }
                }
                TdPinnedMessagesSession(chatId, watch.version, ::current, ::stable, ::dispatch,
                    commit = { version, render -> identityLock.withLock {
                        if (!stable(version)) throw PinnedViewChanged()
                        render()
                    } },
                    chatAllowed = { chat -> archiveLock.withLock {
                        current() && pinAuthority.value?.facts?.allowsChat(chat.id) == true &&
                            chat.id !in archiveProtectedChats && chat.id !in archiveAutoDeleteChats && chat.id !in revokedMediaChats.value
                    } },
                    rowAllowed = { message, floor -> current() && pinAuthority.value?.facts?.allowsRow(message) == true &&
                        !isDeletedMessage(chatId, message.id) && messageRevisionOf(chatId, message.id) <= floor },
                    mediaRevision = { mediaRevision.value },
                    onMutation = { identityLock.withLock { if (current()) watch.version.update { it + 2L } } },
                    onClose = { identityLock.withLock { pinWatches.value = pinWatches.value - watch } },
                )
            }
            if (!retry) return opened
        }
    }
    /** Existing receipt facts protect call metadata without coupling the call
     * list to unrelated pin mutations or other chat traffic. Caller holds identityLock. */
    private fun invalidateCallHistoryReceiptLocked(receipt: PinReceipt, update: Update, global: Boolean) {
        val watch = activeCallWatch.value ?: return
        if (watch.source !== receipt.source || watch.source !== td ||
            watch.owner != documentOwner.value || watch.epoch != receipt.epoch ||
            watch.generation != receipt.generation || watch.probe != identityProbeVersion.value) return
        val affected = global || when (update) {
            is UpdateMessageContent -> watch.affected(update.chatId, update.messageId)
            is UpdateMessageEdited -> watch.affected(update.chatId, update.messageId)
            is UpdateMessageEphemeralContent -> watch.affected(update.chatId, update.messageId)
            is UpdateDeleteMessages -> !update.fromCache && update.messageIds.any { watch.affected(update.chatId, it) }
            is UpdateChatHasProtectedContent -> update.hasProtectedContent && watch.affected(update.chatId)
            is UpdateChatMessageAutoDeleteTime -> update.messageAutoDeleteTime != 0 && watch.affected(update.chatId)
            is UpdateNewChat -> !update.chat.canEnterGhostArchive() && watch.affected(update.chat.id)
            is UpdateNewMessage -> isPrivacySensitivePinReceipt(update.message) &&
                watch.affected(update.message.chatId, update.message.id)
            else -> false
        }
        if (affected) retireCallWatchLocked(watch)
    }

    private fun retireCallWatchLocked(watch: CallHistoryWatch) {
        if (activeCallWatch.compareAndSet(watch, null)) callHistoryChanges.update { it + 1L }
    }

    private fun callPrivacyReceipt(source: TdClient = td, generation: Long = mediaAccountRevision.value): PinReceipt =
        PinReceipt(source, documentOwner.value, _authEpoch.value, identityProbeVersion.value, generation)

    private fun callPrivacyCurrent(receipt: PinReceipt): Boolean =
        receipt.owner != null && receipt.owner > 0L && receipt.owner == documentOwner.value &&
            !shuttingDown && !retiringAccount && receipt.source === td &&
            receipt.epoch == _authEpoch.value && receipt.probe == identityProbeVersion.value &&
            currentMediaAccount(receipt.generation) && _authorizationState.value is AuthorizationStateReady &&
            receipt.source.authorizationState.value is AuthorizationStateReady

    private fun callFacts(receipt: PinReceipt): CallHistoryAuthority? = callHistoryAuthority.value?.takeIf {
        it.client === receipt.source && it.owner == receipt.owner && it.epoch == receipt.epoch &&
            it.generation == receipt.generation
    }

    /** Positive owner/probe and chat-wide native privacy observations only.
     * A non-audio message, media sizing error or transient RPC failure is not
     * a privacy denial. This is the same lock as the receipt and view commit. */
    private fun recordCallDenialLocked(receipt: PinReceipt, chat: Long, message: Long? = null,
        fromWatch: CallHistoryWatch? = null) {
        if (!callPrivacyCurrent(receipt) || chat == 0L) return
        val owner = receipt.owner ?: return
        val facts = callFacts(receipt) ?: CallHistoryAuthority(receipt.source, owner, receipt.epoch, receipt.generation)
        if (facts.exhausted) return
        val chats = if (message == null) facts.deniedChats + chat else facts.deniedChats
        val rows = if (message == null) facts.deniedRows else facts.deniedRows + (chat to message)
        val exhausted = chats.size + rows.size > 10_000
        callHistoryAuthority.value = if (exhausted)
            CallHistoryAuthority(receipt.source, owner, receipt.epoch, receipt.generation, exhausted = true)
            else facts.copy(deniedChats = chats, deniedRows = rows)
        val watch = activeCallWatch.value ?: return
        if (watch.source === receipt.source && watch.owner == owner && watch.epoch == receipt.epoch &&
            watch.probe == receipt.probe && watch.generation == receipt.generation &&
            (exhausted || if (watch === fromWatch) watch.affectedPublished(chat, message)
                else watch.affected(chat, message))) {
            retireCallWatchLocked(watch)
        }
    }

    /** Only a matching native chat-wide observation enters both independent
     * privacy ledgers. Row-level and presentation-specific denials remain local.
     * Caller holds identityLock; fromWatch retains the call session's paging semantics. */
    private fun recordSharedChatDenialLocked(receipt: PinReceipt, chatId: Long,
        fromWatch: CallHistoryWatch? = null) {
        if (!callPrivacyCurrent(receipt) || chatId == 0L) return
        // Either ledger can synchronously wake a lock-free UI observer. Both
        // views must already fail closed before either notification is emitted.
        sharedChatDenialInProgress.value = SharedChatDenial(receipt, chatId)
        activeGlobalContexts.value.filter { it.receipt.source === receipt.source && it.receipt == receipt && it.chat == chatId }.forEach(::retireGlobalContext)
        activeBotCommandWatch.value?.takeIf { it.receipt == receipt && it.chat == chatId }?.let(::retireBotCommandWatch)
        try {
            recordCallDenialLocked(receipt, chatId, fromWatch = fromWatch)
            recordReplyDenialLocked(receipt, chatId)
        } finally {
            sharedChatDenialInProgress.value = null
        }
    }

    /** The caller has already established the native chat and exact authority. */
    private fun observeSharedChatLocked(receipt: PinReceipt, chat: Chat,
        fromWatch: CallHistoryWatch? = null) {
        if (!chat.canEnterGhostArchive()) recordSharedChatDenialLocked(receipt, chat.id, fromWatch)
    }

    /** Existing GetChat observations can discover protected/TTL metadata
     * before its update. Capture one immutable receipt, send exactly once. */
    private suspend fun privacyObservedChat(client: TdClient, chatId: Long,
        generation: Long = mediaAccountRevision.value): Chat = supervisorScope {
        val request = GetChat(chatId = chatId)
        val (receipt, pending) = identityLock.withLock {
            callPrivacyReceipt(client, generation) to async(start = CoroutineStart.UNDISPATCHED) {
                client.send(request)
            }
        }
        observeChatPrivacyResponse(receipt, request, pending) as Chat
    }

    /** This is the single observation point for authenticated existing RPCs.
     * A 404 is chat-wide only for GetChat. No additional native read or nested lock. */
    private suspend fun observeChatPrivacyResponse(receipt: PinReceipt,
        request: TdFunction<out TdObject>, pending: Deferred<out TdObject>,
        fromWatch: CallHistoryWatch? = null): TdObject {
        val response = try { pending.await() }
        catch (e: TdException) {
            if (e.code == 404 && request is GetChat)
                identityLock.withLock { recordSharedChatDenialLocked(receipt, request.chatId, fromWatch) }
            throw e
        }
        if (response !is Chat) return response
        val matching = when (request) {
            is GetChat -> response.id == request.chatId
            is CreatePrivateChat -> response.id != 0L && (response.type as? ChatTypePrivate)?.userId == request.userId
            else -> false
        }
        if (matching && !response.canEnterGhostArchive()) {
            identityLock.withLock { observeSharedChatLocked(receipt, response, fromWatch) }
        } else if (matching && request is GetChat && ghostController.config.chats[response.id] == GhostChatException.Allow) {
            // Re-attest a persisted allow only from an exact, ordinary native chat.
            identityLock.withLock { rememberGhostAllowLocked(receipt, response) }
        }
        return response
    }

    override suspend fun openCallHistory(ownerProbe: Long): CallHistorySession? = identityLock.withLock {
        val receipt = callPrivacyReceipt()
        val owner = receipt.owner ?: return@withLock null
        val client = receipt.source
        if (ownerProbe != receipt.probe || !callPrivacyCurrent(receipt) ||
            pendingPinFor(client, 0L) ||
            pinAuthority.value?.let { it.source === client && it.owner == owner && it.epoch == receipt.epoch && !it.facts.exhausted } != true)
            return@withLock null
        val prior = callFacts(receipt)
        if (prior?.exhausted == true) return@withLock null
        callHistoryAuthority.value = prior ?: CallHistoryAuthority(client, owner, receipt.epoch, receipt.generation)
        val watch = CallHistoryWatch(client, owner, receipt.epoch, receipt.probe, receipt.generation)
        activeCallWatch.value = watch
        val receiptVersion = callHistoryChanges.updateAndGet { it + 1L }
        fun current(): Boolean = activeCallWatch.value === watch && callPrivacyCurrent(receipt) &&
            callHistoryChanges.value == receiptVersion && callFacts(receipt)?.exhausted == false &&
            pinAuthority.value?.let { it.source === client && it.owner == owner && it.epoch == receipt.epoch && !it.facts.exhausted } == true &&
            pendingSharedChatDenial(receipt)?.let { watch.affectedPublished(it.chat) } != true &&
            activeCallWatch.value === watch

        TdCallHistorySession(::current,
            dispatch = { request, wanted -> supervisorScope {
                val pending = identityLock.withLock {
                    if (!current() || !wanted()) throw CallHistoryChanged()
                    async(start = CoroutineStart.UNDISPATCHED) { client.send(request) }
                }
                observeChatPrivacyResponse(receipt, request, pending, fromWatch = watch).also {
                    if (!current() || !wanted()) throw CallHistoryChanged()
                }
            } },
            trackCandidates = { candidates, wanted ->
                val candidateChats = candidates.map { it.first }.toSet()
                fun blocked(gates: Set<PinUpdateGate>) = gates.any {
                    it.client === client && (it.chat == null || it.chat in candidateChats)
                }
                while (true) {
                    if (!current() || !wanted()) throw CallHistoryChanged()
                    pendingPinUpdates.first { !blocked(it) || !current() || !wanted() }
                    val installed = identityLock.withLock {
                        if (!current() || !wanted()) throw CallHistoryChanged()
                        if (blocked(pendingPinUpdates.value)) false
                        else { watch.inFlight = candidates; true }
                    }
                    if (installed) break
                }
            },
            chatAllowed = { chat -> archiveLock.withLock {
                current() && pinAuthority.value?.facts?.allowsChat(chat.id) == true &&
                    callFacts(receipt)?.let { chat.id !in it.deniedChats } == true &&
                    chat.id !in archiveProtectedChats && chat.id !in archiveAutoDeleteChats &&
                    chat.id !in revokedMediaChats.value
            } },
            rowAllowed = { message, floor -> current() &&
                pinAuthority.value?.facts?.allowsPrivacyRow(message) == true &&
                callFacts(receipt)?.let { message.chatId !in it.deniedChats &&
                    (message.chatId to message.id) !in it.deniedRows } == true &&
                !isDeletedMessage(message.chatId, message.id) &&
                messageRevisionOf(message.chatId, message.id) <= floor },
            recordDenial = { chat, message -> identityLock.withLock {
                if (!current()) throw CallHistoryChanged()
                recordCallDenialLocked(receipt, chat, message, fromWatch = watch)
                if (!current()) throw CallHistoryChanged()
            } },
            mediaRevision = { mediaRevision.value },
            commit = { render -> identityLock.withLock {
                if (!current()) throw CallHistoryChanged()
                watch.published.value = render()
                watch.inFlight = emptySet()
            } },
            onClose = { activeCallWatch.compareAndSet(watch, null) },
        )
    }

    /** Fresh exact chat/privacy negatives are shared with reply watches.
     * Pin mutation semantics and unrelated chats remain unchanged. Caller holds identityLock. */
    private fun recordReplyDenialLocked(receipt: PinReceipt, chatId: Long, messageId: Long? = null) {
        val owner = receipt.owner ?: return
        if (receipt.source !== td || owner != documentOwner.value || receipt.epoch != _authEpoch.value ||
            receipt.probe != identityProbeVersion.value || !currentMediaAccount(receipt.generation) ||
            shuttingDown || retiringAccount || _authorizationState.value !is AuthorizationStateReady ||
            receipt.source.authorizationState.value !is AuthorizationStateReady) return
        val authority = pinAuthority.value ?: return
        if (authority.source !== receipt.source || authority.owner != owner || authority.epoch != receipt.epoch) return
        val next = authority.facts.denyReply(chatId, messageId)
        if (next == authority.facts) return
        val live = pinWatches.value.filter { it.replyView && it.client === receipt.source && pinWatchCurrent(it) }
        pinAuthority.value = authority.copy(facts = next)
        live.filter {
            (it.chat == chatId || !next.allowsReplyChat(it.chat) ||
                (messageId == null && chatId in it.senderChats.value)) }.forEach { watch ->
            watch.version.update { it + 2L }
        }
    }

    override suspend fun openTimelineReplies(chatId: Long, ownerProbe: Long): TimelineReplySession? = identityLock.withLock {
        val owner = documentOwner.value ?: return@withLock null
        val client = td
        val generation = mediaAccountRevision.value
        val epoch = _authEpoch.value
        val authority = pinAuthority.value ?: return@withLock null
        if (chatId == 0L || owner <= 0L || shuttingDown || retiringAccount ||
            ownerProbe != identityProbeVersion.value || !currentMediaAccount(generation) ||
            _authorizationState.value !is AuthorizationStateReady ||
            client.authorizationState.value !is AuthorizationStateReady ||
            authority.source !== client || authority.owner != owner || authority.epoch != epoch ||
            !authority.facts.allowsReplyChat(chatId)) return@withLock null
        val active = pinWatches.value.filter(::pinWatchCurrent).toSet()
        if (active.size >= 8) return@withLock null
        val watch = PinWatch(chatId, client, owner, epoch, ownerProbe, generation, replyView = true)
        val receipt = PinReceipt(client, owner, epoch, ownerProbe, generation)
        val musicIdentity = TelegramMusicIdentity(owner, epoch, ownerProbe)
        pinWatches.value = active + watch
        fun current() = pinWatchCurrent(watch)
        fun stable(version: Long) = pinStable(watch, version)
        fun revisionNow() = ReplyViewRevision(watch.version.value, mediaRevision.value, musicDenialHistory.value.sequence)
        fun currentFacts() = pinAuthority.value?.facts
        fun visibleKey(id: Long) = pendingSharedChatDenial(receipt)?.chat != chatId &&
            currentFacts()?.allowsReplyKey(chatId, id) == true &&
            !isDeletedMessage(chatId, id) && chatId !in revokedMediaChats.value
        fun proofAllowed(proof: ReplyQuoteProof): Boolean = current() &&
            visibleKey(proof.source) && visibleKey(proof.target) &&
            effectiveRevision(chatId, proof.source) == proof.sourceRevision &&
            effectiveRevision(chatId, proof.target) == proof.targetRevision &&
            musicDenialHistory.value.since(proof.sharedDenialsAt, musicIdentity)?.none {
                it.chat == chatId && it.message == null
            } == true && visibleKey(proof.source) && visibleKey(proof.target)
        TdTimelineReplySession(chatId,
            changes = combine(watch.version, mediaRevision, musicDenialHistory) { version, media, denials ->
                ReplyViewRevision(version, media, denials.sequence)
            },
            revision = ::revisionNow, current = ::current, stable = ::stable,
            dispatch = { request, version -> supervisorScope {
                val pending = identityLock.withLock {
                    if (!stable(version)) throw ReplyViewChanged()
                    async(start = CoroutineStart.UNDISPATCHED) { client.send(request) }
                }
                val response = try { observeChatPrivacyResponse(receipt, request, pending) }
                catch (e: TdException) {
                    if (e.code == 404 && request is GetMessage && request.chatId == chatId)
                        identityLock.withLock { if (stable(version)) recordReplyDenialLocked(receipt, chatId, request.messageId) }
                    throw e
                }
                if (!stable(version)) throw ReplyViewChanged()
                response
            } },
            chatAllowed = { chat -> archiveLock.withLock {
                current() && currentFacts()?.allowsReplyChat(chat.id) == true &&
                    chat.id !in archiveProtectedChats && chat.id !in archiveAutoDeleteChats && chat.id !in revokedMediaChats.value
            } },
            rowAllowed = { message, floor -> current() && message.chatId == chatId &&
                visibleKey(message.id) && effectiveRevision(chatId, message.id) <= floor },
            keyAllowed = ::visibleKey,
            rowRevision = { message -> effectiveRevision(chatId, message) },
            denyRow = { message, version -> identityLock.withLock {
                if (!stable(version)) throw ReplyViewChanged()
                recordReplyDenialLocked(receipt, chatId, message)
            } },
            proofAllowed = ::proofAllowed,
            commit = { version, render -> identityLock.withLock {
                if (!stable(version)) throw ReplyViewChanged()
                render()
            } },
            release = { identityLock.withLock { pinWatches.value = pinWatches.value - watch } },
        )
    }

    private var reactionReceiptSequence = 0L // identityLock only
    private val reactionPresentationChanges = MutableStateFlow(0L)
    internal val reactionPresentationRevision = reactionPresentationChanges.asStateFlow()
    internal data class ReactionProjectionStamp(val sequence: Long,
        val filters: Set<com.beykus.beygram.kmp.interactions.ParticipantReaction>?)
    internal fun reactionProjectionStamp(chat: Long, message: Long, owner: Long?, probe: Long): ReactionProjectionStamp? {
        val receipt = callPrivacyReceipt()
        if (owner == null || receipt.owner != owner || receipt.probe != probe || !callPrivacyCurrent(receipt)) return null
        val facts = pinAuthority.value?.takeIf { it.source === receipt.source && it.owner == owner && it.epoch == receipt.epoch }
            ?.facts ?: return null
        if (facts.exhausted || facts.reactions.exhausted || !facts.allowsReplyKey(chat, message)) return null
        val summary = facts.reactions.summary(chat, message)
        return ReactionProjectionStamp(summary?.sequence ?: 0L, summary?.filters)
    }

    /** Shares the existing owner/source/epoch-held privacy receipt lifecycle.
     * Only conservative denials enter a hold; no sender names are retained. */
    private fun recordReactionFactsLocked(receipt: PinReceipt,
        transform: (ReactionReceiptFacts, Boolean) -> ReactionReceiptFacts,
        affected: (PinWatch) -> Boolean) {
        if (receipt.source !== td || shuttingDown || retiringAccount) return
        val ownerNow = documentOwner.value
        val epochNow = _authEpoch.value
        val disposition = classifyPinReceipt(receipt.owner, receipt.epoch, receipt.generation, receipt.probe,
            ownerNow, epochNow, mediaAccountRevision.value, identityProbeVersion.value)
        if (disposition == PinReceiptDisposition.Drop) return
        val authority = pinAuthority.value?.takeIf { it.source === receipt.source && it.owner == ownerNow && it.epoch == epochNow }
        if (authority == null) {
            val held = heldPinFacts?.takeIf { it.source === receipt.source && it.epoch == epochNow }
            val facts = held?.facts ?: PinReceiptFacts()
            heldPinFacts = HeldPinFacts(receipt.source, epochNow, facts.copy(reactions = transform(facts.reactions, true)))
        } else {
            val next = transform(authority.facts.reactions, disposition != PinReceiptDisposition.Exact)
            if (next == authority.facts.reactions) return
            val live = pinWatches.value.filter { it.reactionTarget != null && pinWatchCurrent(it) &&
                (next.exhausted || affected(it)) }
            pinAuthority.value = authority.copy(facts = authority.facts.copy(reactions = next))
            live.forEach { it.version.update { version -> version + 2L } }
            reactionPresentationChanges.update { it + 1L }
        }
    }

    private fun denyReactionUserLocked(receipt: PinReceipt, userId: Long) =
        recordReactionFactsLocked(receipt, { facts, _ -> facts.denyUser(userId) }, { userId in it.senderUsers.value })
    override val reactionParticipantsOwner: StateFlow<Long?> get() = verifiedDocumentOwner
    override val reactionParticipantsProbe: StateFlow<Long> get() = identityProbeVersion.asStateFlow()

    override suspend fun openReactionParticipants(chatId: Long, messageId: Long, probe: Long):
        com.beykus.beygram.kmp.interactions.ReactionParticipantsSession? = identityLock.withLock {
        val receipt = callPrivacyReceipt()
        val owner = receipt.owner ?: return@withLock null
        fun facts() = pinAuthority.value?.takeIf {
            it.source === receipt.source && it.owner == owner && it.epoch == receipt.epoch
        }?.facts
        fun keyAllowed() = callPrivacyCurrent(receipt) && pendingSharedChatDenial(receipt)?.chat != chatId &&
            facts()?.allowsReplyKey(chatId, messageId) == true && !isDeletedMessage(chatId, messageId) &&
            chatId !in revokedMediaChats.value
        if (chatId == 0L || messageId <= 0L || probe != receipt.probe || !keyAllowed() ||
            facts()?.reactions?.exhausted != false ||
            pendingPinFor(receipt.source, chatId)) return@withLock null
        val active = pinWatches.value.filter(::pinWatchCurrent).toSet()
        if (active.size >= 8) return@withLock null
        val watch = PinWatch(chatId, receipt.source, owner, receipt.epoch, receipt.probe, receipt.generation,
            replyView = true, reactionTarget = messageId)
        pinWatches.value = active + watch
        fun senderChatAllowed(id: Long) = facts()?.allowsReplyChat(id) == true &&
            pendingSharedChatDenial(receipt)?.chat != id &&
            id !in archiveProtectedChats && id !in archiveAutoDeleteChats && id !in revokedMediaChats.value
        val openingSummary = facts()?.reactions?.summary(chatId, messageId)
        fun senderUserAllowed(id: Long) = facts()?.reactions?.allowsUser(id) == true
        fun stable(version: Long) = version == 0L && pinStable(watch, version) && keyAllowed() &&
            facts()?.reactions?.let { !it.exhausted && it.summary(chatId, messageId) == openingSummary } == true &&
            watch.senderChats.value.all(::senderChatAllowed) && watch.senderUsers.value.all(::senderUserAllowed)
        return@withLock object : com.beykus.beygram.kmp.interactions.ReactionParticipantsSession {
            private val pageLock = Mutex()
            override val version: StateFlow<Long> = watch.version.asStateFlow()
            override fun isCurrent(version: Long) = stable(version)
            override suspend fun page(filter: com.beykus.beygram.kmp.interactions.ParticipantReaction?, offset: String,
                version: Long): com.beykus.beygram.kmp.interactions.ReactionParticipantsPage? = pageLock.withLock page@ {
                if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                if (filter != null && openingSummary?.filters?.contains(filter) == false) return@page null
                val floor = mediaRevision.value
                suspend fun dispatch(request: TdFunction<out TdObject>): TdObject = supervisorScope {
                    val pending = identityLock.withLock {
                        if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                        async(start = CoroutineStart.UNDISPATCHED) { receipt.source.send(request) }
                    }
                    val result = try { observeChatPrivacyResponse(receipt, request, pending) }
                    catch (e: TdException) {
                        if (e.code == 404 && request is GetMessage && request.chatId == chatId && request.messageId == messageId)
                            identityLock.withLock { if (stable(version)) recordReplyDenialLocked(receipt, chatId, messageId) }
                        throw e
                    }
                    if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                    result
                }
                suspend fun sender(request: TdFunction<out TdObject>): TdObject? = supervisorScope {
                    val (ids, id) = when (request) {
                        is GetChat -> watch.senderChats to request.chatId
                        is GetUser -> watch.senderUsers to request.userId
                        else -> error("Unexpected participant sender request")
                    }
                    val (known, pending) = identityLock.withLock {
                        if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                        if (request is GetChat && (!senderChatAllowed(id) || pendingPinFor(receipt.source, id))) return@supervisorScope null
                        if (request is GetUser && !senderUserAllowed(id)) return@supervisorScope null
                        val prior = id in ids.value
                        // Count both types against the same finite session budget.
                        if (!prior && watch.senderChats.value.size + watch.senderUsers.value.size >= 800) {
                            watch.version.update { it + 2L }
                            throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                        }
                        ids.value = ids.value + id
                        prior to async(start = CoroutineStart.UNDISPATCHED) { receipt.source.send(request) }
                    }
                    val resolved = try { pending.await() }
                        catch (e: TdException) { if (e.code == 404) null else throw e }
                    identityLock.withLock {
                        if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                        val allowed = when (request) {
                            is GetChat -> (resolved as? Chat)?.let {
                                it.id == id && it.canEnterGhostArchive() && senderChatAllowed(id)
                            } == true
                            is GetUser -> (resolved as? User)?.let {
                                it.id == id && it.haveAccess && it.type !is UserTypeDeleted && senderUserAllowed(id)
                            } == true
                            else -> false
                        }
                        if (!allowed) {
                            // First unseen unavailable sender is a placeholder; a
                            // previously exposed/in-flight identity retires the whole page.
                            if (!known) ids.value = ids.value - id
                            else watch.version.update { it + 2L }
                            if (request is GetChat && (resolved == null ||
                                    (resolved is Chat && resolved.id == id && !resolved.canEnterGhostArchive())))
                                recordSharedChatDenialLocked(receipt, id)
                            if (request is GetUser && (resolved == null ||
                                    (resolved is User && resolved.id == id && (!resolved.haveAccess || resolved.type is UserTypeDeleted))))
                                denyReactionUserLocked(receipt, id)
                            if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                            null
                        } else resolved
                    }
                }
                val result = com.beykus.beygram.kmp.interactions.readReactionParticipants(chatId, messageId, filter, offset,
                    ::dispatch, ::sender, { stable(version) }, openingSummary?.filters,
                    chatAllowed = { it.id == chatId && it.canEnterGhostArchive() && keyAllowed() },
                    rowAllowed = { it.chatId == chatId && it.id == messageId && keyAllowed() &&
                        messageRevisionOf(chatId, messageId) <= floor },
                    denyRow = { identityLock.withLock {
                        if (stable(version)) recordReplyDenialLocked(receipt, chatId, messageId)
                    } },
                    denySummary = { filters -> identityLock.withLock {
                        if (stable(version)) recordReactionFactsLocked(receipt, { facts, _ ->
                            facts.receiveSummary(chatId, messageId, ReactionSummaryReceipt(++reactionReceiptSequence, filters), conservative = true)
                        }, { it.chat == chatId && it.reactionTarget == messageId })
                    } },
                )
                identityLock.withLock {
                    if (!stable(version)) throw com.beykus.beygram.kmp.interactions.ReactionParticipantsChanged()
                    result
                }
            }
            override suspend fun close() { identityLock.withLock { pinWatches.value = pinWatches.value - watch } }
        }
    }

    // Music owns no anonymous session. A positive actual GetMe is required, not just Ready.
    private val verifiedMusicAuthority = MutableStateFlow<MusicAuthority?>(null)
    private data class MusicAuthority(val identity: TelegramMusicIdentity,val client: TdClient,val generation: Long) {
        val owner get() = identity.owner
    }
    private val deniedMusic = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
    // Search proof uses an ordered bounded receipt history; saved-session denials remain
    // its original separate set. Repeated observations still advance this history.
    private val musicDenialHistory = MutableStateFlow(TelegramMusicDenialHistory())
    private class MusicTransfer(val grant: MusicGrant) {
        val authority get() = grant.authority
        val update = MutableStateFlow<ChatMediaFile?>(null)
    }
    private val musicTransfers = MutableStateFlow<Map<Int,MusicTransfer>>(emptyMap())
    private class MusicGrant(val authority: MusicAuthority,val origin: TelegramMusicOrigin,val ref: ChatMediaRef)
    private val musicGrants = MutableStateFlow<Set<MusicGrant>>(emptySet())
    private val musicFactsRevision = MutableStateFlow(0L)

    private val ghostAllowReceipts = MutableStateFlow<Map<Long, PinReceipt>>(emptyMap())
    private val ghostGateway = GhostModeGateway(TdPrivacyOps { td }, ::effectiveGhostException) { ghostController.config }
    private val archive = GhostMessageArchive()
    // Eligibility and retained snapshots must change together. Unknown chat metadata
    // is never permission; a stale history response may not reopen a revoked chat.
    private val archiveLock = Mutex()
    private val archiveAllowedChats = mutableSetOf<Long>()
    private val archiveProtectedChats = mutableSetOf<Long>()
    private val archiveAutoDeleteChats = mutableSetOf<Long>()
    private var archiveRevision = 0L
    private val documents = DocumentUploads()
    private val revokedMediaChats = MutableStateFlow<Set<Long>>(emptySet())
    private val allowedChats = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val issuedMedia = MutableStateFlow<Set<ChatMediaRef>>(emptySet())
    private val mediaRevisions = MutableStateFlow<Map<Long, Map<Long, Long>>>(emptyMap())
    private val deletedMedia = MutableStateFlow<Map<Long, Map<Long, Boolean>>>(emptyMap())
    private val chatMediaRevisions = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val selfAvatarAllowed = MutableStateFlow(false)
    private val timelineEdits = MutableSharedFlow<TimelineEdited>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val voiceMarks = mutableSetOf<Pair<Long, Long>>()
    private val voiceMarkLock = Mutex()
    private val mediaRevision = MutableStateFlow(0L)
    private val _previewConcealment = MutableStateFlow(emptyPreviewConcealment)
    override val previewConcealment = _previewConcealment.asStateFlow()
    private val mediaAccountRevision = MutableStateFlow(0L)
    private val mediaResetting = MutableStateFlow(false)
    private val identityProbeVersion = MutableStateFlow(0L)
    private val identityVerified = MutableStateFlow(true)
    override val notificationIdentityVerified: StateFlow<Boolean> = identityVerified.asStateFlow()
    private val _notificationOwner = MutableStateFlow<NotificationOwner?>(null)
    override val notificationOwner = _notificationOwner.asStateFlow()
    private val _notificationSessionRetired = MutableStateFlow(false)
    override val notificationSessionRetired = _notificationSessionRetired.asStateFlow()
    override val chatSearchIdentityVerified: StateFlow<Boolean> = identityVerified.asStateFlow()
    override val chatSearchOwnerRevision: StateFlow<Long> = identityProbeVersion.asStateFlow()
    override val contactIdentityVerified: StateFlow<Boolean> = identityVerified.asStateFlow()
    override val contactOwnerRevision: StateFlow<Long> = identityProbeVersion.asStateFlow()
    private val ownedChatMutes = OwnedChatMuteController()
    override val chatMuteSnapshot get() = ownedChatMutes.snapshot
    private val identityLock = Mutex()
    private val mediaResetLock = Mutex()

    private val timelineLinkGatewayToken = Any()

    /** Actual native receipt changes only; a mounted card never polls or hydrates. */
    internal val timelineLinkPreviewChanges: Flow<Long> by lazy {
        merge(
            pinAuthority.map { Unit }, pendingPinUpdates.map { Unit },
            sharedChatDenialInProgress.map { Unit }, documentOwner.map { Unit },
            identityProbeVersion.map { Unit }, mediaRevision.map { Unit },
            allowedChats.map { Unit }, revokedMediaChats.map { Unit },
        ).scan(0L) { revision, _ -> revision + 1L }
    }

    private fun captureTimelineLinkScope(chat: Long, receipt: PinReceipt): TimelineLinkPreviewScope? {
        val owner = receipt.owner ?: return null
        val stamp = globalPrivacyFacts(receipt, chat)?.linkPreviewChatStamp(chat) ?: return null
        if (!callPrivacyCurrent(receipt)) return null
        return TimelineLinkPreviewScope(timelineLinkGatewayToken, chat, owner, receipt.epoch, receipt.probe, receipt.generation, stamp)
    }

    /** Negative facts are scoped to the exact original native request receipt.
     * No additional RPC, and no positive or other presentation capability. */
    private suspend fun recordTimelineLinkDenials(receipt: PinReceipt?, chat: Long, messages: List<Message>) {
        if (receipt == null || chat == 0L) return
        val denied = messages.asSequence()
            .filter { it.chatId == chat && it.id > 0L && it.hasTimelineLinkPrivacyDenial() }
            .map { it.id }.toSet()
        if (denied.isEmpty()) return
        identityLock.withLock {
            if (!callPrivacyCurrent(receipt)) return@withLock
            val authority = pinAuthority.value?.takeIf {
                it.source === receipt.source && it.owner == receipt.owner && it.epoch == receipt.epoch
            } ?: return@withLock
            val facts = authority.facts.denyLinkPreviewRows(chat, denied)
            if (facts != authority.facts) pinAuthority.value = authority.copy(facts = facts)
        }
    }

    private fun timelineLinkAllowed(scope: TimelineLinkPreviewScope, message: Long, revision: Long): Boolean {
        val receipt = callPrivacyReceipt()
        if (scope.gatewayToken !== timelineLinkGatewayToken || scope.owner != receipt.owner ||
            scope.epoch != receipt.epoch || scope.probe != receipt.probe || scope.generation != receipt.generation) return false
        val chat = scope.chat
        val facts = globalPrivacyFacts(receipt, chat) ?: return false
        return facts.linkPreviewChatStamp(chat) === scope.chatPrivacyStamp &&
            facts.allowsLinkPreviewKey(chat, message) && allowedChats.value[chat] == true &&
            !isDeletedMessage(chat, message) && effectiveRevision(chat, message) == revision &&
            globalPrivacyFacts(receipt, chat) === facts
    }

    internal fun visibleTimelineLinkPreview(chat: Long, row: TextRow): com.beykus.beygram.kmp.ui.UiTimelineLinkPreview? {
        val card = row.linkPreview ?: return null
        if (card.scope.chat != chat || card.message != row.id || row.deleted ||
            row.hasConcealedText || row.status != TextStatus.Sent ||
            _previewConcealment.value.masks(chat, row.id, row.previewVersion)) return null
        return card.display.takeIf {
            timelineLinkAllowed(card.scope, row.id, card.revision) &&
                !_previewConcealment.value.masks(chat, row.id, row.previewVersion)
        }
    }
    private val profilesCache = MutableStateFlow<com.beykus.beygram.kmp.profiles.ProfileGateway?>(null)
    private fun currentMediaAccount(generation: Long): Boolean =
        identityVerified.value && !mediaResetting.value && mediaAccountRevision.value == generation
    private val _connectionState = MutableStateFlow(TdConnectionStatus.Unknown)
    /** Current TDLib connection state derived from `UpdateConnectionState`. */
    val connectionState: StateFlow<TdConnectionStatus> = _connectionState.asStateFlow()
    private val mediaFileLocks = SharedMediaFileLocks()
    private val downloads = ChatMediaDownloads(lifetime, ::mediaAllowed,
        request = { ref -> td.send(DownloadFile(fileId = ref.fileId,
            priority = TdDownloadPriority.forKind(ref.kind),
            limit = ref.byteLimit.toLong() + 1, synchronous = false)).mediaEvent() },
        cancel = { id -> td.send(CancelDownloadFile(fileId = id, onlyIfPending = false)) },
        bytes = { ref, file -> checkedChatMediaBytes(databaseDirectory, file.privatePath, ref.byteLimit, ref.isImage || ref.isVoice) },
        fileLocks = mediaFileLocks,
        // Never send an old account's cancellation into a new account whose fileId may match.
        canCancel = { ref -> identityVerified.value && ref.revision >= mediaAccountRevision.value },
        accessGate = identityVerified,
    )
    private val foldersController = TdChatFoldersController(
        scope = lifetime,
        accessProvider = { captureFolderAccess(td, identityProbeVersion.value) },
        concealment = { _previewConcealment.value },
    )
    private fun searchController(
        generation: Long, capturedClient: TdClient? = null,
        current: (() -> Boolean)? = null,
        globalReceipt: PinReceipt? = null,
    ): TdGlobalSearchController {
        val client = capturedClient ?: td
        val probe = identityProbeVersion.value
        val epoch = _authEpoch.value
        fun requestCurrent() = current?.invoke() ?: (client === td && currentMediaAccount(generation) &&
            identityProbeVersion.value == probe && _authEpoch.value == epoch && !shuttingDown && !retiringAccount)
        return TdGlobalSearchController(
        tdProvider = { client },
        onChatLoaded = { chat -> if (requestCurrent()) rememberChat(chat) },
        issueAvatar = { chat ->
            if (requestCurrent()) issued(chat.avatarRef()?.copy(revision = effectiveRevision(chat.id, null)), generation)
            else null
        },
        loadChat = { client, id ->
            if (!requestCurrent()) throw ChatSearchOwnerChanged()
            privacyObservedChat(client, id, generation)
        },
        current = ::requestCurrent,
        concealment = { _previewConcealment.value },
        messageChatAllowed = globalReceipt?.let { receipt -> { chat: Chat ->
            requestCurrent() && chat.canEnterGhostArchive() && globalPrivacyFacts(receipt, chat.id) != null
        } },
        messageRowAllowed = globalReceipt?.let { receipt -> { message: Message ->
            requestCurrent() && message.id > 0L && message.canEnterGlobalSearchContext() &&
                !isDeletedMessage(message.chatId, message.id) &&
                globalPrivacyFacts(receipt, message.chatId)?.allowsPrivacyKey(message.chatId, message.id) == true
        } },
        messagePlaceholderAllowed = globalReceipt?.let { receipt -> { message: Message ->
            requestCurrent() && message.id > 0L && message.canEnterGlobalSearchContext() &&
                !isDeletedMessage(message.chatId, message.id) &&
                _previewConcealment.value.hasActiveConcealment(message.chatId, message.id) &&
                globalPrivacyFacts(receipt, message.chatId)?.allowsConcealedPlaceholderKey(message.chatId, message.id) == true
        } },
        messageDispatch = globalReceipt?.let { receipt -> { request: TdFunction<out TdObject> ->
            scopedGlobalSearchDispatch(receipt, request)
        } },
        messageMetadata = globalReceipt?.let { receipt -> { chat: Chat ->
            identityLock.withLock {
                if (!callPrivacyCurrent(receipt)) throw ChatSearchOwnerChanged()
                if (!chat.canEnterGhostArchive() || globalPrivacyFacts(receipt, chat.id) == null) null
                else {
                    rememberChat(chat)
                    issued(chat.avatarRef()?.copy(revision = effectiveRevision(chat.id, null)), receipt.generation)
                }
            }
        } },
    )
    }
    private val stickerAndVideoNoteController = TdStickerAndVideoNoteController(
        databaseDirectory = databaseDirectory,
        tdProvider = { td },
        scope = lifetime,
        onChatRemembered = ::rememberChat,
        onThumbnailIssued = { ref -> issued(ref?.copy(revision = effectiveRevision(ref.chatId, ref.messageId))) },
        fileLocks = mediaFileLocks,
        accessGate = identityVerified,
        loadChat = { client, id -> privacyObservedChat(client, id) },
    )
    @Volatile private var voiceNoteSender = TdVoiceNoteSender(td)

    @Volatile private var interactionsCache: Pair<TdClient, com.beykus.beygram.kmp.interactions.TdMessageInteractions>? = null
    @Volatile private var proxyCache: Pair<TdClient, com.beykus.beygram.kmp.proxy.TdProxyGateway>? = null

    /** Message actions (reply, edit, delete, forward, reactions) for the chat UI. */
    fun messageInteractions(): com.beykus.beygram.kmp.interactions.MessageInteractionsGateway {
        val current = td
        interactionsCache?.let { if (it.first === current) return it.second }
        val created = com.beykus.beygram.kmp.interactions.TdMessageInteractions(current) { id ->
            privacyObservedChat(current, id)
        }
        interactionsCache = current to created
        return created
    }

    /** TDLib proxy management (GetProxies/AddProxy/EditProxy/EnableProxy/DisableProxy/RemoveProxy/PingProxy). */
    fun proxy(): com.beykus.beygram.kmp.proxy.ProxyGateway {
        val current = td
        proxyCache?.let { if (it.first === current) return it.second }
        val created = com.beykus.beygram.kmp.proxy.TdProxyGateway(current)
        proxyCache = current to created
        return created
    }

    private fun rememberChat(chat: Chat) {
        if (!identityVerified.value || mediaResetting.value) return
        if (chat.supportsAppMedia()) {
            allowedChats.update { it + (chat.id to true) }
        } else {
            allowedChats.update { it + (chat.id to false) }
            val rev = mediaRevision.updateAndGet { it + 1 }
            chatMediaRevisions.update { it + (chat.id to rev) }
            issuedMedia.update { refs -> refs.filterNot { it.chatId == chat.id }.toSet() }
            lifetime.launch { downloads.disallow(chat.id) }
        }
    }

    @Volatile private var notificationsController = createNotificationsController(td)
    private fun createNotificationsController(client: TdClient) = TdNotificationsController(
        td = client, scope = lifetime, onChatLoaded = ::rememberChat,
        issueAvatar = { issued(it.avatarRef()?.copy(revision = effectiveRevision(it.id, null))) },
        loadChat = { source, id -> privacyObservedChat(source, id) },
    )

    internal val triggerWords by lazy {
        TriggerWordsSession(platformTriggerDisk(databaseDirectory),{ triggerIdentityNow(td) },{ nowMillis()/1000L })
    }

    private val tdTriggerWords by lazy {
        TdTriggerWords(triggerWords,lifetime,{ nowMillis()/1000L },::triggerIdentityNow,
            { chat,message -> effectiveRevision(chat,message) },
            { chat,message -> chat !in revokedMediaChats.value && !isDeletedMessage(chat,message) },
            { notificationsController.notificationPresentation.value },
            { native,owner,commit ->
                identityLock.withLock {
                    if (triggerIdentityNow(native.client) == owner && mediaAccountRevision.value == native.generation)
                        commit()
                }
            },
            { native, owner, chat ->
                // TdTriggerWords invokes this only in its exact authority commit.
                observeSharedChatLocked(PinReceipt(native.client, owner.account, owner.epoch, owner.probe, native.generation), chat)
            })

    }

    private fun triggerIdentityNow(source: TdClient): TriggerIdentity? {
        if (!triggerWordsSupported || source !== td || retiringAccount) return null
        val proof = _notificationOwner.value ?: return null
        if (!notificationOwnerCurrent(proof)) return null
        val owner = TriggerIdentity(proof.userId,proof.authEpoch,proof.generation)
        return owner.takeIf { source === td && !retiringAccount && notificationOwnerCurrent(proof) }
    }

    internal val triggerMetadataChanges get() = tdTriggerWords.metadataChanges

    internal fun triggerAlertStillAllowed(alert: TriggerAlert): Boolean {
        val source = td
        val owner = triggerIdentityNow(source) ?: return false
        if (owner != alert.identity) return false
        return tdTriggerWords.stillEligible(alert,TriggerNativeScope(source,owner.account,owner.epoch,mediaAccountRevision.value))
    }

    private fun messageRevisionOf(chat: Long, message: Long): Long =
        mediaRevisions.value[chat]?.get(message) ?: 0L

    private fun isDeletedMessage(chat: Long, message: Long): Boolean =
        deletedMedia.value[chat]?.containsKey(message) == true

    private fun mediaAllowed(ref: ChatMediaRef): Boolean {
        if (!identityVerified.value || mediaResetting.value || ref.revision < mediaAccountRevision.value) return false
        if (_authorizationState.value !is AuthorizationStateReady) return false
        if (ref.chatId in revokedMediaChats.value) return false
        if (ref !in issuedMedia.value) return false
        val chatAllowed = if (ref.chatId == SELF_AVATAR_CHAT_ID && ref.kind == ChatMediaKind.Avatar && ref.messageId == null) {
            selfAvatarAllowed.value
        } else {
            allowedChats.value[ref.chatId] == true
        }
        if (!chatAllowed) return false
        if (ref.revision != effectiveRevision(ref.chatId, ref.messageId)) return false
        if (ref.messageId != null && isDeletedMessage(ref.chatId, ref.messageId)) return false
        return true
    }

    private fun effectiveRevision(chat: Long, message: Long?): Long = maxOf(
        mediaAccountRevision.value,
        chatMediaRevisions.value[chat] ?: 0L,
        message?.let { messageRevisionOf(chat, it) } ?: 0L,
    )

    private suspend fun denyMediaChat(chat: Long) {
        allowedChats.update { it + (chat to false) }
        val rev = mediaRevision.updateAndGet { it + 1 }
        chatMediaRevisions.update { it + (chat to rev) }
        issuedMedia.update { refs -> refs.filterNot { it.chatId == chat }.toSet() }
        downloads.disallow(chat)
    }

    override fun voiceStillAllowed(ref: ChatMediaRef): Boolean =
        ref.kind == ChatMediaKind.Voice && ref.messageId != null && mediaAllowed(ref)

    override suspend fun validateVoice(ref: ChatMediaRef): Boolean {
        val messageId = ref.messageId ?: return false
        if (!voiceStillAllowed(ref)) return false
        val chat = loadMediaChat(ref.chatId) ?: return false
        if (!chat.supportsAppMedia() || !voiceStillAllowed(ref)) return false
        val message = try { td.send(GetMessage(chatId = ref.chatId,messageId = messageId)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        val candidate = message?.takeIf { it.id == messageId && it.chatId == ref.chatId }
            ?.mediaSummary(allowed = true)?.file
        if (candidate?.kind != ChatMediaKind.Voice || candidate.fileId != ref.fileId || !candidate.canDownload) {
            revokeMessages(ref.chatId,listOf(messageId),deleted = false)
            return false
        }
        return voiceStillAllowed(ref)
    }

    override suspend fun reportVoiceStarted(ref: ChatMediaRef) {
        val message = ref.messageId ?: return
        if (!validateVoice(ref)) return
        val key = ref.chatId to message
        val allowedToSend = voiceMarkLock.withLock {
            if (!voiceStillAllowed(ref)) return@withLock false
            // Ghost Mode owns the OpenMessageContent signal: never bypass the interceptor, and do not record a
            // "listened" mark when the effect is suppressed (so an explicit user replay under Normal still sends once).
            if (!ghostGateway.allows(GhostEffect.OPEN_CONTENT, ref.chatId)) return@withLock false
            if (key in voiceMarks) return@withLock false
            voiceMarks.add(key)
            true
        }
        if (!allowedToSend) return
        val result = try {
            dispatchGhostChatSignal(current = { voiceStillAllowed(ref) }) { it.openContent(ref.chatId, message) }
        } catch (e: CancellationException) {
            voiceMarkLock.withLock { voiceMarks.remove(key) }
            throw e
        } catch (_: Exception) {
            voiceMarkLock.withLock { voiceMarks.remove(key) }
            return
        }
        if (result != GhostRequestResult.Sent) {
            voiceMarkLock.withLock { voiceMarks.remove(key) }
        }
    }

    private suspend fun loadMediaChat(chat: Long, generation: Long = mediaAccountRevision.value): Chat? {
        if (!currentMediaAccount(generation)) return null
        val native = try { privacyObservedChat(td, chat, generation) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (currentMediaAccount(generation)) denyMediaChat(chat)
            return null
        }
        if (!currentMediaAccount(generation)) return null
        if (native.supportsAppMedia()) allowedChats.update {
            if (currentMediaAccount(generation)) it + (chat to true) else it
        } else denyMediaChat(chat)
        return native
    }

    private fun issued(ref: ChatMediaRef?, generation: Long = mediaAccountRevision.value): ChatMediaRef? {
        if (ref?.canDownload == true) {
            if (!currentMediaAccount(generation) || ref.revision < generation) return ref.copy(canDownload = false)
            issuedMedia.update { current ->
                if (!currentMediaAccount(generation)) current
                else ChatMediaLedger.boundGrants(previous = current, added = ref) { live -> downloads.isObserved(live) }
            }
        }
        return ref
    }

    private suspend fun revokeMessages(chat: Long, ids: Collection<Long>, deleted: Boolean): Long? {
        if (ids.isEmpty()) return null
        val next = mediaRevision.updateAndGet { it + 1 }
        val values = ids.associateWith { next }
        mediaRevisions.update { previous -> ChatMediaLedger.putPerChat(previous, chat, values) }
        if (deleted) {
            deletedMedia.update { previous -> ChatMediaLedger.putPerChat(previous, chat, ids.associateWith { true }) }
        }
        fun affected(ref: ChatMediaRef) = ref.chatId == chat && ref.messageId?.let(ids::contains) == true
        issuedMedia.update { refs -> refs.filterNot(::affected).toSet() }
        downloads.invalidate(::affected)
        return next
    }

    private fun musicAuthorityNow(): MusicAuthority? = verifiedMusicAuthority.value?.takeIf {
        supportsTelegramMusicFiles && !shuttingDown && identityVerified.value && !mediaResetting.value &&
            _authorizationState.value is AuthorizationStateReady && it.client === td &&
            it.client.authorizationState.value is AuthorizationStateReady &&
            currentMediaAccount(it.generation) && it.identity.epoch == _authEpoch.value &&
            it.identity.probe == identityProbeVersion.value
    }

    private fun musicCurrent(authority: MusicAuthority): Boolean = musicAuthorityNow() === authority
    private fun musicAllowed(grant: MusicGrant): Boolean =
        musicCurrent(grant.authority) && grant in musicGrants.value && mediaAllowed(grant.ref) &&
            // The media check reads separate state; a denial may have revoked
            // this grant in the meantime. Linearize the final grant check last.
            musicCurrent(grant.authority) && grant in musicGrants.value

    private fun retireMusicAuthority() {
        verifiedMusicAuthority.value = null
        musicFactsRevision.update { it+1L }
        musicGrants.value = emptySet()
        musicTransfers.value = emptyMap()
        deniedMusic.value = emptySet()
        musicDenialHistory.update { it.copy(events = emptyList()) }
    }

    private fun recordMusicDenial(authority: MusicAuthority,chat: Long,message: Long? = null) {
        if (!musicCurrent(authority)) return
        val denial = TelegramMusicDenial(authority.identity,chat,message)
        musicDenialHistory.update { if (musicCurrent(authority)) it.append(denial) else it }
        deniedMusic.update { if (musicCurrent(authority)) (it.toList().takeLast(159)+denial).toSet() else it }
    }

    private data class MusicInvalidation(val chat: Long,val messages: Collection<Long>? = null,val denied: Boolean)

    // Caller holds identityLock and checks the immutable receipt authority.
    private fun invalidateMusic(authority: MusicAuthority,chat: Long, messages: Collection<Long>? = null, denied: Boolean = false) {
        // Revoke the lock-free playback grant before publishing the search
        // invalidation signal. Observers of an invalid search must never still
        // see an authorized matching playback grant.
        musicGrants.update { grants -> grants.filterNot {
            it.authority === authority && it.origin.chat == chat && (messages == null || it.origin.message in messages)
        }.toSet() }
        musicFactsRevision.update { it+1L }
        if (denied) {
            if (messages == null) recordMusicDenial(authority,chat)
            else messages.forEach { recordMusicDenial(authority,chat,it) }
        }
    }

    // tdlib-kmp SuspendTdClient.send synchronously dispatches TdLib.send before its first
    // suspension. Start under the identity lock, await outside it; never dispatch using dynamic td.
    private suspend fun <T> musicRequest(authority: MusicAuthority, allowed: () -> Boolean = { true },
                                          send: suspend (TdClient) -> T): T? = supervisorScope {
        val request = identityLock.withLock {
            if (!musicCurrent(authority) || !allowed()) null
            else async(start = CoroutineStart.UNDISPATCHED) { send(authority.client) }
        } ?: return@supervisorScope null
        val result = request.await()
        if (musicCurrent(authority) && allowed()) result else null
    }

    internal val telegramMusicGateway: TelegramMusicGateway = object : TelegramMusicGateway {
        override val supported get() = supportsTelegramMusicFiles
        override val identity: Flow<TelegramMusicIdentity?> = verifiedMusicAuthority.map { musicAuthorityNow()?.identity }.distinctUntilChanged()
        override val denials: Flow<Set<TelegramMusicDenial>> = deniedMusic.asStateFlow()
        override val connected: Flow<Boolean> = connectionState.map { it == TdConnectionStatus.Ready }.distinctUntilChanged()
        override val authorityChanges: Flow<Unit> = merge(
            identity.map { Unit },musicGrants.map { Unit },issuedMedia.map { Unit },
            mediaRevision.map { Unit },revokedMediaChats.map { Unit },
        )
        override fun currentIdentity() = musicAuthorityNow()?.identity
        override fun connectedNow() = connectionState.value == TdConnectionStatus.Ready
        override fun validClick(identity: TelegramMusicIdentity,ref: com.beykus.beygram.kmp.ui.UiMediaRef): Boolean {
            val authority = musicAuthorityNow() ?: return false
            if (authority.identity != identity || ref.musicProbe != identity.probe ||
                ref.kind != com.beykus.beygram.kmp.ui.UiMediaKind.Audio || !ref.allowed) return false
            val grant = ChatMediaRef(ref.chat,ref.file,ChatMediaKind.Audio,ref.bytes,ref.width,ref.height,
                ref.allowed,ref.message,ref.revision,ref.musicProbe)
            return mediaAllowed(grant)
        }
        override val librarySupported get() = supportsTelegramMusicFiles
        override val recentSupported get() = supportsTelegramMusicFiles
        override val denialReceipts: Flow<TelegramMusicDenialHistory> = musicDenialHistory.asStateFlow()

        // Both discovery and recent origins use exactly one authority, fresh policy
        // validator, shared bounded denial proof and atomic metadata publication.
        // Called with identityLock already held; actual reads happen outside it.
        private fun librarySession(
            authority: MusicAuthority, query: String, maxRows: Int = TELEGRAM_LIBRARY_MAX_ROWS,
            fetch: suspend (String, () -> Boolean) -> TelegramMusicLibraryRawPage?,
        ): TelegramMusicLibrarySearch {
            val identity = authority.identity
            val version = musicFactsRevision.value
            val denialCursor = musicDenialHistory.value.sequence
            fun current() = musicCurrent(authority) && musicFactsRevision.value == version && connectedNow()
            val validity = combine(verifiedMusicAuthority, musicFactsRevision, connectionState, musicDenialHistory) { _, _, _, _ -> current() }
            return OwnedTelegramMusicLibrarySearch(identity,query,::current,validity,
                fetch = { offset,wanted -> fetch(offset) { current() && wanted() } },
                validate = { origin, wanted ->
                    when (val result = currentMusicAudio(authority, origin, issueRef = false,
                        expectedFacts = version, stillWanted = { current() && wanted() })) {
                        is MusicAudioResult.Denied -> TelegramMusicLibraryValidation.Denied(result.chatWide)
                        MusicAudioResult.Unavailable -> TelegramMusicLibraryValidation.Unavailable
                        is MusicAudioResult.Found -> {
                            val audio = result.audio.audio
                            TelegramMusicLibraryValidation.Found(TelegramMusicLibraryMetadata(
                                fileId = result.audio.ref.fileId,
                                title = audio.title.ifBlank { audio.fileName.ifBlank { "Аудио" } }.take(256),
                                artist = audio.performer.orEmpty().take(256),
                                durationMs = audio.duration.takeIf { it > 0 }?.times(1_000L),
                            ))
                        }
                    }
                },
                sharedDenialsNow = { musicDenialHistory.value.since(denialCursor,identity) },
                publish = { action -> identityLock.withLock { action() } },
                maxRows = maxRows,
            )
        }

        override suspend fun openLibrarySearch(query: String, identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? =
            identityLock.withLock {
                val needle = query.trim()
                if (needle.isBlank() || needle.length > TELEGRAM_LIBRARY_QUERY_LIMIT || !connectedNow()) return@withLock null
                val authority = musicAuthorityNow()?.takeIf { it.identity == identity } ?: return@withLock null
                librarySession(authority,needle) { offset,wanted ->
                    val found = musicRequest(authority,wanted) { client ->
                        client.send(SearchMessages(
                            chatList = null, query = needle, offset = offset,
                            limit = TELEGRAM_LIBRARY_PAGE_SIZE, filter = SearchMessagesFilterAudio,
                            chatTypeFilter = null, minDate = 0, maxDate = 0,
                        ))
                    }
                    found?.let { page ->
                        // Search responses are only candidate origins and never the displayed metadata.
                        TelegramMusicLibraryRawPage(
                            page.messages.asSequence().take(TELEGRAM_LIBRARY_PAGE_SIZE).filterNotNull()
                                .filter { it.id > 0L && it.chatId != 0L && it.content is MessageAudio && it.canEnterMusicLibrary() }
                                .map { TelegramMusicOrigin(authority.owner,it.chatId,it.id) }.toList(),
                            page.nextOffset,
                        )
                    }
                }
            }

        override suspend fun openRecentLibrary(origins: List<TelegramMusicOrigin>, identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? =
            identityLock.withLock {
                if (!connectedNow() || origins.size > TELEGRAM_RECENT_LIMIT ||
                    origins.any { !it.valid || it.owner != identity.owner } ||
                    origins.distinct().size != origins.size) return@withLock null
                val authority = musicAuthorityNow()?.takeIf { it.identity == identity } ?: return@withLock null
                // Immutable account-scoped input, newest first. No SearchMessages or file request.
                val stored = origins.toList()
                librarySession(authority,"",maxRows = TELEGRAM_RECENT_LIMIT) { offset,wanted ->
                    val start = if (offset.isEmpty()) 0 else offset.toIntOrNull()
                    if (!wanted() || start == null || start !in 0..stored.size) null
                    else {
                        val page = stored.drop(start).take(TELEGRAM_LIBRARY_PAGE_SIZE)
                        val next = start + page.size
                        TelegramMusicLibraryRawPage(page,if (next < stored.size) next.toString() else "")
                    }
                }
            }

        override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup {
            val authority = identityLock.withLock {
                musicAuthorityNow()?.takeIf { it.identity == identity && origin.valid && origin.owner == it.owner }
            } ?: return TelegramMusicLookup.Unavailable
            val resolved = when (val result = currentMusicAudio(authority,origin)) {
                is MusicAudioResult.Found -> result.audio
                is MusicAudioResult.Denied -> return TelegramMusicLookup.Denied
                MusicAudioResult.Unavailable -> return TelegramMusicLookup.Unavailable
            }
            val grant = MusicGrant(authority,origin,resolved.ref)
            val added = identityLock.withLock {
                if (!musicCurrent(authority) || resolved.factsRevision != musicFactsRevision.value || !mediaAllowed(resolved.ref)) false
                else {
                    musicGrants.update { previous ->
                        (previous.toList().takeLast(MAX_TELEGRAM_MUSIC_ITEMS*2-1)+grant).toSet()
                    }
                    true
                }
            }
            if (!added || !musicAllowed(grant)) return TelegramMusicLookup.Unavailable
            val audio = resolved.audio
            return TelegramMusicLookup.Found(TelegramMusicTrack(origin,resolved.ref.fileId,
                audio.title.ifBlank { audio.fileName.ifBlank { "Аудио" } },
                audio.performer.orEmpty(), audio.duration.takeIf { it > 0 }?.times(1_000L),
                allowed = { musicAllowed(grant) },
                prepare = { prepareMusicFile(grant) }))
        }
    }

    private data class MusicAudio(val audio: Audio,val ref: ChatMediaRef,val factsRevision: Long)
    private sealed interface MusicAudioResult {
        data class Found(val audio: MusicAudio) : MusicAudioResult
        data class Denied(val chatWide: Boolean) : MusicAudioResult
        data object Unavailable : MusicAudioResult
    }

    /** Authoritative negative facts clear only the same verified owner's matching saved origin. */
    private suspend fun currentMusicAudio(
        authority: MusicAuthority, origin: TelegramMusicOrigin,
        issueRef: Boolean = true, expectedFacts: Long? = null,
        stillWanted: () -> Boolean = { true },
    ): MusicAudioResult {
        val unavailable = MusicAudioResult.Unavailable
        if (!musicCurrent(authority) || origin.owner != authority.owner) return unavailable
        val version = expectedFacts ?: musicFactsRevision.value
        fun current() = musicCurrent(authority) && musicFactsRevision.value == version && stillWanted()
        suspend fun denied(chatWide: Boolean = false): MusicAudioResult = identityLock.withLock {
            if (!current()) return@withLock unavailable
            // Publish denial receipts only after revoking matching playback grants.
            musicGrants.update { grants -> grants.filterNot {
                it.authority === authority && it.origin.chat == origin.chat && (chatWide || it.origin == origin)
            }.toSet() }
            if (chatWide) recordSharedChatDenialLocked(PinReceipt(authority.client, authority.owner,
                authority.identity.epoch, authority.identity.probe, authority.generation), origin.chat)
            recordMusicDenial(authority,origin.chat,if (chatWide) null else origin.message)
            MusicAudioResult.Denied(chatWide)
        }
        val chat = try { musicRequest(authority,{ current() }) { it.send(GetChat(chatId = origin.chat)) } ?: return unavailable }
            catch (e: CancellationException) { throw e }
            catch (e: TdException) { return if (e.code == 404) denied(chatWide = true) else unavailable }
            catch (_: Exception) { return unavailable }
        if (!current() || chat.id != origin.chat) return unavailable
        if (!chat.canEnterGhostArchive() || origin.chat in revokedMediaChats.value) return denied(chatWide = true)
        val revision = effectiveRevision(origin.chat,origin.message)
        fun fresh() = current() && revision == effectiveRevision(origin.chat,origin.message)
        val message = try { musicRequest(authority,{ fresh() }) {
            it.send(GetMessage(chatId = origin.chat,messageId = origin.message))
        } ?: return unavailable }
            catch (e: CancellationException) { throw e }
            catch (e: TdException) { return if (e.code == 404 && fresh()) denied() else unavailable }
            catch (_: Exception) { return unavailable }
        if (!fresh() || message.chatId != origin.chat || message.id != origin.message) return unavailable
        if (isDeletedMessage(origin.chat,origin.message) || !message.canEnterMusicLibrary()) return denied()
        val audio = (message.content as? MessageAudio)?.audio ?: return denied()
        val ref = message.mediaSummary(allowed = true)?.file?.copy(messageId = origin.message,revision = revision,
            musicProbe = authority.identity.probe) ?: return denied()
        if (!ref.canDownload || ref.kind != ChatMediaKind.Audio || ref.sizeBytes?.let { it > ref.byteLimit } == true) return denied()
        return identityLock.withLock {
            if (!fresh()) return@withLock unavailable
            // Search is metadata-only. It shares all fresh identity/policy/size checks,
            // but must neither issue a UI media grant nor change the allowed-chat ledger.
            if (!issueRef) return@withLock MusicAudioResult.Found(MusicAudio(audio,ref,version))
            allowedChats.update { it+(origin.chat to true) }
            val issuedRef = issued(ref,authority.generation) ?: return@withLock unavailable
            if (!fresh() || !mediaAllowed(issuedRef)) unavailable
            else MusicAudioResult.Found(MusicAudio(audio,issuedRef,version))
        }
    }

    // A music request cannot use the generic scheduler's dynamic-client callback. Share its
    // existing exclusive native-file lock; a current captured authority owns each dispatch.
    // UpdateFile is only a wake-up signal; no event path can become a playback source.
    private suspend fun downloadMusic(grant: MusicGrant): Boolean = mediaFileLocks.withLock(grant.ref.fileId) {
        if (!musicAllowed(grant)) return@withLock false
        val current = (currentMusicAudio(grant.authority,grant.origin) as? MusicAudioResult.Found)?.audio ?: return@withLock false
        if (current.ref.fileId != grant.ref.fileId || current.ref.revision != grant.ref.revision || !musicAllowed(grant)) return@withLock false
        if (current.audio.audio.local.isDownloadingCompleted) return@withLock true
        val transfer = MusicTransfer(grant)
        val id = grant.ref.fileId
        musicTransfers.update { it+(id to transfer) }
        var dispatched = false
        var completed = false
        try {
            completed = withTimeoutOrNull(20_000) {
                val initial = musicRequest(grant.authority,{ musicAllowed(grant) }) { client ->
                    dispatched = true
                    client.send(DownloadFile(fileId = id,priority = TdDownloadPriority.forKind(ChatMediaKind.Audio),
                        limit = grant.ref.byteLimit.toLong()+1,synchronous = false)).mediaEvent()
                } ?: return@withTimeoutOrNull false
                transfer.update.compareAndSet(null,initial)
                combine(transfer.update,verifiedMusicAuthority,musicGrants,issuedMedia) { file,_,_,_ ->
                    if (!musicAllowed(grant)) false
                    else if (file == null) null
                    else if (file.id != id || file.bytes?.let { it > grant.ref.byteLimit } == true ||
                        file.downloaded > grant.ref.byteLimit) false
                    else if (file.complete) true
                    else if (!file.active) false
                    else null
                }.filterNotNull().first()
            } == true
            completed && musicAllowed(grant)
        } finally {
            musicTransfers.update { if (it[id] === transfer) it-id else it }
            if (dispatched && !completed) withContext(NonCancellable) {
                withTimeoutOrNull(3_000) {
                    try { musicRequest(grant.authority) { it.send(CancelDownloadFile(fileId = id,onlyIfPending = false)) } }
                    catch (e: CancellationException) { throw e } catch (_: Exception) {}
                }
            }
        }
    }

    private suspend fun prepareMusicFile(grant: MusicGrant): MusicMedia.Local? {
        if (!musicAllowed(grant)) return null
        if (!downloadMusic(grant)) return null
        val fresh = (currentMusicAudio(grant.authority,grant.origin) as? MusicAudioResult.Found)?.audio ?: return null
        if (fresh.ref.fileId != grant.ref.fileId || fresh.ref.revision != grant.ref.revision || !musicAllowed(grant)) return null
        val file = try { musicRequest(grant.authority,{ musicAllowed(grant) }) { it.send(GetFile(fileId = grant.ref.fileId)) } ?: return null }
             catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        if (file.id != grant.ref.fileId || !file.local.isDownloadingCompleted || !musicAllowed(grant)) return null
        if (file.mediaEvent().let { it.bytes?.let { size -> size > grant.ref.byteLimit } == true || it.downloaded > grant.ref.byteLimit }) return null
        val path = checkedTelegramMusicPath(databaseDirectory,file.local.path,grant.ref.byteLimit) ?: return null
        if (!musicAllowed(grant)) return null
        // Artwork is an optional capability on this already-prepared exact file only.
        // Metadata/library inspection never invokes it or creates another native request.
        val artwork = telegramEmbeddedArtworkSource(databaseDirectory,path,grant.ref.byteLimit) { musicAllowed(grant) }
        return MusicMedia.Local(path,artwork)
    }

    override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = downloads.observe(ref)

    /** Low-priority background warm-up for visible chat avatars and message thumbnails. */
    fun prefetchMedia(refs: Collection<ChatMediaRef>) {
        downloads.prefetch(refs)
    }

    internal suspend fun clearMediaMemoryCaches() {
        downloads.clearMemoryCache()
        stickerAndVideoNoteController.clearMemoryCache()
    }

    init {
        if (persistGhost) {
            GhostModePersistence(platformGhostModeStorage(databaseDirectory), ghostController).attach(lifetime)
        }
        // This subscription is independent of the currently visible chat.
        updatesJob = startCollectingUpdates(td)
        // Chat Memory archive keeps nothing while both preservation switches are off.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            ghostController.state.collect { config ->
                if (!config.preserveDeletedMessages && !config.preserveEditedMessages) archiveLock.withLock {
                    archiveRevision++
                    archive.clearAll()
                }
            }
        }
        // Presence: only force offline while hideOnline (or failClosed) is active. Normal config sends no SetOption,
        // identical to the pre-Ghost gateway; turning the switch off restores online after a forced offline.
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            // Cancellation of a send waiting for acknowledgement cannot undo a request
            // that has already reached TDLib. Track an attempted offline transition before
            // suspension. Reconcile every effective policy change without relying on a
            // previous, possibly interrupted acknowledgement.
            var mayBeForcedOffline = false
            combine(_authorizationState, ghostController.state) { auth, config ->
                (auth is AuthorizationStateReady) to GhostPolicy.allows(config, GhostEffect.ONLINE, null)
            }
                .distinctUntilChanged()
                .collectLatest { (ready, allowed) ->
                    if (!ready) {
                        mayBeForcedOffline = false
                        return@collectLatest
                    }
                    if (!allowed) {
                        mayBeForcedOffline = true
                        while (true) {
                            val sent = try {
                                ghostGateway.setOnline(false) == GhostRequestResult.Sent
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
                            if (sent) break
                            delay(ONLINE_RETRY_DELAY_MS)
                        }
                    } else if (mayBeForcedOffline) {
                        while (true) {
                            val sent = try {
                                ghostGateway.setOnline(true) == GhostRequestResult.Sent
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
                            if (sent) {
                                mayBeForcedOffline = false
                                break
                            }
                            delay(ONLINE_RETRY_DELAY_MS)
                        }
                    }
                }
        }
    }

    private fun startCollectingUpdates(client: TdClient): Job =
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            client.updates.collect { update -> handleUpdate(client,update) }
        }

    private suspend fun handleUpdate(source: TdClient, update: Update) {
        if (source !== td || retiringAccount) return
        val receivedProbe = identityProbeVersion.value
        val draftAccess = captureDraftAccess(source, receivedProbe)
        // Bind folder updates to receipt-time source and probe, before any suspending handler.
        val folderAccess = captureFolderAccess(source, receivedProbe)
        val heldFolderReceipt = if (update is UpdateChatFolders)
            heldFolderProbe.value?.takeIf { it.source === source } else null
        // Capture at receipt, before any suspension. An event from a retired native
        // source/probe may not invalidate the same numeric chat/message in a newer session.
        val receivedGeneration = mediaAccountRevision.value
        val receivedPreviewVersion = _previewConcealment.value.version
        // Preview receipts publish before any suspending update handler or
        // result hydration can expose the old snippet. A generation reset
        // advances the same ledger and discards retired-account receipt IDs.
        if (update is UpdateMessageContent) {
            val concealed = update.newContent.hasConcealedDisplayText()
            _previewConcealment.update { snapshot ->
                if (source === td && mediaAccountRevision.value == receivedGeneration && !retiringAccount && !shuttingDown)
                    snapshot.record(update.chatId, update.messageId, concealed)
                else snapshot
            }
        }
        val receivedMusic = musicAuthorityNow()?.takeIf { it.client === source }
        val receivedTransfer = (update as? UpdateFile)?.file?.id?.let { id ->
            musicTransfers.value[id]?.takeIf { it.authority === receivedMusic }
        }
        val observeTrigger = triggerWordsSupported && tdTriggerWords.observesReceipt(update)
        val triggerEpoch = _authEpoch.value
        val triggerProbe = identityProbeVersion.value
        val receivedTrigger = if (observeTrigger) triggerIdentityNow(source) else null
        val triggerScope = receivedTrigger?.let { TriggerNativeScope(source,it.account,it.epoch,receivedGeneration) }
        val receivedTriggerPrivacy = (update as? UpdateNewMessage)?.message?.let { effectiveRevision(it.chatId,it.id) }
        val muteOwner = _notificationOwner.value
        val muteUpdate = update is UpdateNewChat || update is UpdateScopeNotificationSettings ||
            update is UpdateChatNotificationSettings || update is UpdateChatHasProtectedContent || update is UpdateChatBlockList ||
            update is UpdateUser
        fun sameMediaSource() = source === td && mediaAccountRevision.value == receivedGeneration && !shuttingDown
        val pinReceipt = PinReceipt(source, documentOwner.value, _authEpoch.value, identityProbeVersion.value, receivedGeneration)
        val pinScope = pinAffectedScope(update)
        var pinnedUpdate: PinUpdate? = null
        var renameUpdateToken: Any? = null
        try {
        if (update is UpdateChatFolders) identityLock.withLock {
            if (folderAccess?.current() == true) {
                val token = Any()
                renameUpdateToken = token
                folderRenamePendingUpdate.value = token
                folderRenameReceipt.value += 1L
            }
        }
        val receivedTriggerMetadata = if (observeTrigger || muteUpdate || pinScope != null || update is UpdateMessageInteractionInfo ||
            update is UpdateUser || update is UpdateUserFullInfo) identityLock.withLock {
            if (muteUpdate && muteOwner != null && muteOwnerCurrent(muteOwner, source))
                ownedChatMutes.receive(muteOwner, update)
            if (pinScope != null) pinnedUpdate = beginPinnedUpdateLocked(pinReceipt, update, pinScope)
            observeBotCommandUpdateLocked(pinReceipt, update)
            if (update is UpdateMessageInteractionInfo) {
                val summary = update.interactionInfo?.reactions
                val oversized = (summary?.reactions?.size ?: 0) > PIN_RECEIPT_FACT_LIMIT
                val filters = if (!oversized && summary?.canGetAddedReactions == true)
                    summary.reactions.orEmpty().mapNotNull { reaction ->
                        if (reaction.totalCount > 0) reaction.type.participantReaction() else null
                    }.toSet()
                else emptySet()
                val sequence = ++reactionReceiptSequence
                recordReactionFactsLocked(pinReceipt, { facts, conservative ->
                    if (oversized) ReactionReceiptFacts(exhausted = true)
                    else facts.receiveSummary(update.chatId, update.messageId, ReactionSummaryReceipt(sequence, filters), conservative)
                }, { it.chat == update.chatId && it.reactionTarget == update.messageId })
            }
            if (update is UpdateUser && (!update.user.haveAccess || update.user.type is UserTypeDeleted))
                denyReactionUserLocked(pinReceipt, update.user.id)
            if (!observeTrigger) return@withLock null
            // No network or disk call in this receipt transaction. Drop a retired
            // collector/probe rather than poisoning the current account's ledger.
            if (!sameMediaSource() || _authEpoch.value != triggerEpoch) null
            else if (identityProbeVersion.value != triggerProbe || triggerIdentityNow(source) != receivedTrigger) {
                // A same-scope probe transition may have made this receipt ambiguous.
                // Keep only an unverified hold barrier, never its specific privacy facts.
                tdTriggerWords.observeReceipt(source,null,triggerEpoch,receivedGeneration,update)
                null
            } else tdTriggerWords.observeReceipt(source,triggerScope,triggerEpoch,receivedGeneration,update)
        } else null
        // The extra receipt lock may have waited for an account/source change.
        // Match the existing post-archive fence before touching archive facts too.
        if (!acceptUpdateSource(source === td,update is UpdateAuthorizationState,mediaAccountRevision.value == receivedGeneration,retiringAccount)) return
        if (receivedMusic != null) {
            val event = when (update) {
                is UpdateNewChat -> if (!update.chat.canEnterGhostArchive())
                    MusicInvalidation(update.chat.id,denied = true) else null
                is UpdateNewMessage -> if (!update.message.canEnterMusicLibrary())
                    MusicInvalidation(update.message.chatId,listOf(update.message.id),true) else null
                is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) MusicInvalidation(update.chatId,denied = true) else null
                is UpdateChatMessageAutoDeleteTime -> if (update.messageAutoDeleteTime > 0) MusicInvalidation(update.chatId,denied = true) else null
                is UpdateMessageEphemeralContent -> MusicInvalidation(update.chatId,listOf(update.messageId),true)
                is UpdateMessageContent -> MusicInvalidation(update.chatId,listOf(update.messageId),update.newContent !is MessageAudio)
                is UpdateDeleteMessages -> if (!update.fromCache) MusicInvalidation(update.chatId,update.messageIds.toList(),true) else null
                else -> null
            }
            if (event != null) identityLock.withLock {
                if (sameMediaSource() && musicCurrent(receivedMusic))
                    invalidateMusic(receivedMusic,event.chat,event.messages,event.denied)
            }
        }
        // Apply privacy revocations before emitting a chat-change event or processing
        // any related timeline update. No disk or network call runs inside this lock.
        when (update) {
            is UpdateNewChat -> archiveLock.withLock {
                archiveRevision++
                applyArchiveChatFacts(update.chat)
            }
            is UpdateChatHasProtectedContent -> archiveLock.withLock {
                if (update.hasProtectedContent) archiveProtectedChats.add(update.chatId)
                else archiveProtectedChats.remove(update.chatId)
                invalidateArchiveChat(update.chatId)
            }
            is UpdateChatMessageAutoDeleteTime -> archiveLock.withLock {
                if (update.messageAutoDeleteTime > 0) archiveAutoDeleteChats.add(update.chatId)
                else archiveAutoDeleteChats.remove(update.chatId)
                invalidateArchiveChat(update.chatId)
            }
            is UpdateMessageEphemeralContent -> archiveLock.withLock {
                archiveRevision++
                archive.forget(update.chatId, listOf(update.messageId))
            }
            // Forget earlier raw versions before a concealed edit can publish a refresh.
            is UpdateMessageContent -> {
                val concealed = update.newContent.hasConcealedDisplayText()
                if (concealed) archiveLock.withLock {
                    archiveRevision++
                    archive.forget(update.chatId, listOf(update.messageId))
                }
            }
            else -> Unit
        }
        if (!acceptUpdateSource(source === td,update is UpdateAuthorizationState,mediaAccountRevision.value == receivedGeneration,retiringAccount)) return
        var restartClosedClient: TdClient? = null
        var resetUnsupportedClient: TdClient? = null
        when (update) {
            is UpdateNewMessage -> changedChatIdsFlow.tryEmit(update.message.chatId)
            is UpdateMessageSendSucceeded -> changedChatIdsFlow.tryEmit(update.message.chatId)
            is UpdateMessageSendFailed -> changedChatIdsFlow.tryEmit(update.message.chatId)
            is UpdateChatLastMessage -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateMessageContent -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateMessageEdited -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateChatReadOutbox -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateChatHasProtectedContent -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateChatMessageAutoDeleteTime -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateMessageEphemeralContent -> changedChatIdsFlow.tryEmit(update.chatId)
            is UpdateDeleteMessages -> {
                changedChatIdsFlow.tryEmit(update.chatId)
                if (!update.fromCache) removedTimelineRowsFlow.tryEmit(update.chatId to update.messageIds.toList())
            }
            else -> Unit
        }
        when (update) {
            is UpdateFile -> identityLock.withLock {
                if (!sameMediaSource()) return@withLock
                val file = update.file.mediaEvent()
                downloads.update(file)
                if (receivedTransfer != null && receivedMusic != null && musicCurrent(receivedMusic) &&
                    musicTransfers.value[file.id] === receivedTransfer && musicAllowed(receivedTransfer.grant)) {
                    receivedTransfer.update.value = file
                }
            }
            is UpdateConnectionState -> _connectionState.value = update.state.toConnectionStatus()
            is UpdateChatHasProtectedContent -> identityLock.withLock {
                if (!sameMediaSource()) return@withLock
                if (update.hasProtectedContent) {
                    revokedMediaChats.update { it + update.chatId }
                    denyMediaChat(update.chatId)
                } else revokedMediaChats.update { it - update.chatId }
            }
            is UpdateAuthorizationState -> {
                val next = update.authorizationState
                if (handleAuthorizationUpdate(source, update) && source === td) {
                    if (next is AuthorizationStateClosed && !shuttingDown) restartClosedClient = source
                    if (isUnsupportedAuthorization(next)) resetUnsupportedClient = source
                }
            }
            is UpdateMessageSendSucceeded -> completeOwnedDocument(source,UploadKey(update.message.chatId, update.oldMessageId))
            is UpdateMessageSendFailed -> completeOwnedDocument(source,UploadKey(update.message.chatId, update.oldMessageId))
            is UpdateNewMessage -> archiveLock.withLock {
                val message = update.message
                val previewHidden = _previewConcealment.value.masks(message.chatId, message.id, receivedPreviewVersion)
                if (mayArchive(message.chatId) && !message.isOutgoing && message.canRetainGhostBody() && !previewHidden) {
                    archive.remember(message.chatId, listOf(message.toGhostSnapshot()))
                } else if (!message.canRetainGhostBody()) {
                    archiveRevision++
                    archive.forget(message.chatId, listOf(message.id))
                }
            }
            is UpdateMessageContent -> {
                identityLock.withLock {
                    if (!sameMediaSource()) return@withLock
                    revokeMessages(update.chatId, listOf(update.messageId), deleted = false)?.let { revision ->
                        timelineEdits.tryEmit(TimelineEdited(update.chatId, update.messageId, revision,
                            concealPrevious = update.newContent.hasConcealedDisplayText()))
                    }
                }
                // This update carries only content, not current canBeSaved/ephemeral
                // metadata. Keep the previously eligible copy, but take new text only
                // from a verified full message in historyPage.
                archiveLock.withLock {
                    if (mayArchive(update.chatId)) archive.onEdited(update.chatId, update.messageId, nowMillis())
                }
            }
            is UpdateMessageEdited -> {
                // TDLib emits UpdateMessageContent alongside UpdateMessageEdited for text edits; media revocation
                // and TimelineEdited are driven by UpdateMessageContent so we do not double-revoke/double-emit here.
                archiveLock.withLock {
                    if (mayArchive(update.chatId)) archive.onEdited(update.chatId, update.messageId, nowMillis())
                }
            }
            is UpdateDeleteMessages -> if (!update.fromCache) {
                // Non-permanent here can mean the chat no longer has access to the message.
                identityLock.withLock {
                    if (sameMediaSource()) revokeMessages(update.chatId, update.messageIds, deleted = true)
                }
                archiveLock.withLock {
                    if (update.isPermanent && mayArchive(update.chatId) && ghostController.config.preserveDeletedMessages) {
                        archive.onDeleted(update.chatId, update.messageIds, nowMillis())
                    } else {
                        // Non-permanent removals can mean loss of access, not an ordinary
                        // deletion. Also fence a history request that already captured
                        // the removed message before this revocation.
                        archiveRevision++
                        archive.forget(update.chatId, update.messageIds)
                    }
                }
                if (update.isPermanent) update.messageIds.forEach { completeOwnedDocument(source,UploadKey(update.chatId, it),boundOnly = true) }
            }
            else -> Unit
        }
        if (draftAccess?.current() == true) {
            when (update) {
                is UpdateChatDraftMessage -> textDrafts.receive(update.chatId, remoteTextDraft(update.draftMessage), draftAccess)
                is UpdateNewChat -> textDrafts.receive(update.chat.id,
                    if (update.chat.type is ChatTypeSecret) RemoteTextDraft.Secret else remoteTextDraft(update.chat.draftMessage),
                    draftAccess)
                is UpdateConnectionState -> if (update.state is ConnectionStateReady) {
                    lifetime.launch { textDrafts.reconnect(draftAccess) }
                }
                else -> Unit
            }
        }
        if (update !is UpdateAuthorizationState && folderAccess?.current() == true &&
            (update !is UpdateChatDraftMessage || draftAccess?.current() == true)) {
            foldersController.handleUpdate(update, folderAccess)
        } else if (update is UpdateChatFolders && heldFolderReceipt != null) {
            receiveHeldFolderUpdate(heldFolderReceipt, update)
        }
        stickerAndVideoNoteController.handleUpdate(update)
        notificationsController.handleUpdate(update)
        if (receivedTrigger != null && triggerScope != null && receivedTriggerPrivacy != null && receivedTriggerMetadata != null &&
            update is UpdateNewMessage && sameMediaSource() && triggerIdentityNow(source) == receivedTrigger)
            tdTriggerWords.receive(triggerScope,receivedTrigger,update.message,receivedTriggerPrivacy,receivedTriggerMetadata)
        if (triggerWordsSupported && update is UpdateAuthorizationState)
            lifetime.launch { triggerWords.refreshIdentity() }
        restartClosedClient?.let { closed ->
            lifetime.launch { restartAfterClosed(closed) }
        }
        resetUnsupportedClient?.let { client ->
            lifetime.launch { resetUnsupportedAuthorization(client) }
        }
        } finally {
            renameUpdateToken?.let { token -> withContext(NonCancellable) {
                identityLock.withLock {
                    if (folderRenamePendingUpdate.value === token) folderRenamePendingUpdate.value = null
                }
            } }
            pinnedUpdate?.let { changed -> withContext(NonCancellable) {
                identityLock.withLock {
                    pendingPinUpdates.value = pendingPinUpdates.value - changed.gate
                    changed.watches.forEach { watch -> watch.version.update { it + 1L } }
                }
            } }
        }
    }

    private suspend fun completeOwnedDocument(source: TdClient, key: UploadKey, boundOnly: Boolean = false) {
        val owner = documentOwner.value ?: return
        val generation = mediaAccountRevision.value
        identityLock.withLock {
            if (source !== td || shuttingDown || documentOwner.value != owner || !currentMediaAccount(generation) ||
                _authorizationState.value !is AuthorizationStateReady) return@withLock
            if (boundOnly) documents.completeIfBound(key) else documents.completeMessage(key)
        }
    }

    private suspend fun receiveHeldFolderUpdate(receipt: HeldFolderProbe, update: UpdateChatFolders) =
        identityLock.withLock {
            if (receipt.source !== td || receipt.probe != identityProbeVersion.value ||
                receipt.epoch != _authEpoch.value || lastSelfUserId != receipt.owner) return@withLock
            if (heldFolderProbe.value === receipt && !identityVerified.value) {
                heldFolderUpdate.value = update
            } else if (identityVerified.value && documentOwner.value == receipt.owner) {
                // GetMe won the lock after this update was received. Apply it as
                // the newest state only if the exact same owner was confirmed.
                captureFolderAccess(receipt.source, receipt.probe)?.let { foldersController.handleUpdate(update, it) }
            }
        }

    private suspend fun handleAuthorizationUpdate(source: TdClient, update: UpdateAuthorizationState): Boolean = identityLock.withLock {
        if (source !== td || retiringAccount) return@withLock false
        val next = update.authorizationState
        activeBotCommandWatch.value?.let(::retireBotCommandWatch)
        // Authorization transitions are source lifecycle events, not media events.
        // Observe their trigger barrier under the handler's own source lock.
        if (triggerWordsSupported) {
            val owner = triggerIdentityNow(source)
            val generation = mediaAccountRevision.value
            tdTriggerWords.observeReceipt(source,owner?.let { TriggerNativeScope(source,it.account,it.epoch,generation) },
                _authEpoch.value,generation,update)
        }
        _notificationOwner.value = null
        ownedChatMutes.clear()
        _notificationSessionRetired.value = next is AuthorizationStateLoggingOut || next is AuthorizationStateWaitPhoneNumber ||
            next is AuthorizationStateWaitCode || next is AuthorizationStateWaitPassword
        archiveIdentity.value = false
        draftReady.value = false
        documentOwner.value = null
        val previous = _authorizationState.value
        val probe = identityProbeVersion.updateAndGet { it + 1L }
        retireMusicAuthority()
        heldFolderUpdate.value = null
        val holding = previous is AuthorizationStateReady && next is AuthorizationStateReady
        heldFolderProbe.value = if (holding) lastSelfUserId?.takeIf { it > 0L }?.let {
            HeldFolderProbe(source, probe, _authEpoch.value, it)
        } else null
        // A duplicate Ready may precede an identity change. Suspend media authority
        // immediately, before the asynchronous identity RPC can return.
        if (holding) identityVerified.value = false
        _authorizationState.value = next
        updateQrAuthorization(next, previous, source)
        _login.value = when {
            qrResetTarget === source && next !is AuthorizationStateReady -> LoginStep.Loading
            qrBootstrapTarget === source && next is AuthorizationStateWaitTdlibParameters -> LoginStep.Loading
            else -> loginStepOf(next)
        }
        if (previous is AuthorizationStateReady && next !is AuthorizationStateReady) {
            _authEpoch.update { it + 1L }
        }
        if (next !is AuthorizationStateReady) {
            clearAccountState()
            // Serialize the shared list reset with identity changes, not a late
            // bare AuthorizationState update from a retired collector.
            foldersController.resetForIdentityChange()
            identityVerified.value = true
        }
        if (next is AuthorizationStateReady) {
            lifetime.launch { recordSelfUserId(source, probe) }
        }
        true
    }

    private suspend fun recordSelfUserId(client: TdClient, probe: Long) {
        val me = try { client.send(GetMe) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        val rehydrate = identityLock.withLock {
            if (retiringAccount || me == null || me.id <= 0 || probe != identityProbeVersion.value || client !== td ||
                _authorizationState.value !is AuthorizationStateReady) return@withLock null
            val previous = lastSelfUserId
            val wasHeld = !identityVerified.value
            lastSelfUserId = me.id
            val changed = (previous != null && previous != me.id) || (previous == null && wasHeld)
            if (changed) {
                documents.abandon()
                resetAccountMedia(identityChanged = true)
            }
            // Discard ambiguous Archive membership during a same-account hold, preserving
            // the Main/custom folder selection and independent position data.
            val recovery = if (wasHeld && !changed) foldersController.invalidateArchiveAfterHold() else null
            val heldMetadata = heldFolderUpdate.value.takeIf {
                !changed && heldFolderProbe.value?.let { receipt ->
                    receipt.source === client && receipt.probe == probe &&
                        receipt.epoch == _authEpoch.value && receipt.owner == me.id
                } == true
            }
            heldFolderProbe.value = null
            heldFolderUpdate.value = null
            if (changed) _authEpoch.update { it + 1L }
            if (triggerWordsSupported) tdTriggerWords.activate(TriggerNativeScope(client,me.id,_authEpoch.value,mediaAccountRevision.value))
            identityVerified.value = true
            activatePinAuthority(client, me.id, _authEpoch.value)
            documentOwner.value = me.id
            _notificationOwner.value = NotificationOwner(me.id,_authEpoch.value,probe)
            ownedChatMutes.activate(requireNotNull(_notificationOwner.value))
            // Replay only the current complete folder snapshot for the same
            // verified owner. This commits metadata and schedules, but does not
            // await any native reads while identityLock is held.
            if (heldMetadata != null) {
                captureFolderAccess(client, probe)?.let { foldersController.handleUpdate(heldMetadata, it) }
            }
            verifiedMusicAuthority.value = if (me.id > 0L) MusicAuthority(
                TelegramMusicIdentity(me.id,_authEpoch.value,probe),client,mediaAccountRevision.value) else null
            captureDraftAccess(client, probe)?.let { textDrafts.activate(it) }
            draftReady.value = true
            archiveIdentity.value = true
            if (wasHeld) captureFolderAccess(client, probe, confirmedOwnerRequired = true)?.let {
                it to recovery
            } else null
        }
        // Never request native data while holding identityLock.
        // Load local settings only for the exact positively verified probe, outside identityLock.
        if (triggerWordsSupported && triggerIdentityNow(client)?.probe == probe)
            lifetime.launch { triggerWords.refreshIdentity() }
        _notificationOwner.value?.takeIf { it.generation == probe && muteOwnerCurrent(it, client) }?.let { owner ->
            // Re-attest inherited notification scopes for the exact positive owner.
            // The background notification controller has a separate pre-Ready cache.
            lifetime.launch { refreshMuteScopes(owner, client) }
        }
        rehydrate?.let { (access, oldIds) -> foldersController.rehydrateArchive(access, oldIds) }
    }

    private suspend fun resetAccountMedia(identityChanged: Boolean) = mediaResetLock.withLock {
        mediaResetting.value = true
        try {
            // Keep the authority floor monotonic even when native numeric ids are reused.
            mediaAccountRevision.value = mediaRevision.updateAndGet { it + 1L }
            retireGlobalContext()
            activeBotCommandWatch.value?.let(::retireBotCommandWatch)
            _previewConcealment.update { it.reset() }
            activeCallWatch.value = null
            callHistoryAuthority.value = null
            musicFactsRevision.update { it+1L }
            musicGrants.value = emptySet()
            revokedMediaChats.value = emptySet()
            ghostAllowReceipts.value = emptyMap()
            allowedChats.value = emptyMap()
            issuedMedia.value = emptySet()
            deletedMedia.value = emptyMap()
            mediaRevisions.value = emptyMap()
            chatMediaRevisions.value = emptyMap()
            selfAvatarAllowed.value = false
            profilesCache.value = null
            voiceMarkLock.withLock { voiceMarks.clear() }
            downloads.reset()
            stickerAndVideoNoteController.resetAccountMedia()
            if (identityChanged) {
                archiveLock.withLock {
                    archiveRevision++
                    archiveAllowedChats.clear()
                    archiveProtectedChats.clear()
                    archiveAutoDeleteChats.clear()
                    archive.clearAll()
                }
                foldersController.resetForIdentityChange()
                notificationsController.resetForIdentityChange()
            }
        } finally {
            mediaResetting.value = false
        }
    }

    private suspend fun clearAccountState() {
        _notificationOwner.value = null
        ownedChatMutes.clear()
        archiveIdentity.value = false
        heldFolderProbe.value = null
        heldFolderUpdate.value = null
        draftReady.value = false
        textDrafts.reset()
        resetAccountMedia(identityChanged = false)
        documentOwner.value = null
        lastSelfUserId = null
        retireMusicAuthority()
        _connectionState.value = TdConnectionStatus.Unknown
        archiveLock.withLock {
            archiveRevision++
            archiveAllowedChats.clear()
            archiveProtectedChats.clear()
            archiveAutoDeleteChats.clear()
            archive.clearAll()
        }
        documents.abandon()
    }

    private suspend fun restartAfterClosed(closedClient: TdClient) {
        restartLock.withLock {
            identityLock.withLock {
                if (shuttingDown || clientFlow.value !== closedClient) return
                val reopeningQr = qrReopenTarget === closedClient
                val appIdentity = configuredIdentity.takeIf { reopeningQr }
                clearQrState(if (reopeningQr && appIdentity != null) QrLoginState.Restarting else QrLoginState.None)
                qrResetTarget = null
                qrReopenTarget = null
                qrCloseFailed = false
                if (!reopeningQr || appIdentity == null) qrRetryAfterRestart = false
                clearAccountState()
                _authorizationState.value = null
                _login.value = LoginStep.Loading
                val fresh = TdClient.create(native, lifetime)
                clientFlow.value = fresh
                qrBootstrapTarget = fresh.takeIf { appIdentity != null }
                voiceNoteSender = TdVoiceNoteSender(fresh)
                notificationsController = createNotificationsController(fresh)
                unsupportedResetTarget = null
                val previousUpdates = updatesJob
                updatesJob = startCollectingUpdates(fresh)
                previousUpdates?.cancel()
                lifetime.launch {
                    try {
                        fresh.execute(SetLogVerbosityLevel(newVerbosityLevel = 0))
                        fresh.send(GetOption(name = "version"))
                        if (appIdentity != null) {
                            withTimeout(QR_LOGIN_REQUEST_TIMEOUT_MS) {
                                _authorizationState.first { it != null }
                                if (fresh === td && _authorizationState.value is AuthorizationStateWaitTdlibParameters) {
                                    configureClient(fresh, appIdentity.id, appIdentity.hash)
                                }
                            }
                        }
                    } catch (e: TimeoutCancellationException) {
                        recoverQrBootstrap(fresh)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        recoverQrBootstrap(fresh)
                    }
                }
            }
        }
    }

    private suspend fun recoverQrBootstrap(client: TdClient) = identityLock.withLock {
        if (client !== td || qrBootstrapTarget !== client) return@withLock
        qrBootstrapTarget = null
        qrRetryAfterRestart = false
        clearQrState()
        _login.value = loginStepOf(_authorizationState.value)
    }

    // Checked under identityLock, including the wrapper's latest native state:
    // its update collector may not yet have applied a concurrent Ready.
    private suspend fun canResetUnsupported(client: TdClient): Boolean =
        !shuttingDown && client === td && qrResetTarget !== client && qrBootstrapTarget !== client &&
            isUnsupportedAuthorization(_authorizationState.value) &&
            isUnsupportedAuthorization(client.authorizationState.first())

    private suspend fun resetUnsupportedAuthorization(client: TdClient) {
        val request = authActionLock.withLock {
            identityLock.withLock {
                if (unsupportedResetTarget === client || !canResetUnsupported(client)) return
                unsupportedResetTarget = client
                // Start dispatch inside the gate; await the network result outside it.
                lifetime.async(start = CoroutineStart.UNDISPATCHED) { client.send(LogOut) }
            }
        }
        val sent = try {
            request.await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!sent) {
            val close = authActionLock.withLock {
                identityLock.withLock {
                    if (!canResetUnsupported(client)) {
                        if (unsupportedResetTarget === client) unsupportedResetTarget = null
                        return
                    }
                    // LogOut was rejected; only the still-unsupported owner may
                    // close this client. Close itself preserves any concurrent session.
                    lifetime.async(start = CoroutineStart.UNDISPATCHED) { client.close() }
                }
            }
            val closed = withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
                try { close.await(); true }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            } == true
            if (closed) restartAfterClosed(client)
        }
    }

    private fun isUnsupportedAuthorization(state: AuthorizationState?): Boolean = when (state) {
        is AuthorizationStateWaitEmailAddress,
        is AuthorizationStateWaitEmailCode,
        is AuthorizationStateWaitRegistration,
        is AuthorizationStateWaitPremiumPurchase,
        -> true
        else -> false
    }

    private fun loginStepOf(state: AuthorizationState?): LoginStep = when (state) {
        null -> LoginStep.Loading
        is AuthorizationStateWaitTdlibParameters -> LoginStep.AppKeys
        is AuthorizationStateWaitPhoneNumber -> LoginStep.Phone
        is AuthorizationStateWaitOtherDeviceConfirmation -> LoginStep.Qr
        is AuthorizationStateWaitCode -> LoginStep.Code
        is AuthorizationStateWaitPassword -> LoginStep.Password
        is AuthorizationStateReady -> LoginStep.Ready
        is AuthorizationStateClosing,
        is AuthorizationStateClosed,
        is AuthorizationStateLoggingOut,
        -> LoginStep.Closed
        else -> LoginStep.Unsupported
    }

    // Called only under archiveLock.
    private fun mayArchive(chatId: Long): Boolean {
        val config = ghostController.config
        return identityVerified.value && !mediaResetting.value && _authorizationState.value is AuthorizationStateReady &&
            chatId in archiveAllowedChats &&
            (config.preserveDeletedMessages || config.preserveEditedMessages)
    }

    private fun applyArchiveChatFacts(chat: Chat) {
        if (identityVerified.value && !mediaResetting.value && _authorizationState.value is AuthorizationStateReady && chat.canEnterGhostArchive() &&
            chat.id !in archiveProtectedChats && chat.id !in archiveAutoDeleteChats
        ) {
            archiveAllowedChats.add(chat.id)
        } else {
            archiveAllowedChats.remove(chat.id)
            archive.clear(chat.id)
        }
    }

    // Called only under archiveLock.
    private fun invalidateArchiveChat(chatId: Long) {
        archiveRevision++
        archiveAllowedChats.remove(chatId)
        archive.clear(chatId)
    }

    suspend fun restoreDocument(owner: Long, chat: Long, message: Long, document: LocalDocument) {
        if (owner <= 0) return
        val verified = documentOwner.first { it != null }
        if (verified != owner) return
        val client = td
        val generation = mediaAccountRevision.value
        val key = UploadKey(chat,message)
        fun current() = !shuttingDown && client === td && documentOwner.value == owner &&
            currentMediaAccount(generation) && _authorizationState.value is AuthorizationStateReady
        val bound = identityLock.withLock {
            if (!current()) false else { documents.bind(key,document); true }
        }
        if (!bound) return
        lifetime.launch {
            val terminal = try {
                client.send(GetMessage(chatId = chat,messageId = message)).sendingState !is MessageSendingStatePending
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { TdErrorClassification.isNotFound(e) }
            if (terminal) identityLock.withLock {
                if (current()) documents.completeIfBound(key)
            }
        }
    }

    override val login: Flow<LoginStep> = _login.asStateFlow()

    override val changedTimelineRows: Flow<TimelineEdited> get() = timelineEdits

    private val changedChatIdsFlow = MutableSharedFlow<Long>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val removedTimelineRowsFlow = MutableSharedFlow<Pair<Long, List<Long>>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val removedTimelineRows: Flow<Pair<Long, List<Long>>> = removedTimelineRowsFlow
    override val changedChats: Flow<Long> = changedChatIdsFlow

    override suspend fun start(): String {
        val client = td
        client.execute(SetLogVerbosityLevel(newVerbosityLevel = 0))
        return (client.send(GetOption(name = "version")) as OptionValueString).value
    }

    override suspend fun configure(apiId: Int, apiHash: String) {
        require(apiId > 0 && apiHash.isNotBlank())
        val client = td
        configureClient(client, apiId, apiHash)
        identityLock.withLock {
            if (client === td) configuredIdentity = TelegramAppIdentity(apiId, apiHash)
        }
    }

    private suspend fun configureClient(client: TdClient, apiId: Int, apiHash: String) {
        client.send(SetTdlibParameters(
            useTestDc = false,
            databaseDirectory = databaseDirectory,
            useFileDatabase = true,
            useChatInfoDatabase = true,
            useMessageDatabase = true,
            apiId = apiId,
            apiHash = apiHash,
            systemLanguageCode = "en",
            deviceModel = "BeyGram KMP",
            applicationVersion = "0.1.0",
        ))
        try {
            client.send(SetOption(name = "use_storage_optimizer", value = OptionValueBoolean(value = true)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    override suspend fun logout() {
        unsupportedResetTarget = null
        td.send(LogOut)
    }

    override suspend fun authenticate(step: LoginStep, value: String) {
        require(value.isNotBlank())
        val client = identityLock.withLock {
            check(_qrLogin.value == QrLoginState.None && qrResetTarget == null && qrBootstrapTarget == null) {
                "Finish or cancel QR authorization first"
            }
            td
        }
        when (step) {
            LoginStep.Phone -> client.send(SetAuthenticationPhoneNumber(phoneNumber = value))
            LoginStep.Code -> client.send(CheckAuthenticationCode(code = value))
            LoginStep.Password -> client.send(CheckAuthenticationPassword(password = value))
            else -> error("This authorization step does not accept text")
        }
    }

    /** Called under identityLock; supersedes every older response and refresh watchdog. */
    private fun clearQrState(state: QrLoginState = QrLoginState.None) {
        qrRevision++
        qrWatchdog?.cancel()
        qrWatchdog = null
        _qrLogin.value = state
    }

    /** TDLib owns refreshes. Do not send RequestQrCodeAuthentication in WaitOtherDeviceConfirmation. */
    private fun updateQrAuthorization(next: AuthorizationState, previous: AuthorizationState?, client: TdClient) {
        if (shuttingDown) {
            clearQrState()
            return
        }
        when (next) {
            is AuthorizationStateWaitOtherDeviceConfirmation -> {
                if (qrResetTarget === client) return // A late QR update during cancellation is not a new login.
                // The replacement client may restore an existing QR session rather than WaitPhoneNumber.
                if (qrBootstrapTarget === client) {
                    qrBootstrapTarget = null
                    qrRetryAfterRestart = false
                }
                val token = QrLoginToken.parse(next.link)
                clearQrState(token?.let { QrLoginState.Code(it) } ?: QrLoginState.Failed)
                if (token != null) {
                    val revision = qrRevision
                    qrWatchdog = lifetime.launch {
                        delay(qrRefreshTimeoutMs)
                        identityLock.withLock {
                            if (client === td && qrRevision == revision &&
                                _authorizationState.value is AuthorizationStateWaitOtherDeviceConfirmation) {
                                clearQrState(QrLoginState.Expired)
                            }
                        }
                    }
                }
            }
            is AuthorizationStateWaitTdlibParameters -> {
                if (qrBootstrapTarget !== client && qrResetTarget !== client) clearQrState()
            }
            is AuthorizationStateWaitPhoneNumber -> {
                if (qrResetTarget === client) return
                val retry = qrBootstrapTarget === client && qrRetryAfterRestart
                if (qrBootstrapTarget === client) {
                    qrBootstrapTarget = null
                    qrRetryAfterRestart = false
                }
                // During a request, a duplicate phone-state update is not a cancellation.
                if (previous !is AuthorizationStateWaitPhoneNumber || _qrLogin.value == QrLoginState.Restarting) {
                    clearQrState()
                }
                if (retry) lifetime.launch { requestQrLogin() }
            }
            else -> {
                if (next is AuthorizationStateReady) {
                    qrResetTarget = null
                    qrCloseFailed = false
                    qrBootstrapTarget = null
                    qrRetryAfterRestart = false
                    clearQrState()
                } else if (qrResetTarget !== client) {
                    qrBootstrapTarget = null
                    qrRetryAfterRestart = false
                    clearQrState()
                }
            }
        }
    }

    override suspend fun requestQrLogin() {
        var reset = false
        identityLock.withLock {
            if (shuttingDown || qrBootstrapTarget != null) return
            if (qrResetTarget != null) {
                if (!qrCloseFailed) return
                reset = true
            } else when (_authorizationState.value) {
                is AuthorizationStateWaitOtherDeviceConfirmation -> {
                    if (_qrLogin.value is QrLoginState.Code || _qrLogin.value == QrLoginState.Requesting) return
                    reset = true
                }
                is AuthorizationStateWaitPhoneNumber -> {
                    if (_qrLogin.value == QrLoginState.Requesting) return
                    if (_qrLogin.value != QrLoginState.None) {
                        reset = true
                    } else {
                        val client = td
                        clearQrState(QrLoginState.Requesting)
                        val revision = qrRevision
                        // Return promptly to UI so cancellation is possible even while TDLib's RPC is pending.
                        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                withTimeout(QR_LOGIN_REQUEST_TIMEOUT_MS) {
                                    client.send(RequestQrCodeAuthentication(otherUserIds = emptyList()))
                                    // A successful RPC only acknowledges the request; await the authorization update.
                                    _authorizationState.first { it !is AuthorizationStateWaitPhoneNumber }
                                }
                            } catch (e: TimeoutCancellationException) {
                                markQrRequestFailed(client, revision)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                markQrRequestFailed(client, revision)
                            }
                        }
                    }
                }
                else -> return
            }
        }
        if (reset) resetQrClient(retry = true)
    }

    private suspend fun markQrRequestFailed(client: TdClient, revision: Long) = identityLock.withLock {
        if (client === td && revision == qrRevision && _qrLogin.value == QrLoginState.Requesting) {
            clearQrState(QrLoginState.Failed)
        }
    }

    override suspend fun cancelQrLogin() = resetQrClient(retry = false)

    private suspend fun resetQrClient(retry: Boolean) {
        val (client, closeRevision) = identityLock.withLock {
            if (shuttingDown || (qrResetTarget != null && !qrCloseFailed) || qrBootstrapTarget != null ||
                _authorizationState.value is AuthorizationStateReady ||
                (_qrLogin.value == QrLoginState.None && _authorizationState.value !is AuthorizationStateWaitOtherDeviceConfirmation)) return
            if (qrResetTarget == null) {
                check(_authorizationState.value is AuthorizationStateWaitPhoneNumber ||
                    _authorizationState.value is AuthorizationStateWaitOtherDeviceConfirmation)
            }
            clearQrState(QrLoginState.Restarting)
            qrResetTarget = td
            qrReopenTarget = td
            qrCloseFailed = false
            qrRetryAfterRestart = retry
            _login.value = LoginStep.Loading
            td to ++qrCloseRevision
        }
        // There is no CancelAuthentication in TDLib. Never LogOut: a concurrent
        // confirmation may have succeeded, and Close preserves its authorized session.
        lifetime.launch {
            try {
                withTimeout(qrCloseTimeoutMs) {
                    client.send(Close)
                    clientFlow.first { it !== client }
                }
            } catch (e: TimeoutCancellationException) {
                // A delayed Closed update still owns restart; never open the database concurrently.
                recoverQrClose(client, closeRevision, ambiguous = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                recoverQrClose(client, closeRevision, ambiguous = false)
            }
        }
    }

    private suspend fun recoverQrClose(client: TdClient, revision: Long, ambiguous: Boolean) = identityLock.withLock {
        if (client !== td || qrReopenTarget !== client || revision != qrCloseRevision) return@withLock
        if (qrResetTarget !== client) {
            // Ready won. A definite rejection will not produce Closed; a timeout
            // might, so retain only the bootstrap marker for that late update.
            if (!ambiguous) qrReopenTarget = null
            return@withLock
        }
        // While still unauthorized, keep late QR updates hidden and allow explicit retry.
        qrCloseFailed = true
        clearQrState(QrLoginState.Failed)
        _login.value = LoginStep.Loading
    }

    private enum class BotCommandGate { Ready, Waiting, Closed }
    private data class BotCommandAttempt(val menu: BotCommandMenuSession? = null, val retry: Boolean = false)
    private class BotCommandGateChanged : IllegalStateException("Bot command receipt retired")

    /** A pending pin/privacy receipt is a temporary publication barrier, not
     * an answer that this bot has no commands. Wait for the exact gate to
     * settle; a permanent denial or changed owner terminates instead. */
    private fun botCommandGate(receipt: PinReceipt, chatId: Long, routeCurrent: () -> Boolean): BotCommandGate {
        if (!routeCurrent() || !callPrivacyCurrent(receipt)) return BotCommandGate.Closed
        if (globalPrivacyFacts(receipt, chatId) != null) return BotCommandGate.Ready
        return if (pendingPinFor(receipt.source, chatId) || pendingSharedChatDenial(receipt)?.chat == chatId)
            BotCommandGate.Waiting else BotCommandGate.Closed
    }

    private suspend fun awaitBotCommandGate(receipt: PinReceipt, chatId: Long,
        routeCurrent: () -> Boolean): Boolean = withTimeoutOrNull(7_500) {
        timelineLinkPreviewChanges.map { botCommandGate(receipt, chatId, routeCurrent) }
            .first { it != BotCommandGate.Waiting } == BotCommandGate.Ready
    } == true

    /** The pinned TDLib exposes only this private-bot metadata path. Exactly
     * GetChat → GetUser → GetUserFullInfo for each admission, no message read,
     * typing or send. One bounded retry for a temporary gate/RPC failure is
     * allowed against the same captured source; never poll or retarget. */
    internal suspend fun openBotCommandMenu(chatId: Long, ownerProbe: Long,
        refreshing: BotCommandMenuSession? = null, routeCurrent: () -> Boolean): BotCommandMenuSession? {
        fun refreshCurrent(): Boolean = refreshing == null ||
            (refreshing.refreshRequested.value && activeBotCommandWatch.value === refreshing.refreshToken)
        val receipt = identityLock.withLock {
            val current = callPrivacyReceipt()
            if (chatId == 0L || current.probe != ownerProbe || !refreshCurrent() ||
                botCommandGate(current, chatId, routeCurrent) == BotCommandGate.Closed) null
            else current
        } ?: return null
        var watch: BotCommandWatch? = null
        repeat(2) {
            if (watch == null) {
                if (!awaitBotCommandGate(receipt, chatId, routeCurrent)) return null
                watch = identityLock.withLock {
                    if (!refreshCurrent() || botCommandGate(receipt, chatId, routeCurrent) != BotCommandGate.Ready)
                        return@withLock null
                    val previous = activeBotCommandWatch.value
                    val replacement = BotCommandWatch(receipt, chatId)
                    if (previous != null && previous.receipt == receipt && previous.chat == chatId &&
                        previous.retired.value && previous.refreshRequested.value) {
                        // An authoritative changed list must not be revived by
                        // an older response during re-admission. Copy the
                        // latest observed list only into the exact successor
                        // and re-prove the private bot through fresh metadata.
                        replacement.botUserId = previous.botUserId
                        replacement.observedUserId = previous.botUserId
                        replacement.observedCommands = previous.observedCommands
                    }
                    previous?.let(::retireBotCommandWatch)
                    replacement.also { activeBotCommandWatch.value = it }
                }
            }
        }
        val exact = watch ?: return null
        var keep = false
        try {
            repeat(2) {
                if (exact.retired.value || activeBotCommandWatch.value !== exact ||
                    !awaitBotCommandGate(receipt, chatId, routeCurrent)) return null
                val attempt = readBotCommandMenu(exact, routeCurrent)
                attempt.menu?.let { keep = true; return it }
                if (!attempt.retry) return null
            }
            return null
        } finally {
            if (!keep) retireBotCommandWatch(exact)
        }
    }

    private suspend fun readBotCommandMenu(watch: BotCommandWatch,
        routeCurrent: () -> Boolean): BotCommandAttempt {
        val receipt = watch.receipt
        val chatId = watch.chat
        fun current(): Boolean = activeBotCommandWatch.value === watch && !watch.retired.value &&
            !watch.refreshRequested.value && routeCurrent() && globalPrivacyFacts(receipt, chatId) != null
        fun retryable(): BotCommandAttempt = BotCommandAttempt(
            retry = !watch.retired.value && activeBotCommandWatch.value === watch &&
                botCommandGate(receipt, chatId, routeCurrent) != BotCommandGate.Closed)
        suspend fun dispatch(request: TdFunction<out TdObject>): TdObject = supervisorScope {
            val pending = identityLock.withLock {
                currentCoroutineContext().ensureActive()
                if (!current()) throw BotCommandGateChanged()
                async(start = CoroutineStart.UNDISPATCHED) { receipt.source.send(request) }
            }
            observeChatPrivacyResponse(receipt, request, pending).also {
                if (!current()) throw BotCommandGateChanged()
            }
        }
        try {
            return withTimeoutOrNull(7_500) {
                val chat = dispatch(GetChat(chatId = chatId)) as? Chat
                    ?: return@withTimeoutOrNull BotCommandAttempt()
                val privateType = chat.type as? ChatTypePrivate ?: return@withTimeoutOrNull BotCommandAttempt()
                val botId = privateType.userId
                if (chat.id != chatId || botId <= 0L || botId == receipt.owner ||
                    !chat.canEnterGhostArchive()) return@withTimeoutOrNull BotCommandAttempt()
                val admitted = identityLock.withLock {
                    if (!current()) throw BotCommandGateChanged()
                    if (watch.observedUserId != null && watch.observedUserId != botId) false
                    else { watch.botUserId = botId; true }
                }
                if (!admitted) return@withTimeoutOrNull BotCommandAttempt()
                val user = dispatch(GetUser(userId = botId)) as? User ?: return@withTimeoutOrNull BotCommandAttempt()
                if (user.id != botId || !user.haveAccess || user.type !is UserTypeBot)
                    return@withTimeoutOrNull BotCommandAttempt()
                val full = dispatch(GetUserFullInfo(userId = botId)) as? UserFullInfo
                    ?: return@withTimeoutOrNull BotCommandAttempt()
                val returned = supportedBotCommands(full.botInfo?.commands.orEmpty().toList())
                identityLock.withLock {
                    if (!current()) throw BotCommandGateChanged()
                    // An exact UpdateUserFullInfo can precede this response.
                    // Keep the newer receipt, and retain an empty verified
                    // list to watch for future nonempty command updates.
                    val commands = if (full.botInfo == null) emptyList()
                        else mergeBotCommandMetadata(watch.observedCommands, returned)
                    watch.publishedCommands = commands
                    BotCommandAttempt(BotCommandMenuSession(botId, commands, watch.retired.asStateFlow(),
                        watch.refreshRequested.asStateFlow(), watch, ::current,
                        close = { retireBotCommandWatch(watch) }))
                }
            } ?: retryable()
        } catch (_: BotCommandGateChanged) {
            return retryable()
        } catch (e: TdException) {
            // No retries for ordinary missing/forbidden/malformed or known
            // rate-limited results, only a transient timeout/server failure.
            return if (e.code == 408 || e.code in 500..599) retryable() else BotCommandAttempt()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return BotCommandAttempt()
        }
    }

    override suspend fun openAddressBook(): ContactAddressBook? = identityLock.withLock {
        if (shuttingDown || !identityVerified.value || mediaResetting.value ||
            _authorizationState.value !is AuthorizationStateReady) return@withLock null
        val ownerClient = td
        val ownerEpoch = _authEpoch.value
        val ownerProbe = identityProbeVersion.value
        val privacyReceipt = callPrivacyReceipt(ownerClient)
        fun current(): Boolean = !shuttingDown && ownerClient === td &&
            ownerEpoch == _authEpoch.value && ownerProbe == identityProbeVersion.value &&
            identityVerified.value && !mediaResetting.value && _authorizationState.value is AuthorizationStateReady
        TdAddressBook(::current) { request ->
            supervisorScope {
                // Capture and dispatch under the same owner gate. A cancelled UI
                // request never resumes into a newly authenticated account/client.
                val pending = identityLock.withLock {
                    if (!current()) throw ContactOwnerChanged()
                    async(start = CoroutineStart.UNDISPATCHED) { ownerClient.send(request) }
                }
                observeChatPrivacyResponse(privacyReceipt, request, pending).also {
                    if (!current()) throw ContactOwnerChanged()
                }
            }
        }
    }

    private fun remoteTextDraft(raw: DraftMessage?): RemoteTextDraft {
        if (raw == null) return RemoteTextDraft.Plain("")
        val content = raw.content as? DraftMessageContentText ?: return RemoteTextDraft.Unsupported
        // The current composer cannot preserve these fields. Never flatten or
        // overwrite another device's richer draft through the plain-text path.
        if (raw.replyTo != null || raw.effectId != 0L || raw.suggestedPostInfo != null ||
            content.linkPreviewOptions != null || content.text.entities.isNotEmpty()) return RemoteTextDraft.Unsupported
        return RemoteTextDraft.Plain(content.text.text, raw.date)
    }

    private fun captureDraftAccess(source: TdClient, probe: Long): DraftAccess? {
        val ownerId = documentOwner.value ?: return null
        val epoch = _authEpoch.value
        val generation = mediaAccountRevision.value
        fun current(): Boolean = !shuttingDown && source === td && probe == identityProbeVersion.value &&
            documentOwner.value == ownerId && _authEpoch.value == epoch && currentMediaAccount(generation) &&
            _authorizationState.value is AuthorizationStateReady
        if (!current()) return null
        suspend fun dispatch(request: TdFunction<out TdObject>, guard: () -> Boolean,
            onDispatch: () -> Unit = {}): TdObject = supervisorScope {
            val pending = identityLock.withLock {
                check(current() && guard()) { "Draft owner or revision changed" }
                onDispatch()
                async(start = CoroutineStart.UNDISPATCHED) { source.send(request) }
            }
            observeChatPrivacyResponse(PinReceipt(source, ownerId, epoch, probe, generation), request, pending).also {
                check(current()) { "Draft owner changed" }
            }
        }
        return DraftAccess(DraftOwner(ownerId, epoch), probe, ::current,
            commit = { mutation ->
                identityLock.withLock {
                    if (!current()) false else { mutation(); true }
                }
            },
            nowSeconds = { (nowMillis() / 1000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() },
            fetch = { chatId, guard ->
                val chat = dispatch(GetChat(chatId = chatId), guard) as Chat
                check(chat.id == chatId) { "Draft chat changed" }
                if (chat.type is ChatTypeSecret) RemoteTextDraft.Secret else remoteTextDraft(chat.draftMessage)
            },
            push = { chatId, value, guard, onDispatch ->
                val draft = if (value.text.isEmpty()) null else DraftMessage(
                    date = value.date, content = DraftMessageContentText(text = FormattedText(text = value.text)),
                )
                dispatch(SetChatDraftMessage(chatId = chatId, topicId = null, draftMessage = draft), guard, onDispatch)
                true
            },
            send = { chatId, text, replyTo, guard ->
                val message = dispatch(SendMessage(chatId = chatId,
                    replyTo = replyTo?.let { InputMessageReplyToMessage(messageId = it) },
                    inputMessageContent = InputMessageText(text = FormattedText(text = text), clearDraft = false),
                ), guard) as? Message ?: error("TDLib did not return a message")
                // An RPC response is not necessarily an accepted send. Preserve
                // the local/cloud draft on failed or mismatched native messages.
                check(message.chatId == chatId && message.id > 0L &&
                    message.sendingState !is MessageSendingStateFailed) { "TDLib did not accept the message" }
            })
    }

    override suspend fun openTextDraft(chatId: Long, ownerRevision: Long): TextDraftSession? {
        if (!draftReady.value) return null
        val access = captureDraftAccess(td, ownerRevision) ?: return null
        return textDrafts.open(chatId, access)
    }

    override suspend fun chats(): List<ChatRow> {
        val generation = mediaAccountRevision.value
        if (!currentMediaAccount(generation)) return emptyList()
        // One TDLib load step for the legacy one-shot contract; a 404 means there are no more chats.
        try { td.send(LoadChats(chatList = ChatListMain, limit = 50)) }
        catch (e: TdException) { if (e.code != 404) throw e }
        val ids = td.send(GetChats(chatList = ChatListMain, limit = 50)).chatIds
        return coroutineScope {
            val rows = mutableListOf<ChatRow>()
            for (chunk in ids.chunked(8)) {
                val batch = chunk.map { id ->
                    async {
                        val chat = loadMediaChat(id, generation) ?: return@async null
                        ChatRow(id, chat.title, issued(chat.avatarRef()?.copy(revision = effectiveRevision(id, null)), generation))
                    }
                }.awaitAll()
                rows += batch.filterNotNull()
            }
            if (currentMediaAccount(generation)) rows else emptyList()
        }
    }

    /** OpenChat only subscribes TDLib to the chat; it sends no ViewMessages/read receipt on its own. */
    override suspend fun open(chat: Long) { td.send(OpenChat(chatId = chat)) }
    override suspend fun leave(chat: Long) { td.send(CloseChat(chatId = chat)) }
    override val supportsOlderHistory: Boolean get() = true
    override suspend fun history(chat: Long): List<TextRow> = historyPage(chat,0).rows
    override suspend fun olderHistory(chat: Long, before: Long): List<TextRow> = olderHistoryPage(chat,before).rows
    override suspend fun olderHistoryPage(chat: Long, before: Long): HistoryPage {
        require(before > 0)
        return historyPage(chat,before)
    }

    private fun rawContribution(raw: List<Message?>, cursor: Long): Int {
        if (raw.isEmpty()) return 0
        val distinct = if (cursor == 0L) raw.size else raw.count { it == null || it.id != cursor }
        return distinct.coerceAtLeast(1)
    }

    private class HistoricalReadAccess(
        val generation: Long,
        val current: () -> Boolean,
        val dispatch: suspend (TdFunction<out TdObject>) -> TdObject,
        val globalReadOnly: Boolean = false,
        val globalRowAllowed: (Message) -> Boolean = { true },
    )

    private suspend fun historicalMediaChat(chat: Long, access: HistoricalReadAccess): Chat {
        val nativeChat = access.dispatch(GetChat(chatId = chat)) as Chat
        identityLock.withLock {
            if (nativeChat.id != chat || !access.current()) throw ChatSearchOwnerChanged()
            if (access.globalReadOnly && (!nativeChat.canEnterGhostArchive() || chat in revokedMediaChats.value))
                throw ChatSearchOwnerChanged()
            rememberChat(nativeChat)
        }
        return nativeChat
    }

    private suspend fun historyPage(chat: Long, before: Long, historical: HistoricalReadAccess? = null): HistoryPage {
        val musicProbe = if (historical == null) identityProbeVersion.value.takeIf { identityVerified.value && _authorizationState.value is AuthorizationStateReady } else null
        val generation = historical?.generation ?: mediaAccountRevision.value
        fun current() = historical?.current?.invoke() ?: currentMediaAccount(generation)
        if (!current()) return HistoryPage(emptyList())
        val requestedAt = mediaRevision.value
        val previewRequestedAt = _previewConcealment.value.version
        val linkReceipt = if (historical == null) callPrivacyReceipt(generation = generation)
            .takeIf(::callPrivacyCurrent) else null
        val initialLinkScope = linkReceipt?.let { captureTimelineLinkScope(chat, it) }
        val memoryRequestedAt = archiveLock.withLock { archiveRevision }
        val targetLimit = if (before == 0L) HISTORY_PAGE_SIZE else HISTORY_PAGE_SIZE + 1
        val seenIds = linkedSetOf<Long>()
        val messages = mutableListOf<Message>()
        var cursor = before
        var totalRawCount = 0
        var pagesLeft = MAX_HISTORY_FETCH_PAGES
        while (pagesLeft > 0 && messages.size < targetLimit) {
            val remaining = targetLimit - messages.size
            val batchLimit = if (cursor == 0L) remaining else remaining + 1
            val request = GetChatHistory(chatId = chat, fromMessageId = cursor, limit = batchLimit)
            val requestSource = td
            val raw = if (historical == null) requestSource.send(request).messages else (historical.dispatch(request) as Messages).messages
            if (!current()) return HistoryPage(emptyList())
            if (raw.isEmpty()) break
            val nonNull = raw.filterNotNull()
            val fresh = nonNull.filter { msg ->
                (historical == null || (msg.chatId == chat && msg.id > 0L)) && (cursor == 0L || msg.id < cursor) && seenIds.add(msg.id)
            }
            // A duplicate exact row can contain a newer negative fact than
            // the first copy. Never admit a foreign chat or unrelated cursor.
            recordTimelineLinkDenials(linkReceipt?.takeIf { it.source === requestSource }, chat,
                nonNull.filter { cursor == 0L || it.id <= cursor })
            if (!current()) return HistoryPage(emptyList())
            totalRawCount += rawContribution(raw, cursor)
            if (fresh.isEmpty()) break
            messages += fresh
            val nextCursor = fresh.minOf { it.id }
            if (cursor != 0L && nextCursor >= cursor) break
            cursor = nextCursor
            pagesLeft--
        }
        val nativeChat = if (historical == null) loadMediaChat(chat, generation) else historicalMediaChat(chat, historical)
        if (!current()) return HistoryPage(emptyList())
        val readThrough = nativeChat?.lastReadOutboxMessageId?.takeIf { it > 0 }
        val globalReadOnly = historical?.globalReadOnly == true
        val linkScope = initialLinkScope?.takeIf { nativeChat?.let { it.id == chat && it.canEnterGhostArchive() } == true }
        val currentRows = messages.filter { !globalReadOnly || (it.canEnterGlobalSearchContext() && historical?.globalRowAllowed?.invoke(it) == true) }
            .mapNotNull { toTextRow(it, requestedAt, readThrough, generation,musicProbe, previewRequestedAt,
                includeMedia = !globalReadOnly, linkScope = linkScope) }.asReversed()
        if (globalReadOnly) {
            // Search navigation has no authority to remember Ghost snapshots
            // or lease media. Keep the native cursor even for filtered rows.
            val safe = archiveLock.withLock {
                current() && archiveRevision == memoryRequestedAt && chat !in archiveProtectedChats &&
                    chat !in archiveAutoDeleteChats && chat !in revokedMediaChats.value
            }
            if (!safe || !current()) throw ChatSearchOwnerChanged()
            return HistoryPage(currentRows, messages.map { it.id }, totalRawCount)
        }
        val visibleRows = archiveLock.withLock {
            if (!current()) return@withLock emptyList()
            val previews = _previewConcealment.value
            val snapshots = currentRows.map { it.maskedByPreview(chat, previews).toGhostSnapshot() }
            if (archiveRevision != memoryRequestedAt) {
                // A concurrent policy/auth/ephemeral change invalidated this response.
                return@withLock archive.visible(
                    chat, snapshots.filterNot { isDeletedMessage(chat, it.id) }, GhostModeConfig.Normal,
                )
            }
            if (nativeChat == null || nativeChat.id != chat) {
                archiveAllowedChats.remove(chat)
                archive.clear(chat)
            } else {
                applyArchiveChatFacts(nativeChat)
            }
            val config = ghostController.config
            if (mayArchive(chat)) {
                val forbidden = messages.filterNot { it.canRetainGhostBody() }.map { it.id }.toSet()
                archive.forget(chat, forbidden)
                // An older request may be conservatively masked after overflow;
                // skip retention rather than purge unrelated archived messages.
                val concealRows = currentRows.filter { it.hasConcealedText }.mapTo(hashSetOf()) { it.id }
                archive.remember(chat, snapshots.filterNot { it.id in forbidden || it.id in concealRows || previews.masks(chat, it.id, previewRequestedAt) })
                archive.visible(chat, snapshots, config)
            } else {
                archive.visible(chat, snapshots, GhostModeConfig.Normal)
            }
        }
        val currentById = currentRows.associateBy { it.id }
        val rows = visibleRows.map { row ->
            val current = currentById[row.id]
            TextRow(
                id = row.id,
                body = row.body,
                outgoing = row.outgoing,
                status = row.status.toTextStatus(),
                media = if (row.deleted) null else current?.media,
                sentAtEpochSeconds = current?.sentAtEpochSeconds ?: 0,
                outboxReadThrough = current?.outboxReadThrough,
                contentRevision = current?.contentRevision ?: 0,
                deleted = row.deleted,
                edited = row.edited,
                originalBody = row.originalBody.takeUnless { current?.hasConcealedText == true },
                replyTargetId = current?.replyTargetId?.takeUnless { row.deleted },
                textStyles = current?.takeIf { !row.deleted && it.body == row.body }?.textStyles.orEmpty(),
                hasConcealedText = current?.hasConcealedText == true && !row.deleted,
                previewVersion = previewRequestedAt,
                linkPreview = current?.takeIf { !row.deleted && it.body == row.body }?.linkPreview?.takeIf {
                    timelineLinkAllowed(it.scope, row.id, it.revision)
                },
            ).maskedByPreview(chat, _previewConcealment.value)
        }
        return if (current()) HistoryPage(rows, messages.map { it.id }, totalRawCount)
        else HistoryPage(emptyList())
    }

    override suspend fun timelineRow(chat: Long, id: Long): TextRow? = timelineRowInternal(chat,id)

    private suspend fun timelineRowInternal(chat: Long, id: Long, historical: HistoricalReadAccess? = null): TextRow? {
        val musicProbe = if (historical == null) identityProbeVersion.value.takeIf { identityVerified.value && _authorizationState.value is AuthorizationStateReady } else null
        val generation = historical?.generation ?: mediaAccountRevision.value
        fun current() = historical?.current?.invoke() ?: currentMediaAccount(generation)
        if (!current()) return null
        val requestedAt = mediaRevision.value
        val previewRequestedAt = _previewConcealment.value.version
        val linkReceipt = if (historical == null) callPrivacyReceipt(generation = generation)
            .takeIf(::callPrivacyCurrent) else null
        val initialLinkScope = linkReceipt?.let { captureTimelineLinkScope(chat, it) }
        val globalReadOnly = historical?.globalReadOnly == true
        val archiveAt = if (globalReadOnly) archiveLock.withLock { archiveRevision } else -1L
        val request = GetMessage(chatId = chat,messageId = id)
        val requestSource = td
        val message = try { if (historical == null) requestSource.send(request) else historical.dispatch(request) as Message }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null }
        if (!current() || message.id != id || message.chatId != chat) return null
        recordTimelineLinkDenials(linkReceipt?.takeIf { it.source === requestSource }, chat, listOf(message))
        if (!current() || isDeletedMessage(chat, id)) return null
        if (globalReadOnly && (!message.canEnterGlobalSearchContext() || historical?.globalRowAllowed?.invoke(message) != true)) return null
        val nativeChat = if (historical == null) loadMediaChat(chat, generation) else historicalMediaChat(chat, historical)
        if (!current()) return null
        if (globalReadOnly && !archiveLock.withLock {
                archiveRevision == archiveAt && chat !in archiveProtectedChats && chat !in archiveAutoDeleteChats && chat !in revokedMediaChats.value
            }) return null
        val linkScope = initialLinkScope?.takeIf { nativeChat?.let { it.id == chat && it.canEnterGhostArchive() } == true }
        return toTextRow(message,requestedAt,nativeChat?.lastReadOutboxMessageId?.takeIf { it > 0 },generation,musicProbe, previewRequestedAt,
            includeMedia = !globalReadOnly, linkScope = linkScope)
    }

    private fun toTextRow(message: Message, requestedAt: Long, readThrough: Long?, generation: Long,musicProbe: Long?, previewRequestedAt: Long,
        includeMedia: Boolean = true, linkScope: TimelineLinkPreviewScope? = null): TextRow? {
        if (!currentMediaAccount(generation)) return null
        val chat = message.chatId
        val key = chat to message.id
        val contentRevision = messageRevisionOf(chat, message.id)
        if (contentRevision > requestedAt || isDeletedMessage(chat, message.id)) return null
        val status = when (message.sendingState) {
            is MessageSendingStatePending -> TextStatus.Pending
            is MessageSendingStateFailed -> TextStatus.Failed
            null -> TextStatus.Sent
        }
        val allowed = allowedChats.value[chat] == true && chat !in revokedMediaChats.value
        val revision = effectiveRevision(chat, message.id)
        val media = if (!includeMedia) null else message.mediaSummary(allowed && !isDeletedMessage(chat, message.id) && revision <= requestedAt)?.let { summary ->
            fun scoped(ref: ChatMediaRef?) = issued(ref?.copy(messageId = message.id, revision = revision,
                musicProbe = musicProbe?.takeIf { ref.kind == ChatMediaKind.Audio && it == identityProbeVersion.value && currentMediaAccount(generation) }), generation)
            summary.copy(file = scoped(summary.file), thumbnail = scoped(summary.thumbnail))
        }
        if (!currentMediaAccount(generation) || isDeletedMessage(chat, message.id) ||
            messageRevisionOf(chat, message.id) != contentRevision) return null
        val presentation = message.content.nativeMessageText()
        val linkPreview = if (linkScope != null && linkScope.chat == chat && includeMedia && !presentation.concealed &&
            revision <= requestedAt && timelineLinkAllowed(linkScope, message.id, revision)) {
            message.timelineLinkMetadata()?.let { TimelineLinkPreview(linkScope, message.id, revision, it) }
        } else null
        return TextRow(message.id, presentation.text, message.isOutgoing, status, media, message.date.toLong(), readThrough, contentRevision,
            replyTargetId = message.localReplyTarget().takeIf { includeMedia }, textStyles = presentation.styles,
            hasConcealedText = presentation.concealed, previewVersion = previewRequestedAt, linkPreview = linkPreview)
            .maskedByPreview(chat, _previewConcealment.value)
    }
    override suspend fun send(chat: Long, text: String) {
        require(text.isNotBlank() && text.length <= 4096)
        td.send(SendMessage(chatId = chat,
            inputMessageContent = InputMessageText(text = FormattedText(text = text))))
    }
    override suspend fun sendDocument(chat: Long, document: LocalDocument) =
        sendDocument(chat, document, _authEpoch.value)

    override suspend fun sendDocument(chat: Long, document: LocalDocument, expectedAuthEpoch: Long?) =
        sendDocument(chat, document, expectedAuthEpoch) { true }

    override suspend fun sendDocument(
        chat: Long, document: LocalDocument, expectedAuthEpoch: Long?, canDispatch: () -> Boolean,
    ) {
        sendAttachment(chat, document, false, expectedAuthEpoch, canDispatch = canDispatch)
    }

    override val supportsPhotoAttachments: Boolean get() = true

    override suspend fun sendAttachment(
        chat: Long, document: LocalDocument, asPhoto: Boolean, expectedAuthEpoch: Long?,
        caption: String, replyTo: Long?, canDispatch: () -> Boolean,
    ) {
        val client = td
        val epoch = expectedAuthEpoch ?: _authEpoch.value
        val generation = mediaAccountRevision.value
        val probe = identityProbeVersion.value
        val caller = currentCoroutineContext()[Job]
        val owner = documentOwner.value ?: throw DocumentNotQueuedException()
        fun current(): Boolean = !shuttingDown && !retiringAccount && documentOwner.value == owner && client === td && _authEpoch.value == epoch &&
            probe == identityProbeVersion.value && currentMediaAccount(generation) &&
            _authorizationState.value is AuthorizationStateReady && client.authorizationState.value is AuthorizationStateReady
        // A temporary view gate is not owner authority. Its failure stops only
        // new dispatch, never disposes the owner-bound file as a stale account.
        fun mayDispatch(): Boolean = current() && caller?.isActive != false &&
            runCatching { canDispatch() }.getOrDefault(false)
        if (!mayDispatch()) throw DocumentNotQueuedException()

        // Validate the already-user-selected and staged local photo before the
        // existing dispatch lease. Never inspect a path received from chat/media text.
        if (asPhoto) {
            val photo = document.photo ?: throw DocumentNotQueuedException()
            if (!validAttachmentPhoto(photo.width, photo.height, photo.sizeBytes ?: document.sizeBytes ?: 0L)) throw DocumentNotQueuedException()
            val valid = try { photo.stillValid() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
            if (!valid || !mayDispatch()) throw DocumentNotQueuedException()
        }
        val content = attachmentInputContent(document, asPhoto, caption)
        if (replyTo != null && replyTo <= 0L) throw DocumentNotQueuedException()
        
        var submission: DocumentUploads.Submission? = null
        var dispatched = false
        try {
            withContext(NonCancellable) {
                val queued = try {
                    withTimeout(15_000) {
                        supervisorScope {
                            val request = identityLock.withLock {
                                // Registry acquisition suspends: revalidate before marking and again before native dispatch.
                                reserveCurrentDocumentOwner(::mayDispatch) {
                                    submission = documents.beginSubmission(chat)
                                }
                                if (!mayDispatch()) throw DocumentNotQueuedException()
                                try { document.markSubmission() }
                                catch (_: Exception) { throw DocumentNotQueuedException() }
                                if (!mayDispatch()) throw DocumentNotQueuedException()
                                // Exact tdlib-kmp alpha05 SuspendTdClient.send synchronously invokes
                                // TdLib.send before its first suspension (CompletableDeferred.await).
                                // UNDISPATCHED starts that dispatch under the identity lock, then releases
                                // the lock before awaiting the asynchronous native response.
                                dispatched = true
                                async(start = CoroutineStart.UNDISPATCHED) {
                                    client.send(SendMessage(chatId = chat,
                                        replyTo = replyTo?.let { InputMessageReplyToMessage(messageId = it) },
                                        inputMessageContent = content))
                                }
                            }
                            request.await()
                        }
                    }
                } catch (_: DocumentNotQueuedException) {
                    try { document.resetSubmission() } catch (_: Exception) {}
                    throw DocumentNotQueuedException()
                } catch (_: TdException) {
                    try { document.resetSubmission() } catch (_: Exception) {}
                    throw DocumentNotQueuedException()
                } catch (_: TimeoutCancellationException) {
                    if (!dispatched) {
                        try { document.resetSubmission() } catch (_: Exception) {}
                        throw DocumentNotQueuedException()
                    }
                    throw IllegalStateException("The file submission result is unknown")
                }
                // A failed or mismatched native response is not authoritative
                // acceptance. Retain the attempted input and never clear its
                // caption or auto-retry a potentially existing local message.
                if (queued.chatId != chat || queued.id <= 0L || !queued.isOutgoing || queued.sendingState is MessageSendingStateFailed ||
                    (asPhoto && queued.content !is MessagePhoto) || (!asPhoto && queued.content !is MessageDocument)) {
                    throw IllegalStateException("The attachment submission result is unknown")
                }
                if (queued.sendingState is MessageSendingStatePending) {
                    // A late old-account response must never register its input in a new account's
                    // same-numbered message. Retain the attempted outbox file if ownership changed.
                    // Do not wait indefinitely in NonCancellable if identity reconciliation has stalled.
                    // Absence of an authoritative receipt simply retains the attempted input.
                    withTimeoutOrNull(2_000) {
                        identityLock.withLock {
                            if (current()) {
                                try { document.recordPending(owner,chat,queued.id) } catch (_: Exception) {}
                                documents.bind(UploadKey(chat,queued.id),document)
                            }
                        }
                    }
                } else {
                    try { document.discardUnsubmittedCopy() } catch (_: Exception) {}
                }
            }
        } finally {
            withContext(NonCancellable) { submission?.let { documents.endSubmission(it) } }
        }
    }
    override val ghost: GhostModeController get() = ghostController

    internal fun ghostExceptionOwnerCurrent(owner: NotificationOwner): Boolean =
        !retiringAccount && notificationOwnerCurrent(owner)

    private fun effectiveGhostException(config: GhostModeConfig, chat: Long, choice: GhostChatException): GhostChatException {
        val expected = config.chatExceptionOwner
        // Legacy unbound allowances never grant access. Keep legacy blocks conservative.
        if (expected == null) return if (choice == GhostChatException.Block) choice else GhostChatException.Inherit
        val owner = _notificationOwner.value
        // During a Ready→Ready hold or retirement a previously configured chat fails closed.
        if (owner == null || !ghostExceptionOwnerCurrent(owner)) return GhostChatException.Block
        if (owner.userId != expected) return GhostChatException.Inherit
        if (choice != GhostChatException.Allow) return choice
        val receipt = ghostAllowReceipts.value[chat]
        return if (receipt != null && receipt.owner == expected && globalPrivacyFacts(receipt, chat) != null)
            GhostChatException.Allow else GhostChatException.Inherit
    }

    /** Caller holds identityLock. A proof stores identity only and confers no media/history grant. */
    private fun rememberGhostAllowLocked(receipt: PinReceipt, chat: Chat) {
        if (!chat.canEnterGhostArchive() || globalPrivacyFacts(receipt, chat.id) == null) return
        val owner = receipt.owner ?: return
        val current = ghostController.config.chatExceptionsFor(owner)
        if (current[chat.id] != GhostChatException.Allow) return
        ghostAllowReceipts.update { old ->
            (old.filter { (id, proof) -> proof == receipt && current[id] == GhostChatException.Allow } +
                (chat.id to receipt)).entries.takeLastBoundedGhostReceipts()
        }
    }

    private fun Set<Map.Entry<Long, PinReceipt>>.takeLastBoundedGhostReceipts(): Map<Long, PinReceipt> =
        toList().takeLast(GHOST_CHAT_EXCEPTION_LIMIT).associate { it.key to it.value }

    private suspend fun readGhostExceptionChat(owner: NotificationOwner, chatId: Long,
        routeCurrent: () -> Boolean): Pair<PinReceipt, Chat>? = withTimeoutOrNull(6_000) {
        supervisorScope {
            if (chatId == 0L) return@supervisorScope null
            val request = GetChat(chatId = chatId)
            val (receipt, pending) = identityLock.withLock {
                currentCoroutineContext().ensureActive()
                if (!ghostExceptionOwnerCurrent(owner) || !routeCurrent()) return@withLock null
                val exact = callPrivacyReceipt()
                if (globalPrivacyFacts(exact, chatId) == null) return@withLock null
                exact to async(start = CoroutineStart.UNDISPATCHED) { exact.source.send(request) }
            } ?: return@supervisorScope null
            val chat = try { observeChatPrivacyResponse(receipt, request, pending) as? Chat }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } ?: return@supervisorScope null
            identityLock.withLock {
                if (chat.id == chatId && chat.canEnterGhostArchive() && globalPrivacyFacts(receipt, chatId) != null &&
                    ghostExceptionOwnerCurrent(owner) && routeCurrent()) receipt to chat
                else null
            }
        }
    }

    internal suspend fun inspectGhostExceptionChat(owner: NotificationOwner, chatId: Long,
        routeCurrent: () -> Boolean): Boolean = readGhostExceptionChat(owner, chatId, routeCurrent) != null

    internal suspend fun setGhostChatException(owner: NotificationOwner, chatId: Long, expected: GhostChatException,
        choice: GhostChatException, routeCurrent: () -> Boolean): GhostExceptionChange {
        if (chatId == 0L) return GhostExceptionChange.Unavailable
        // Blocking an effect cannot grant media/history/typing access. A secret,
        // protected or auto-delete chat must still be able to opt into silence.
        val proof = if (choice == GhostChatException.Allow)
            readGhostExceptionChat(owner, chatId, routeCurrent) ?: return GhostExceptionChange.Unavailable
        else null
        return identityLock.withLock {
            currentCoroutineContext().ensureActive()
            if (!ghostExceptionOwnerCurrent(owner) || !routeCurrent() ||
                (proof != null && globalPrivacyFacts(proof.first, chatId) == null))
                return@withLock GhostExceptionChange.Unavailable
            val before = ghostController.config
            if (before.failClosed) return@withLock GhostExceptionChange.Unavailable
            val entries = before.chatExceptionsFor(owner.userId)
            if ((entries[chatId] ?: GhostChatException.Inherit) != expected)
                return@withLock GhostExceptionChange.Changed
            if (choice == expected) return@withLock GhostExceptionChange.Applied
            // chatExceptionsFor admits only conservative legacy blocks, so
            // explicit Inherit removes them and no legacy Allow gets promoted.
            if (choice != GhostChatException.Inherit && chatId !in entries && entries.size >= GHOST_CHAT_EXCEPTION_LIMIT)
                return@withLock GhostExceptionChange.Limit
            val next = if (choice == GhostChatException.Inherit) entries - chatId else entries + (chatId to choice)
            val actual = ghostController.update {
                if (it.failClosed || it.chats != before.chats || it.chatExceptionOwner != before.chatExceptionOwner) it
                else it.copy(chats = next, chatExceptionOwner = owner.userId.takeIf { next.isNotEmpty() })
            }
            if (actual.failClosed || actual.chatExceptionsFor(owner.userId) != next)
                return@withLock GhostExceptionChange.Changed
            if (choice == GhostChatException.Allow && proof != null) rememberGhostAllowLocked(proof.first, proof.second)
            else ghostAllowReceipts.update { it - chatId }
            GhostExceptionChange.Applied
        }
    }

    internal suspend fun resetGhostChatExceptions(owner: NotificationOwner, expected: Map<Long, GhostChatException>,
        routeCurrent: () -> Boolean): GhostExceptionChange = identityLock.withLock {
        currentCoroutineContext().ensureActive()
        if (!ghostExceptionOwnerCurrent(owner) || !routeCurrent() || ghostController.config.failClosed)
            return@withLock GhostExceptionChange.Unavailable
        val before = ghostController.config
        if (before.chatExceptionsFor(owner.userId) != expected) return@withLock GhostExceptionChange.Changed
        if (expected.isEmpty()) return@withLock GhostExceptionChange.Applied
        val actual = ghostController.update {
            if (it.failClosed || it.chats != before.chats || it.chatExceptionOwner != before.chatExceptionOwner) it
            else it.copy(chats = emptyMap(), chatExceptionOwner = null)
        }
        if (actual.failClosed || actual.chatExceptionsFor(owner.userId).isNotEmpty())
            return@withLock GhostExceptionChange.Changed
        ghostAllowReceipts.value = emptyMap()
        GhostExceptionChange.Applied
    }
    /** Start the exact chat-scoped native operation under the same gate as
     * identity and privacy receipts. The wrapper hands the RPC to TDLib before
     * its first suspension, so a denial cannot land between policy and dispatch. */
    private suspend fun dispatchGhostChatSignal(current: () -> Boolean = { true },
        send: suspend (GhostModeGateway) -> GhostRequestResult): GhostRequestResult = supervisorScope {
        val expected = callPrivacyReceipt()
        val pending = identityLock.withLock {
            currentCoroutineContext().ensureActive()
            if (shuttingDown || retiringAccount || expected != callPrivacyReceipt() || !current()) return@withLock null
            val exact = GhostModeGateway(TdPrivacyOps(expected.source), ::effectiveGhostException) { ghostController.config }
            async(start = CoroutineStart.UNDISPATCHED) { send(exact) }
        } ?: return@supervisorScope GhostRequestResult.Suppressed
        pending.await()
    }

    override suspend fun sendTyping(chat: Long, typing: Boolean): GhostRequestResult =
        dispatchGhostChatSignal { it.sendTyping(chat, if (typing) ChatActionTyping else ChatActionCancel) }
    override suspend fun markRead(chat: Long, ids: List<Long>, forceRead: Boolean): GhostRequestResult =
        dispatchGhostChatSignal { it.markRead(chat, ids, forceRead) }
    override suspend fun setOnline(online: Boolean): GhostRequestResult = ghostGateway.setOnline(online)
    override suspend fun openContent(chat: Long, messageId: Long): GhostRequestResult =
        dispatchGhostChatSignal { it.openContent(chat, messageId) }

    override val archivedChats: StateFlow<List<FolderChatItem>> get() = foldersController.archivedChats
    override val archiveLoadState: StateFlow<ChatFolderLoadState> get() = foldersController.archiveLoadState
    override val archiveIdentityVerified: StateFlow<Boolean> get() = archiveIdentity.asStateFlow()
    override val archiveOwnerRevision: StateFlow<Long> get() = identityProbeVersion.asStateFlow()

    /** Immutable receipt-time identity. Capturing it never suspends or locks. */
    private fun captureFolderAccess(
        ownerClient: TdClient, ownerRevision: Long, confirmedOwnerRequired: Boolean = false,
    ): ArchiveAccess? {
        val ownerEpoch = _authEpoch.value
        val generation = mediaAccountRevision.value
        val owner = if (confirmedOwnerRequired) documentOwner.value ?: return null else null
        val privacyReceipt = PinReceipt(ownerClient, documentOwner.value, ownerEpoch, ownerRevision, generation)
        fun current(): Boolean = !shuttingDown && ownerClient === td &&
            ownerEpoch == _authEpoch.value && ownerRevision == identityProbeVersion.value &&
            currentMediaAccount(generation) && _authorizationState.value is AuthorizationStateReady &&
            (!confirmedOwnerRequired || (archiveIdentity.value && documentOwner.value == owner))
        if (!current()) return null
        suspend fun dispatchChecked(
            request: TdFunction<out TdObject>, guard: suspend () -> Boolean,
        ): TdObject = supervisorScope {
            val (pending, muteTicket) = identityLock.withLock {
                if (!current() || !guard() || !current()) throw ArchiveOwnerChanged()
                val ticket = if (request is GetChat) _notificationOwner.value
                    ?.takeIf { muteOwnerCurrent(it, ownerClient) }
                    ?.let(ownedChatMutes::ticket) else null
                async(start = CoroutineStart.UNDISPATCHED) { ownerClient.send(request) } to ticket
            }
            val response = try { observeChatPrivacyResponse(privacyReceipt, request, pending) }
            catch (e: TdException) {
                if (e.code == 404 && muteTicket != null && request is GetChat)
                    identityLock.withLock {
                        if (muteOwnerCurrent(muteTicket.owner, ownerClient))
                            ownedChatMutes.observeMissing(muteTicket, request.chatId)
                    }
                throw e
            }
            if (!current()) throw ArchiveOwnerChanged()
            if (muteTicket != null && request is GetChat && response is Chat)
                identityLock.withLock {
                    if (current() && muteOwnerCurrent(muteTicket.owner, ownerClient))
                        ownedChatMutes.observeChat(muteTicket, request.chatId, response)
                }
            response
        }
        suspend fun dispatch(request: TdFunction<out TdObject>): TdObject =
            dispatchChecked(request) { true }
        return ArchiveAccess(::current, ::dispatch, acceptChat = { chat ->
            identityLock.withLock {
                if (!current()) throw ArchiveOwnerChanged()
                rememberChat(chat)
                issued(chat.avatarRef()?.copy(revision = effectiveRevision(chat.id, null)), generation)
            }
        }, dispatchChecked = ::dispatchChecked)
    }

    override val chatListPinPending: StateFlow<Set<Long>> get() = foldersController.chatListPinPending

    override suspend fun setChatListPinned(
        ownerRevision: Long, target: ChatListFilterTarget, chatId: Long,
        expectedPinned: Boolean, canDispatch: () -> Boolean,
    ): Result<Unit> {
        val client = td
        if ((documentOwner.value ?: 0L) <= 0L || client.authorizationState.value !is AuthorizationStateReady)
            return Result.failure(ArchiveOwnerChanged())
        val access = captureFolderAccess(client, ownerRevision, confirmedOwnerRequired = true)
            ?: return Result.failure(ArchiveOwnerChanged())
        return foldersController.changePin(access, target, chatId, expectedPinned) {
            client === td && client.authorizationState.value is AuthorizationStateReady && canDispatch()
        }
    }

    override val chatListUnreadPending: StateFlow<Set<Long>> get() = foldersController.chatListUnreadPending

    override suspend fun markChatListUnread(
        ownerRevision: Long, target: ChatListFilterTarget, chatId: Long, canDispatch: () -> Boolean,
    ): Result<Unit> {
        val client = td
        if ((documentOwner.value ?: 0L) <= 0L || client.authorizationState.value !is AuthorizationStateReady)
            return Result.failure(ArchiveOwnerChanged())
        val access = captureFolderAccess(client, ownerRevision, confirmedOwnerRequired = true)
            ?: return Result.failure(ArchiveOwnerChanged())
        return foldersController.markUnread(access, target, chatId) {
            client === td && client.authorizationState.value is AuthorizationStateReady && canDispatch()
        }
    }

    override val archivePendingMoves: StateFlow<Set<Long>> get() = foldersController.archivePendingMoves
    override val archiveReconciliationError: StateFlow<Boolean> get() = foldersController.archiveReconciliationError

    override suspend fun openArchiveSession(ownerRevision: Long): ChatArchiveSession? {
        val access = captureFolderAccess(td, ownerRevision, confirmedOwnerRequired = true) ?: return null
        return object : ChatArchiveSession {
            override fun isCurrent() = access.current()
            override suspend fun loadMore(limit: Int) = foldersController.loadArchivePage(access, limit)
            override suspend fun retryPendingMoves() = foldersController.reconcileHeldMoves(access)
            override suspend fun setArchived(chatId: Long, archived: Boolean): Result<Unit> =
                foldersController.moveArchiveChat(access, chatId, archived)
        }
    }

    override val folderRenameIdentityVerified: StateFlow<Boolean> get() = archiveIdentity.asStateFlow()
    override val folderRenameOwnerRevision: StateFlow<Long> get() = identityProbeVersion.asStateFlow()

    override fun openFolderRenameSession(ownerRevision: Long, folderId: Int): FolderRenameSession? {
        val client = td
        if (folderId <= 0 || (documentOwner.value ?: 0L) <= 0L ||
            client.authorizationState.value !is AuthorizationStateReady) return null
        val access = captureFolderAccess(client, ownerRevision, confirmedOwnerRequired = true) ?: return null
        fun member() = client === td && client.authorizationState.value is AuthorizationStateReady &&
            foldersController.chatFolders.value.let { it.initialized && it.folders.any { folder -> folder.id == folderId } }
        val openedRevision = folderRenameReceipt.value
        if (!access.current() || !member() || folderRenameReceipt.value != openedRevision) return null
        return NativeFolderRenameSession(folderId, access, ::member, folderRenameReceipt, openedRevision,
            folderRenamePendingUpdate, folderRenameLock) { folder, revision, route ->
            identityLock.withLock {
                fun current() = access.current() && member() && route() &&
                    folderRenamePendingUpdate.value == null && folderRenameReceipt.value == revision
                if (!current()) false
                else foldersController.applyVerifiedFolderName(folderId, folder.name.text.text, ::current)
            }
        }
    }

    override val chatFolders: StateFlow<ChatFoldersSnapshot> get() = foldersController.chatFolders
    override val activeChatList: StateFlow<ChatListFilterTarget> get() = foldersController.activeChatList
    override val folderChats: StateFlow<Map<Int, List<FolderChatItem>>> get() = foldersController.folderChats
    override val activeChats: StateFlow<List<FolderChatItem>> get() = foldersController.activeChats
    override val folderLoadStates: StateFlow<Map<Int, ChatFolderLoadState>> get() = foldersController.folderLoadStates
    override val mainLoadState: StateFlow<ChatFolderLoadState> get() = foldersController.mainLoadState
    override suspend fun selectChatList(target: ChatListFilterTarget) = foldersController.selectChatList(target)
    override suspend fun loadMoreFolderChats(folderId: Int, limit: Int) = foldersController.loadMoreFolderChats(folderId, limit)
    override suspend fun loadMoreMainChats(limit: Int) = foldersController.loadMoreMainChats(limit)
    override suspend fun chatsInList(target: ChatListFilterTarget, limit: Int) = foldersController.chatsInList(target, limit)

    override suspend fun openChatSearch(chatId: Long): ChatSearchSession? =
        openChatSearchSession(chatId, null)

    override suspend fun openGlobalMessageSearch(chatId: Long, ownerRevision: Long): ChatSearchSession? =
        openChatSearchSession(chatId, ownerRevision)

    private suspend fun openChatSearchSession(chatId: Long, globalOwnerRevision: Long?): ChatSearchSession? = identityLock.withLock {
        val globalOwner = documentOwner.value.takeIf { globalOwnerRevision != null }
        val globalReadOnly = globalOwnerRevision != null
        if (chatId == 0L || shuttingDown || !identityVerified.value || mediaResetting.value ||
            _authorizationState.value !is AuthorizationStateReady || (globalReadOnly &&
            ((globalOwner ?: 0L) <= 0L || globalOwnerRevision != identityProbeVersion.value || retiringAccount)))
            return@withLock null
        val ownerClient = td
        val ownerEpoch = _authEpoch.value
        val ownerProbe = identityProbeVersion.value
        val generation = mediaAccountRevision.value
        val privacyReceipt = PinReceipt(ownerClient, documentOwner.value, ownerEpoch, ownerProbe, generation)
        val globalWatch = if (globalReadOnly) GlobalContextWatch(privacyReceipt, chatId) else null
        fun current(): Boolean = !shuttingDown && ownerClient === td &&
            ownerEpoch == _authEpoch.value && ownerProbe == identityProbeVersion.value &&
            currentMediaAccount(generation) && _authorizationState.value is AuthorizationStateReady &&
            (!globalReadOnly || (documentOwner.value == globalOwner && !retiringAccount &&
                ownerClient.authorizationState.value is AuthorizationStateReady && globalWatch?.let { !it.revoked.value && !it.closed.value } == true))
        suspend fun dispatch(request: TdFunction<out TdObject>): TdObject = supervisorScope {
            val pending = identityLock.withLock {
                if (!current()) throw ChatSearchOwnerChanged()
                if (globalReadOnly) {
                    val facts = globalPrivacyFacts(privacyReceipt, chatId) ?: throw ChatSearchOwnerChanged()
                    val exactId = when (request) {
                        is GetMessage -> request.messageId
                        is GetChatHistory -> request.fromMessageId
                        else -> 0L
                    }
                    if (exactId > 0L && !facts.allowsPrivacyKey(chatId, exactId)) throw ChatSearchOwnerChanged()
                }
                async(start = CoroutineStart.UNDISPATCHED) { ownerClient.send(request) }
            }
            observeChatPrivacyResponse(privacyReceipt, request, pending).also {
                if (!current()) throw ChatSearchOwnerChanged()
            }
        }
        val historical = HistoricalReadAccess(generation, ::current, ::dispatch, globalReadOnly) { message ->
            !globalReadOnly || globalPrivacyFacts(privacyReceipt, chatId)?.allowsPrivacyKey(chatId, message.id) == true
        }
        // The global handoff uses exactly one prepared window. Keep its
        // privacy receipt until the selected route installs that same object.
        var globalWindowProof: Pair<ChatSearchWindow, Long>? = null
        TdChatSearchSession(chatId, ownerProbe, ::current, ::dispatch,
            historicalOlder = { before -> historyPage(chatId, before, historical) },
            historicalRow = { id -> timelineRowInternal(chatId, id, historical) },
            visibilityVersion = { mediaRevision.value },
            stillVisible = { msg, requestedAt -> !isDeletedMessage(chatId, msg.id) && messageRevisionOf(chatId, msg.id) <= requestedAt },
            previewConcealment = previewConcealment,
            contextWindow = window@{ targetId ->
                val requestedAt = mediaRevision.value
                val previewRequestedAt = _previewConcealment.value.version
                val archiveAt = archiveLock.withLock { archiveRevision }
                // Global admission is metadata-first. A denied chat or missing
                // exact target never triggers a full GetChatHistory request.
                val nativeChat = if (globalReadOnly) {
                    if (globalPrivacyFacts(privacyReceipt, chatId) == null) return@window null
                    val chat = try { dispatch(GetChat(chatId = chatId)) as Chat }
                    catch (e: TdException) { if (e.code == 404) return@window null else throw e }
                    if (chat.id != chatId || !chat.canEnterGhostArchive() ||
                        globalPrivacyFacts(privacyReceipt, chatId) == null || !archiveLock.withLock {
                            archiveRevision == archiveAt && chatId !in archiveProtectedChats &&
                                chatId !in archiveAutoDeleteChats && chatId !in revokedMediaChats.value
                        }) return@window null
                    chat
                } else null
                if (globalReadOnly && globalPrivacyFacts(privacyReceipt, chatId)?.allowsPrivacyKey(chatId, targetId) != true) return@window null
                val scopedPage = if (!globalReadOnly) dispatch(GetChatHistory(chatId = chatId, fromMessageId = targetId,
                    offset = CHAT_SEARCH_CONTEXT_OFFSET, limit = CHAT_SEARCH_CONTEXT_LIMIT, onlyLocal = false)) as Messages else null
                val target = try { dispatch(GetMessage(chatId = chatId, messageId = targetId)) as Message }
                catch (e: TdException) { if (e.code == 404) null else throw e }
                if (target == null || target.id != targetId || target.chatId != chatId ||
                    isDeletedMessage(chatId, targetId) || (globalReadOnly && (!target.canEnterGlobalSearchContext() ||
                        target.content.hasConcealedDisplayText() ||
                        _previewConcealment.value.hasActiveConcealment(chatId, targetId) ||
                        globalPrivacyFacts(privacyReceipt, chatId)?.allowsPrivacyKey(chatId, targetId) != true))) null
                else {
                    val page = scopedPage ?: dispatch(GetChatHistory(chatId = chatId, fromMessageId = targetId,
                        offset = CHAT_SEARCH_CONTEXT_OFFSET, limit = CHAT_SEARCH_CONTEXT_LIMIT, onlyLocal = false)) as Messages
                    val contextChat = nativeChat ?: dispatch(GetChat(chatId = chatId)) as Chat
                    if (contextChat.id != chatId || !current()) throw ChatSearchOwnerChanged()
                    if (globalReadOnly && (!contextChat.canEnterGhostArchive() || !archiveLock.withLock {
                            archiveRevision == archiveAt && chatId !in archiveProtectedChats &&
                                chatId !in archiveAutoDeleteChats && chatId !in revokedMediaChats.value
                        })) return@window null
                    // Use the existing chat media permission path; protected/secret
                    // chat policy is not relaxed to display a search context.
                    identityLock.withLock {
                        if (!current()) throw ChatSearchOwnerChanged()
                        rememberChat(contextChat)
                    }
                    val readThrough = contextChat.lastReadOutboxMessageId.takeIf { it > 0 }
                    val nativeMessages = (listOf(target) + page.messages.filterNotNull())
                        .filter { it.chatId == chatId && it.id > 0 }.distinctBy { it.id }.sortedBy { it.id }
                    // Historical search is read-only and does not issue a music-playback grant.
                    val rows = nativeMessages.filter { !globalReadOnly || (it.canEnterGlobalSearchContext() &&
                        globalPrivacyFacts(privacyReceipt, chatId)?.allowsPrivacyKey(chatId, it.id) == true) }
                        .mapNotNull { toTextRow(it, requestedAt, readThrough, generation, musicProbe = null, previewRequestedAt = previewRequestedAt,
                            includeMedia = !globalReadOnly) }
                    if (!current()) throw ChatSearchOwnerChanged()
                    if (rows.none { it.id == targetId }) null
                    else {
                        val window = ChatSearchWindow(chatId, targetId, HistoryPage(rows, nativeMessages.map { it.id }, nativeMessages.size), previewVersion = previewRequestedAt)
                        if (globalWatch != null) {
                            val admitted = identityLock.withLock {
                                val facts = globalPrivacyFacts(privacyReceipt, chatId)
                                if (!current() || _previewConcealment.value.version != previewRequestedAt || facts == null || rows.any { !facts.allowsPrivacyKey(chatId, it.id) ||
                                        isDeletedMessage(chatId, it.id) || messageRevisionOf(chatId, it.id) != it.contentRevision } ||
                                    !archiveLock.withLock { archiveRevision == archiveAt &&
                                        chatId !in archiveProtectedChats && chatId !in archiveAutoDeleteChats }) false
                                else {
                                    val live = activeGlobalContexts.value.filter { !it.closed.value && callPrivacyCurrent(it.receipt) }.toSet()
                                    if (globalWatch !in live && live.size >= 8) false
                                    else {
                                        activeGlobalContexts.update { old -> old.filter { !it.closed.value && callPrivacyCurrent(it.receipt) }.toSet() + globalWatch }
                                        globalWindowProof = window to archiveAt
                                        true
                                    }
                                }
                            }
                            if (!admitted) return@window null
                        }
                        window
                    }
                }
            },
            windowCurrent = { window ->
                if (!globalReadOnly) true else {
                    val proof = globalWindowProof
                    proof != null && proof.first === window && globalWatch != null && globalWatch in activeGlobalContexts.value &&
                        globalPrivacyFacts(privacyReceipt, chatId) != null && archiveLock.withLock {
                        current() && archiveRevision == proof.second && chatId !in archiveProtectedChats &&
                            chatId !in archiveAutoDeleteChats && chatId !in revokedMediaChats.value
                    } && current() && window.page.rows.all {
                        !isDeletedMessage(chatId, it.id) && messageRevisionOf(chatId, it.id) == it.contentRevision
                    }
                }
            },
            privacyRevoked = globalWatch?.revoked?.asStateFlow(),
            releaseGlobalContext = { globalWatch?.let(::releaseGlobalContext) },
        )
    }

    override suspend fun searchGlobalChats(query: String, limit: Int): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        searchController(mediaAccountRevision.value).searchGlobalChats(query, limit)
    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        searchController(mediaAccountRevision.value).searchGlobalPublicChats(query)
    private suspend fun scopedGlobalSearchDispatch(receipt: PinReceipt, request: TdFunction<out TdObject>): TdObject = supervisorScope {
        val pending = identityLock.withLock {
            if (!callPrivacyCurrent(receipt)) throw ChatSearchOwnerChanged()
            // This original receipt, not a recaptured current probe, authorizes
            // every enrichment request and any shared native metadata denial.
            async(start = CoroutineStart.UNDISPATCHED) { receipt.source.send(request) }
        }
        observeChatPrivacyResponse(receipt, request, pending).also {
            if (!callPrivacyCurrent(receipt)) throw ChatSearchOwnerChanged()
        }
    }

    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> {
        val receipt = identityLock.withLock { callPrivacyReceipt().takeIf(::callPrivacyCurrent) }
            ?: return Result.failure(ChatSearchOwnerChanged())
        fun current() = callPrivacyCurrent(receipt)
        val page = searchController(receipt.generation, receipt.source, ::current, receipt)
            .searchGlobalMessages(query, offset, filter, limit)
        return if (current()) page else Result.failure(ChatSearchOwnerChanged())
    }

    override suspend fun richMediaHistory(chatId: Long, limit: Int): List<RichMediaMessage> =
        stickerAndVideoNoteController.richMediaHistory(chatId, limit)

    override fun transferRawMedia(ref: ChatMediaRef): Flow<RawMediaTransfer> =
        stickerAndVideoNoteController.transferRawMedia(ref)

    override suspend fun sendVoiceNote(chatId: Long, voiceNote: RecordedVoiceNote, caption: String) =
        voiceNoteSender.sendVoiceNote(chatId, voiceNote, caption)

    private val selfProfileNameMutationLock = Mutex()

    /** Explicit own-name editor. Bind to the positive GetMe proof and exact source,
     * unlike the older read-only profile adapter's dynamic tdProvider. */
    internal suspend fun openSelfProfileName(identity: SelfProfileEditIdentity): SelfProfileNameSession? =
        identityLock.withLock {
            val client = td
            val generation = mediaAccountRevision.value
            fun current(): Boolean = identity.owner > 0L && !shuttingDown && !retiringAccount &&
                client === td && documentOwner.value == identity.owner &&
                _authEpoch.value == identity.epoch && identityProbeVersion.value == identity.probe &&
                mediaAccountRevision.value == generation && !mediaResetting.value && identityVerified.value &&
                _authorizationState.value is AuthorizationStateReady &&
                client.authorizationState.value is AuthorizationStateReady
            if (!current()) return@withLock null
            SelfProfileNameSession(identity, ::current, selfProfileNameMutationLock) { request, canDispatch ->
                supervisorScope {
                    val pending = identityLock.withLock {
                        // Explicit current-route guard at the native send boundary.
                        check(current() && canDispatch()) { "Профиль больше недоступен" }
                        async(start=CoroutineStart.UNDISPATCHED) { client.send(request) }
                    }
                    pending.await().also { check(current() && canDispatch()) }
                }
            }
        }

    /** Profiles and shared media for the profile screen. Returns a stable cached instance. */
    fun profiles(): com.beykus.beygram.kmp.profiles.ProfileGateway {
        profilesCache.value?.let { return it }
        val generation = mediaAccountRevision.value
        val created = com.beykus.beygram.kmp.profiles.TdProfileGateway(
            tdProvider = { td },
            onChatSeen = { chat -> if (currentMediaAccount(generation)) rememberChat(chat) },
            avatarRef = { chatId, file ->
                if (currentMediaAccount(generation)) profileAvatarRef(chatId, file, generation = generation) else null
            },
            scopeMedia = { chatId, message ->
                if (currentMediaAccount(generation)) profileMediaSummary(chatId, message, generation) else null
            },
            selfAvatarRef = { file ->
                if (currentMediaAccount(generation)) selfAvatarRef(file, generation) else null
            },
            loadChat = { client, id -> privacyObservedChat(client, id, generation) },
            previewConcealment = previewConcealment,
        )
        if (!currentMediaAccount(generation)) return created
        profilesCache.compareAndSet(null, created)
        return profilesCache.value ?: created
    }

    override suspend fun selfProfile(): SelfProfile? = try {
        profiles().selfProfile()?.let { SelfProfile(it.title, it.username, it.phone, it.avatar) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun selfAvatarRef(file: File?, generation: Long): ChatMediaRef? {
        if (file == null || file.id <= 0 || !currentMediaAccount(generation)) return null
        selfAvatarAllowed.value = true
        return profileAvatarRef(SELF_AVATAR_CHAT_ID, file, allowSelf = true, generation = generation)
    }

    private fun profileAvatarRef(chatId: Long, file: File?, allowSelf: Boolean = false, generation: Long): ChatMediaRef? {
        if (file == null || file.id <= 0 || !currentMediaAccount(generation)) return null
        val size = maxOf(file.size, file.expectedSize).takeIf { it > 0 }
        val allowed = if (allowSelf) {
            selfAvatarAllowed.value = true
            true
        } else {
            allowedChats.value[chatId] == true && chatId !in revokedMediaChats.value
        }
        val permitted = allowed && canReadChatMediaFiles &&
            (file.local.canBeDownloaded || file.local.isDownloadingCompleted)
        return issued(ChatMediaRef(chatId, file.id, ChatMediaKind.Avatar, size, canDownload = permitted, revision = effectiveRevision(chatId, null)), generation)
    }

    private fun profileMediaSummary(chatId: Long, message: Message, generation: Long): ChatMediaSummary? {
        if (!currentMediaAccount(generation)) return null
        val allowed = allowedChats.value[chatId] == true && chatId !in revokedMediaChats.value
        val summary = message.mediaSummary(allowed) ?: return null
        val revision = effectiveRevision(chatId, message.id)
        fun scoped(ref: ChatMediaRef?) = issued(ref?.copy(messageId = message.id, revision = revision), generation)
        return summary.copy(file = scoped(summary.file), thumbnail = scoped(summary.thumbnail))
    }

    val storageAndSessions: StorageAndSessionsGateway by lazy {
        StorageAndSessionsGateway(databaseDirectory, { fn -> td.send(fn) }) { clearMediaMemoryCaches() }
    }

    override val notificationsState: StateFlow<NotificationsState>
        get() = notificationsController.notificationsState
    override val notificationPresentation: StateFlow<NotificationPresentation>
        get() = notificationsController.notificationPresentation
    override fun updatePresentation(presentation: NotificationPresentation) =
        notificationsController.updatePresentation(presentation)
    override suspend fun dismissNotificationGroup(groupId: Int, maxId: Int): Result<Unit> =
        if (identityVerified.value && _authorizationState.value is AuthorizationStateReady)
            notificationsController.dismissNotificationGroup(groupId, maxId)
        else Result.failure(IllegalStateException("Личность аккаунта не подтверждена"))
    override suspend fun replyFromNotification(chatId: Long, text: String, replyToMessageId: Long, topicId: Long): Result<Unit> =
        if (identityVerified.value && _authorizationState.value is AuthorizationStateReady)
            notificationsController.replyFromNotification(chatId, text, replyToMessageId, topicId)
        else Result.failure(IllegalStateException("Личность аккаунта не подтверждена"))

    private fun muteOwnerCurrent(owner: NotificationOwner, client: TdClient): Boolean =
        client === td && !retiringAccount && notificationOwnerCurrent(owner)

    /** Read tickets and the sole user-authorized write start under the same
     * verified identity gate. A stale route cannot dispatch a new request. */
    private suspend fun ownedMuteRequest(
        owner: NotificationOwner, client: TdClient, request: TdFunction<out TdObject>,
        current: () -> Boolean,
        guard: (OwnedChatMuteController.Ticket) -> Boolean = { true },
        onDispatch: (OwnedChatMuteController.Ticket) -> Unit = {},
    ): TdObject = supervisorScope {
        val (privacyReceipt, ticket, pending) = identityLock.withLock {
            check(muteOwnerCurrent(owner, client) && current())
            val receipt = requireNotNull(ownedChatMutes.ticket(owner))
            check(guard(receipt) && muteOwnerCurrent(owner, client) && current())
            onDispatch(receipt)
            Triple(callPrivacyReceipt(client), receipt,
                async(start = CoroutineStart.UNDISPATCHED) { client.send(request) })
        }
        val response = try { observeChatPrivacyResponse(privacyReceipt, request, pending) }
        catch (e: TdException) {
            if (e.code == 404 && request is GetChat) identityLock.withLock {
                if (muteOwnerCurrent(owner, client)) ownedChatMutes.observeMissing(ticket, request.chatId)
            }
            throw e
        }
        identityLock.withLock {
            check(muteOwnerCurrent(owner, client))
            when {
                request is GetChat && response is Chat -> {
                    check(response.id == request.chatId && response.notificationSettings.muteFor >= 0)
                    ownedChatMutes.observeChat(ticket, request.chatId, response)
                }
                request is GetScopeNotificationSettings && response is ScopeNotificationSettings -> {
                    check(response.muteFor >= 0)
                    ownedChatMutes.observeScope(ticket, scopeKeyOf(request.scope), response)
                }
            }
        }
        response
    }

    private suspend fun readMuteScope(owner: NotificationOwner, client: TdClient, key: ScopeKey,
        current: () -> Boolean): Boolean = withTimeoutOrNull(5_000L) {
        try {
            ownedMuteRequest(owner, client, GetScopeNotificationSettings(scope = key.nativeMuteScope()), current) is ScopeNotificationSettings
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    } == true

    private suspend fun refreshMuteScopes(owner: NotificationOwner, client: TdClient) = supervisorScope {
        ScopeKey.entries.map { key -> async { refreshMissingMuteScope(owner, client, key) { true } } }.awaitAll()
        Unit
    }

    /** A missing receipt is reserved only for its actual in-flight call.
     * Concurrent mounts join it; if the old mount was cancelled, a live
     * re-entry may acquire once. Failure/timeout never causes a retry loop. */
    private suspend fun refreshMissingMuteReceipt(
        owner: NotificationOwner, client: TdClient, current: () -> Boolean,
        claim: () -> OwnedChatMuteController.ReadClaim?,
        finish: (OwnedChatMuteController.MissingRead, Boolean) -> Unit,
        read: suspend () -> Boolean,
    ) {
        suspend fun reserve() = identityLock.withLock {
            if (muteOwnerCurrent(owner, client) && current()) claim() else null
        }
        var found = reserve() ?: return
        if (!found.leader) {
            // The read is itself bounded. Do not retry an ordinary failed or
            // incomplete read merely because another mount joined it.
            val cancelled = withTimeoutOrNull(6_500L) { found.read.finished.await() } ?: return
            if (!cancelled) return
            found = reserve() ?: return
            if (!found.leader) {
                withTimeoutOrNull(6_500L) { found.read.finished.await() }
                return
            }
        }
        // The entire caller runs on Default, so cleanup does not need a
        // retired Compose continuation dispatcher to release this reservation.
        var cancelled = false
        try { read() }
        catch (e: CancellationException) { cancelled = true; throw e }
        finally { withContext(NonCancellable) {
            identityLock.withLock { finish(found.read, cancelled) }
        } }
    }

    private suspend fun refreshMissingMuteScope(owner: NotificationOwner, client: TdClient, key: ScopeKey,
        current: () -> Boolean) = refreshMissingMuteReceipt(owner, client, current,
        claim = { ownedChatMutes.claimMissingScope(owner, key) },
        finish = { read, cancelled -> ownedChatMutes.finishMissingScope(owner, key, read, cancelled) },
        read = { readMuteScope(owner, client, key, current) })

    private suspend fun refreshMissingMuteChat(owner: NotificationOwner, client: TdClient, chatId: Long,
        current: () -> Boolean) = refreshMissingMuteReceipt(owner, client, current,
        claim = { ownedChatMutes.claimMissingChat(owner, chatId) },
        finish = { read, cancelled -> ownedChatMutes.finishMissingChat(owner, chatId, read, cancelled) },
        read = { readMuteChat(owner, client, chatId, current) })

    private suspend fun readMuteChat(owner: NotificationOwner, client: TdClient, chatId: Long,
        current: () -> Boolean): Boolean = withTimeoutOrNull(5_000L) {
        try { ownedMuteRequest(owner, client, GetChat(chatId = chatId), current) is Chat }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    } == true

    override suspend fun refreshMissingChatMutes(owner: NotificationOwner, chatIds: List<Long>,
        current: () -> Boolean): Unit = withContext(Dispatchers.Default) {
        val client = td
        // Normally an existing folder GetChat supplies the metadata.
        // Cached rows after identity hold or a canceled mount may be missing.
        val boundedIds = chatIds.distinct().take(5_000)
        for (chunk in boundedIds.chunked(4)) {
            if (!muteOwnerCurrent(owner, client) || !current()) break
            supervisorScope {
                chunk.map { id -> async { refreshMissingMuteChat(owner, client, id, current) } }.awaitAll()
            }
        }
        // An explicit list re-entry also has one bounded chance to obtain a
        // previously failed inherited scope. Known scope facts never poll.
        val inherited = identityLock.withLock {
            if (!muteOwnerCurrent(owner, client) || !current()) emptyList()
            else boundedIds.mapNotNull { ownedChatMutes.scope(owner, it) }.distinct()
        }
        supervisorScope {
            inherited.map { key -> async { refreshMissingMuteScope(owner, client, key, current) } }.awaitAll()
        }
        Unit
    }

    override suspend fun refreshProfileMute(owner: NotificationOwner, chatId: Long,
        current: () -> Boolean): Unit = withContext(Dispatchers.Default) {
        val client = td
        if (!muteOwnerCurrent(owner, client) || chatId == 0L || !current()) return@withContext
        val missing = identityLock.withLock {
            muteOwnerCurrent(owner, client) && ownedChatMutes.chatMetadataMissing(owner, chatId)
        }
        if (missing) refreshMissingMuteChat(owner, client, chatId, current)
        else if (!readMuteChat(owner, client, chatId, current)) return@withContext
        val inherited = identityLock.withLock {
            if (muteOwnerCurrent(owner, client)) ownedChatMutes.scope(owner, chatId) else null
        }
        if (inherited != null) refreshMissingMuteScope(owner, client, inherited, current)
        Unit
    }

    override suspend fun changeChatMute(owner: NotificationOwner, chatId: Long, expected: ChatMuteView,
        fromProfile: Boolean, current: () -> Boolean): Result<Unit> = withContext(Dispatchers.Default) {
        runCatchingExceptCancellation {
            val client = td
            val caller = currentCoroutineContext()[Job]
            fun mayDispatch() = caller?.isActive != false && muteOwnerCurrent(owner, client) && current()
            val token = Any()
            check(chatId != 0L && identityLock.withLock {
                mayDispatch() && ownedChatMutes.begin(owner, chatId, expected, fromProfile, token)
            })
            try {
                check(readMuteChat(owner, client, chatId, ::mayDispatch))
                val inherited = identityLock.withLock { ownedChatMutes.scope(owner, chatId) }
                if (inherited != null) check(readMuteScope(owner, client, inherited, ::mayDispatch))
                val before = identityLock.withLock {
                    check(mayDispatch() && ownedChatMutes.reserved(owner, chatId, token))
                    requireNotNull(ownedChatMutes.before(owner, chatId)).also {
                        check(it.view.muted == expected.muted && (!fromProfile || it.view.profileAllowed))
                    }
                }
                if (fromProfile) {
                    // Stable Android excludes bot/deleted/blocked/self profiles.
                    // The native chat gate handles block/protection/self, and a
                    // fresh user receipt verifies the current private-chat role.
                    val privateChat = before.chartype as? ChatTypePrivate
                    if (privateChat != null) {
                        val user = withTimeoutOrNull(5_000L) {
                            ownedMuteRequest(owner, client, GetUser(userId = privateChat.userId), ::mayDispatch) as? User
                        }
                        check(user != null && user.id == privateChat.userId && user.haveAccess && user.type is UserTypeRegular)
                    }
                }
                val desired = !expected.muted
                // Keep every other current TDLib field; never construct a
                // defaults object or change scope/story/preview policies.
                val settings = before.settings.copy(useDefaultMuteFor = false,
                    muteFor = if (desired) Int.MAX_VALUE else 0)
                withContext(NonCancellable) {
                    var sentAt: Long? = null
                    // Timeout or error is ambiguous; no repeated write.
                    val result = withTimeoutOrNull(6_000L) {
                        runCatchingExceptCancellation {
                            ownedMuteRequest(owner, client,
                                SetChatNotificationSettings(chatId = chatId, notificationSettings = settings),
                                ::mayDispatch,
                                guard = {
                                    mayDispatch() && ownedChatMutes.reserved(owner, chatId, token) &&
                                        ownedChatMutes.before(owner, chatId) == before
                                },
                                onDispatch = { sentAt = it.sequence },
                            )
                        }
                    }
                    val sent = sentAt ?: run { result?.getOrThrow(); error("Состояние уведомлений изменилось") }
                    // Ack is insufficient. One authoritative readback (or newer
                    // native update) proves the explicit setting. Never re-send.
                    if (muteOwnerCurrent(owner, client)) readMuteChat(owner, client, chatId) { true }
                    check(identityLock.withLock {
                        muteOwnerCurrent(owner, client) && ownedChatMutes.reserved(owner, chatId, token) &&
                            ownedChatMutes.confirmed(owner, chatId, desired, sent)
                    }) { "Telegram не подтвердил изменение уведомлений" }
                }
            } finally {
                withContext(NonCancellable) {
                    identityLock.withLock { ownedChatMutes.finish(owner, chatId, token) }
                }
            }
        }
    }

    override fun notificationOwnerCurrent(owner: NotificationOwner): Boolean {
        val client = td
        return owner.userId > 0L && _notificationOwner.value == owner && documentOwner.value == owner.userId &&
            owner.authEpoch == _authEpoch.value && owner.generation == identityProbeVersion.value &&
            !shuttingDown && !mediaResetting.value && identityVerified.value &&
            _authorizationState.value is AuthorizationStateReady && client.authorizationState.value is AuthorizationStateReady &&
            client === td && _notificationOwner.value == owner
    }

    /** Capture/dispatch under the same ownership gate used for document/contact operations.
     * Native awaits run outside identityLock and never retarget to td after suspension. */
    private suspend fun dispatchOwnedNotification(owner: NotificationOwner,current: () -> Boolean,
        action: suspend (TdClient) -> Unit): OwnedNotificationResult = coroutineScope {
        val pending = identityLock.withLock {
            val client = td
            if (owner.userId <= 0L || _notificationOwner.value != owner || documentOwner.value != owner.userId ||
                _authEpoch.value != owner.authEpoch || identityProbeVersion.value != owner.generation ||
                shuttingDown || mediaResetting.value || !identityVerified.value ||
                _authorizationState.value !is AuthorizationStateReady ||
                client.authorizationState.value !is AuthorizationStateReady || !current()) return@withLock null
            // Check caller binding inside the source gate and start the exact
            // native request before dropping it; no network response awaited here.
            async(start=CoroutineStart.UNDISPATCHED) {
                try { action(client); OwnedNotificationResult.Accepted }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { OwnedNotificationResult.FailedOrAmbiguous }
            }
        } ?: return@coroutineScope OwnedNotificationResult.NotDispatched
        pending.await()
    }

    override suspend fun dismissOwnedNotification(owner: NotificationOwner,groupId: Int,maxId: Int,current: () -> Boolean): OwnedNotificationResult {
        if (groupId <= 0 || maxId <= 0) return OwnedNotificationResult.NotDispatched
        val result = dispatchOwnedNotification(owner,current) { client ->
            client.send(RemoveNotificationGroup(notificationGroupId=groupId,maxNotificationId=maxId))
        }
        // Local notification state can be updated only for the same live
        // native owner; otherwise its ordinary update stream owns the cache.
        if (result == OwnedNotificationResult.Accepted) identityLock.withLock {
            if (notificationOwnerCurrent(owner) && current())
                notificationsController.acknowledgeNativeDismiss(groupId,maxId)
        }
        return result
    }

    override suspend fun replyOwnedNotification(owner: NotificationOwner,chatId: Long,text: String,replyToMessageId: Long,topicId: Long,current: () -> Boolean): OwnedNotificationResult {
        if (chatId == 0L || text.isBlank() || text.length > 4096 || topicId !in 0L..Int.MAX_VALUE.toLong())
            return OwnedNotificationResult.NotDispatched
        val replyTo = replyToMessageId.takeIf { it > 0L }?.let { InputMessageReplyToMessage(messageId=it) }
        val topic = topicId.takeIf { it > 0L }?.let { MessageTopicForum(forumTopicId=it.toInt()) }
        return dispatchOwnedNotification(owner,current) { client ->
            client.send(SendMessage(chatId=chatId,topicId=topic,replyTo=replyTo,
                inputMessageContent=InputMessageText(text=FormattedText(text=text))))
        }
    }

    /** Serial account host only: do not reopen after LogOut/Close, and require a
     * real native release (not the wrapper's synthesized Closed on receive failure).
     * Never delete or move a TDLib database in this method.
     */
    internal suspend fun closeForAccountSwitch(logout: Boolean, preserveDrafts: Boolean = !logout,
        onRetiring: () -> Unit = {}): Boolean {
        val serial = native as? com.beykus.beygram.kmp.accounts.SerialAccountNative
            ?: error("Account switching requires the native release fence")
        val (client, retirement) = identityLock.withLock {
            check(!shuttingDown)
            val client = td
            if (logout) check(documentOwner.value != null && currentMediaAccount(mediaAccountRevision.value) &&
                _authorizationState.value is AuthorizationStateReady && client.authorizationState.value is AuthorizationStateReady)
            // Under the same identity gate as draft commit/native dispatch.
            // Refusal must not unmount the old editor or retire the native client.
            if (preserveDrafts && !textDrafts.sealForAccountSwitch()) return false
            // This synchronously closes the exact final native dispatch gate.
            // No suspended or retained legacy callback can consume the cleanup capability.
            val retirement = try { serial.beginRetirement(client.id, logout) }
                catch (e: Throwable) {
                    if (preserveDrafts) textDrafts.unsealFailedAccountSwitch()
                    throw e
                }
            retiringAccount = true
            shuttingDown = true
            retireGlobalContext()
            activeBotCommandWatch.value?.let(::retireBotCommandWatch)
            activeCallWatch.value = null
            callHistoryAuthority.value = null
            _notificationOwner.value = null
            ownedChatMutes.clear()
            if (logout) _notificationSessionRetired.value = true
            onRetiring()
            archiveIdentity.value = false
            draftReady.value = false
            documentOwner.value = null
            identityVerified.value = false
            _authEpoch.update { it + 1L }
            identityProbeVersion.update { it + 1L }
            retireMusicAuthority()
            clearQrState()
            configuredIdentity = null
            _login.value = LoginStep.Loading
            client to retirement
        }
        try {
            retirement.closeAndAwait()
            // The raw release arrived before the generated wrapper delivers it.
            // Await wrapper teardown too; any redundant Close is fenced.
            client.close()
            check(serial.nativeReleased) { "Native account release was not confirmed" }
        } finally {
            lifetime.cancel()
            shutdownScope.cancel()
        }
        return true
    }

    override suspend fun shutdown() {
        identityLock.withLock {
            shuttingDown = true
            retireGlobalContext()
            activeBotCommandWatch.value?.let(::retireBotCommandWatch)
            activeCallWatch.value = null
            callHistoryAuthority.value = null
            callHistoryChanges.update { it + 1L }
            _notificationOwner.value = null
            ownedChatMutes.clear()
            retireMusicAuthority()
            clearQrState()
            configuredIdentity = null
        }
        try {
            runCatchingExceptCancellation { td.close() }
        } finally {
            lifetime.cancel()
            shutdownScope.cancel()
        }
    }

    override fun close() {
        shuttingDown = true
        retireGlobalContext()
        activeBotCommandWatch.value?.let(::retireBotCommandWatch)
        activeCallWatch.value = null
        callHistoryAuthority.value = null
        callHistoryChanges.update { it + 1L }
        _notificationOwner.value = null
        retireMusicAuthority()
        val client = td
        _qrLogin.value = QrLoginState.None
        lifetime.cancel()
        shutdownScope.launch {
            identityLock.withLock {
                ownedChatMutes.clear()
                clearQrState()
                configuredIdentity = null
            }
            runCatchingExceptCancellation { client.close() }
        }
    }

    private companion object {
        const val MAX_HISTORY_FETCH_PAGES = 3
        const val SELF_AVATAR_CHAT_ID = 0L
        const val ONLINE_RETRY_DELAY_MS = 250L
        const val CLOSE_TIMEOUT_MS = 5_000L
    }
}
/** Same-source authorization may survive a media generation reset, but never serial retirement. */
internal fun acceptUpdateSource(sourceCurrent: Boolean,authorization: Boolean,generationCurrent: Boolean,retiring: Boolean): Boolean =
    sourceCurrent && !retiring && (authorization || generationCurrent)

