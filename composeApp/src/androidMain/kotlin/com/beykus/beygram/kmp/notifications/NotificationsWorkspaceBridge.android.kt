package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beykus.beygram.kmp.ChatMediaGateway
import com.beykus.beygram.kmp.LocalAndroidAccountSlot
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.ChatMediaTransfer
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

@Composable
actual fun NotificationsWorkspaceHost(
    controller: NotificationsController,
    authorized: Boolean,
    mediaGateway: ChatMediaGateway?,
    preferences: NotificationPreferences,
    onOpenWindow: () -> Unit,
    onExitApplication: () -> Unit,
    authEpoch: Long,
) {
    val context = LocalContext.current
    val slot = LocalAndroidAccountSlot.current
    val accountId = slot.id
    val runtime = remember(context) { AndroidNotificationRuntime.get(context) }
    val state by controller.notificationsState.collectAsState()
    val presentation by controller.notificationPresentation.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var hostForeground by remember(lifecycle) { androidx.compose.runtime.mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> hostForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val effectivePresentation = presentation.copy(
        foreground = presentation.foreground && hostForeground,
        openedChats = if (hostForeground) presentation.openedChats else emptySet(),
    )
    val verified by controller.notificationIdentityVerified?.collectAsState()
        ?: remember { mutableStateOf(true) }
    val owner by controller.notificationOwner?.collectAsState() ?: remember { mutableStateOf<NotificationOwner?>(null) }
    val retired by controller.notificationSessionRetired?.collectAsState() ?: remember { mutableStateOf(false) }
    val revision by runtime.revision.collectAsState()
    val bindingRevision by runtime.ownerBindingRevision.collectAsState()
    val visible = authorized && verified && owner?.userId?.let { it > 0 } == true && owner?.authEpoch == authEpoch && !retired
    val triggerGateway = controller as? TdGateway
    val triggers = triggerGateway?.triggerWords
    val triggerState by triggers?.state?.collectAsState() ?: remember { mutableStateOf(TriggerWordsState()) }
    val triggerChanges by triggerGateway?.triggerMetadataChanges?.collectAsState()
        ?: remember { mutableStateOf(0L) }
    val triggerRenderer = remember(context,controller,authEpoch,accountId,slot.hostToken) {
        if (triggerGateway != null) AndroidTriggerAlerts(context,accountId) else null
    }
    val latestPreferences by rememberUpdatedState(preferences)
    val latestAuthorized by rememberUpdatedState(authorized)
    val latestVerified by rememberUpdatedState(verified)
    val latestEpoch by rememberUpdatedState(authEpoch)
    val latestNotificationOwner by rememberUpdatedState(owner)
    val latestRetired by rememberUpdatedState(retired)
    DisposableEffect(triggerRenderer) {
        // Clear generic notifications surviving a dead prior host; no foreign prefix.
        if (slot.hostCurrent()) triggerRenderer?.cancelAll()
        onDispose {
            if (slot.hostCurrent()) triggerRenderer?.cancelAll()
            else triggerRenderer?.cancelOwnPosted()
        }
    }
    LaunchedEffect(triggerState.pending,triggerState.identity,triggerState.revision,triggerChanges,
        preferences,effectivePresentation,authorized,verified,authEpoch,owner,retired,bindingRevision) {
        if (triggerRenderer == null || triggerGateway == null || triggers == null) return@LaunchedEffect
        if (!slot.hostCurrent()) { triggerRenderer.cancelOwnPosted(); return@LaunchedEffect }
        val triggerOwner = triggerState.identity
        val job = currentCoroutineContext()[Job]
        fun bindingCurrent(identity: TriggerIdentity): Boolean {
            val proof = latestNotificationOwner ?: return false
            return !latestRetired && proof.userId == identity.account && proof.authEpoch == identity.epoch &&
                proof.generation == identity.probe &&
                slot.hostCurrent() && runtime.isActiveNotificationOwner(controller,proof,accountId,slot.hostToken)
        }
        fun allowed(alert: TriggerAlert): Boolean = job?.isActive == true && bindingCurrent(alert.identity) &&
            mayDeliverTrigger(alert,latestPreferences,triggerGateway.notificationPresentation.value.let { current ->
                val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                current.copy(foreground = current.foreground && foreground, openedChats = if (foreground) current.openedChats else emptySet())
            },
                latestAuthorized && latestVerified && alert.identity.epoch == latestEpoch) {
                triggerGateway.triggerAlertStillAllowed(alert)
            }
        val bindingReady = triggerOwner?.let(::bindingCurrent) == true
        if (!latestAuthorized || !latestVerified || triggerOwner == null || triggerOwner.epoch != latestEpoch ||
            triggers.currentIdentity() != triggerOwner || !bindingReady || !latestPreferences.enabled) {
            if (slot.hostCurrent()) triggerRenderer.cancelAll() else triggerRenderer.cancelOwnPosted()
        } else {
            // Receipt-time invalidation makes already published Android alerts
            // retractable without touching unrelated notification channels.
            triggerRenderer.cancelInvalid(::allowed)
        }
        // A positive trigger match can precede #56's durable active-store
        // binding. Do not consume it until the exact binding is available;
        // ownerBindingRevision wakes this effect on binding/owner changes.
        if (triggerOwner == null || !bindingReady) return@LaunchedEffect
        val pending = triggers.takePending(triggerOwner) {
            job?.isActive == true && bindingCurrent(triggerOwner)
        }
        for (alert in pending) {
            currentCoroutineContext().ensureActive()
            if (allowed(alert)) triggerRenderer.post(alert) { allowed(alert) }
        }
    }

    val avatarBytes = remember(controller, mediaGateway, visible, authEpoch, owner) {
        mutableStateMapOf<NotificationAvatarKey, ByteArray>()
    }

    DisposableEffect(runtime, controller, authEpoch,accountId,slot.hostToken) {
        runtime.attachController(controller, authEpoch,accountId,slot.hostToken,slot.hostCurrent)
        onDispose { runtime.detachController(controller, authEpoch,accountId,slot.hostToken) }
    }

    // A changed file/revision or revoked grant cannot reuse the previous chat's bytes.
    // The effect is cancelled on session/auth/grant changes; never cache a failed load.
    LaunchedEffect(state.groups, mediaGateway, visible, authEpoch, owner) {
        val wanted = state.groups.mapNotNull { notificationAvatarKey(it, visible, authEpoch) }.toSet()
        avatarBytes.keys.filterNot { it in wanted }.forEach { avatarBytes.remove(it) }
        if (!visible || mediaGateway == null) return@LaunchedEffect
        for (key in wanted) {
            if (avatarBytes.containsKey(key)) continue
            val cached = withTimeoutOrNull(3_000) {
                mediaGateway.transferMedia(key.ref)
                    .firstOrNull { it is ChatMediaTransfer.Cached } as? ChatMediaTransfer.Cached
            }
            cached?.imageBytes?.let { avatarBytes[key] = it }
        }
    }

    val enrichedGroups = remember(state.groups, avatarBytes.toMap(), visible, authEpoch) {
        state.groups.map { notificationWithAvatar(it, visible, authEpoch, avatarBytes) }
    }

    LaunchedEffect(enrichedGroups, state.initialized, state.snapshot, state.totalUnreadChats, preferences, effectivePresentation, authorized, verified, authEpoch, owner, retired, revision) {
        runtime.render(
            state = state.copy(groups = enrichedGroups),
            config = preferences,
            presentation = effectivePresentation,
            authorized = authorized,
            identityVerified = verified,
            authEpoch = authEpoch,
            controller = controller,
            expectedOwner = owner,
            accountId = accountId,
            hostToken = slot.hostToken,
        )
    }
}
