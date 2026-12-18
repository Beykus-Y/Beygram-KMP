package com.beykus.beygram.kmp.sessions

import io.xbot.tdlib.api.GetActiveSessions
import io.xbot.tdlib.api.Ok
import io.xbot.tdlib.api.Sessions
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.api.TerminateSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** A confirmation from this account's last successfully loaded device list. Not persisted or logged. */
class SessionTermination internal constructor(
    internal val accountId: Long,
    internal val currentId: Long,
    internal val targetId: Long,
) {
    override fun toString(): String = "SessionTermination(redacted)"
}

enum class RevocationState {
    Idle,
    CheckingTarget,
    Sent,
    TakingLonger,
    Verified,
    TargetUnavailable,
    AwaitingVerification,
    ;

    val inFlight: Boolean
        get() = this == CheckingTarget || this == Sent || this == TakingLonger
    val canStart: Boolean
        get() = !inFlight && this != AwaitingVerification
}

interface SessionsRepository {
    val revocation: StateFlow<RevocationState>
    suspend fun getActiveSessions(): Result<ActiveSessions>
    /** Queues one selection originally obtained from this gateway; performs a fresh server check. */
    fun terminateConfirmed(target: SessionTermination): Boolean
}

/**
 * Owned by the TDLib gateway, not the settings view. Navigation and UI deadlines never cancel
 * a submitted mutation. TDLib can persist/replay resetAuthorization after shutdown. Only a
 * single known session is eligible; there is no broad reset command in this boundary.
 */
internal class TdSessionsRepository(
    private val lifetime: CoroutineScope,
    private val isAuthorized: () -> Boolean,
    private val getAccountId: suspend () -> Long,
    private val send: suspend (TdFunction<out TdObject>) -> TdObject,
) : SessionsRepository {
    private val lane = Mutex()
    private val _revocation = MutableStateFlow(RevocationState.Idle)
    override val revocation: StateFlow<RevocationState> = _revocation.asStateFlow()
    // Guarded by lane, never exposed in UI state, saved state or errors.
    private var unresolved: SessionTermination? = null

    override suspend fun getActiveSessions(): Result<ActiveSessions> {
        val safe = readSnapshot() ?: return Result.failure(SessionSnapshotUnavailable())
        if (lane.tryLock()) {
            try {
                val pending = unresolved
                if (pending != null && safe.verifiesRemoval(pending)) {
                    unresolved = null
                    _revocation.value = RevocationState.Verified
                }
            } finally { lane.unlock() }
        }
        return Result.success(safe)
    }

    override fun terminateConfirmed(target: SessionTermination): Boolean {
        if (!lifetime.isActive || !isAuthorized() || !lane.tryLock()) return false
        if (!_revocation.value.canStart || target.currentId == target.targetId || target.targetId == 0L) {
            lane.unlock()
            return false
        }
        _revocation.value = RevocationState.CheckingTarget
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val current = readSnapshot()
                if (current == null || !current.matches(target) ||
                    current.sessions.none { it.id == target.targetId && !it.current } || !isAuthorized()
                ) {
                    _revocation.value = RevocationState.TargetUnavailable
                    return@launch
                }
                unresolved = target
                _revocation.value = RevocationState.Sent
                val notice = launch {
                    delay(SESSION_ACTION_TIMEOUT_MS)
                    _revocation.compareAndSet(RevocationState.Sent, RevocationState.TakingLonger)
                }
                try {
                    // A non-Ok response or transport error does not prove the server did not act.
                    // Even an Ok is not proof of removal; pinned TDLib wraps some false responses.
                    check(send(TerminateSession(sessionId = target.targetId)) is Ok)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // Reconcile below; do not expose third-party error text in UI or diagnostics.
                } finally {
                    notice.cancel()
                }
                val result = readSnapshot()
                if (result != null && result.verifiesRemoval(target)) {
                    unresolved = null
                    _revocation.value = RevocationState.Verified
                } else {
                    _revocation.value = RevocationState.AwaitingVerification
                }
            } finally {
                // App/gateway shutdown is the only normal cancellation path. Keep the outcome
                // uncertain; a replacement gateway must always get a fresh list and confirmation.
                if (_revocation.value.inFlight) {
                    _revocation.value = if (unresolved != null) RevocationState.AwaitingVerification
                    else RevocationState.TargetUnavailable
                }
                lane.unlock()
            }
        }
        return true
    }

    private suspend fun readSnapshot(): ActiveSessions? = withTimeoutOrNull(SESSION_LOAD_TIMEOUT_MS) {
        try {
            if (!isAuthorized()) return@withTimeoutOrNull null
            val owner = getAccountId()
            val response = send(GetActiveSessions) as Sessions
            if (!isAuthorized() || owner <= 0L || getAccountId() != owner || !isAuthorized() ||
                response.sessions.count { it.isCurrent } != 1 ||
                response.sessions.any { it.id == 0L } ||
                response.sessions.map { it.id }.toSet().size != response.sessions.size
            ) return@withTimeoutOrNull null
            activeSessionsOf(response, owner)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
    }

    private fun ActiveSessions.matches(target: SessionTermination): Boolean =
        accountId == target.accountId && currentId == target.currentId

    private fun ActiveSessions.verifiesRemoval(target: SessionTermination): Boolean =
        matches(target) && sessions.none { it.id == target.targetId }

    private class SessionSnapshotUnavailable : IllegalStateException("Could not verify active devices.")
}
