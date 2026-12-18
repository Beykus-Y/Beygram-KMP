package com.beykus.beygram.kmp.sessions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * State controller for Active Devices / Sessions, ported 1-to-1 from BeyGram's `ActiveSessionsScreen`.
 * Serializes writes, handles bounded timeouts with `uncertain` confirmation lock, and reconciles
 * details/termination targets when sessions disappear on the server.
 */
class SessionsController(
    private val repository: SessionsRepository,
    private val scope: CoroutineScope,
    private val unknownDeviceLabel: String = "Неизвестное устройство",
    private val timeoutActionLabel: String = "Запрос не отвечает. Обновляем сеансы…",
    private val timeoutLoadLabel: String = "Не удалось загрузить сеансы вовремя",
) {
    var sessions by mutableStateOf<List<DeviceSession>>(emptyList())
        private set
    var inactiveTtlDays by mutableStateOf<Int?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var targetSessionId by mutableStateOf<Long?>(null)
        private set
    var confirmTerminateAll by mutableStateOf(false)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set
    var uncertain by mutableStateOf(false)
        private set

    var detailSessionId by mutableStateOf<Long?>(null)
        private set
    var detailError by mutableStateOf<String?>(null)
        private set
    var ttlOpen by mutableStateOf(false)
        private set
    var ttlError by mutableStateOf<String?>(null)
        private set

    val currentSession: DeviceSession? get() = sessions.firstOrNull { it.current }
    val otherSessions: List<DeviceSession> get() = sessions.filterNot { it.current }
    val detailSession: DeviceSession? get() = sessions.firstOrNull { it.id == detailSessionId }
    val chosenTerminationSession: DeviceSession? get() = sessions.firstOrNull { it.id == targetSessionId }

    fun refresh() {
        if (busy) return
        scope.launch { loadInternal() }
    }

    fun openDetail(sessionId: Long) {
        detailSessionId = sessionId
        detailError = null
    }

    fun closeDetail() {
        detailSessionId = null
        detailError = null
    }

    fun askTerminate(sessionId: Long) {
        targetSessionId = sessionId
        confirmTerminateAll = false
        actionError = null
        uncertain = false
    }

    fun askTerminateAll() {
        targetSessionId = null
        confirmTerminateAll = true
        actionError = null
        uncertain = false
    }

    fun closeTerminateDialog() {
        if (busy) return
        clearDialogState()
    }

    fun terminateConfirmed() {
        if (busy) return
        actionError = null
        if (confirmTerminateAll) {
            runWrite(
                onError = { actionError = it },
                onDone = { clearDialogState(); refresh() },
                onTimeout = { actionError = timeoutActionLabel; uncertain = true; refresh() },
            ) { repository.terminateAllOtherSessions() }
        } else {
            val id = targetSessionId ?: return
            runWrite(
                onError = { actionError = it },
                onDone = { clearDialogState(); refresh() },
                onTimeout = { actionError = timeoutActionLabel; uncertain = true; refresh() },
            ) { repository.terminateSession(id) }
        }
    }

    fun confirmThisDevice(sessionId: Long) {
        detailError = null
        runWrite(
            onError = { detailError = it },
            onDone = { refresh() },
            onTimeout = { detailError = timeoutActionLabel; refresh() },
        ) { repository.confirmSession(sessionId) }
    }

    fun setCalls(sessionId: Long, enabled: Boolean) {
        detailError = null
        runWrite(
            onError = { detailError = it },
            onDone = { refresh() },
            onTimeout = { detailError = timeoutActionLabel; refresh() },
        ) { repository.setCanAcceptCalls(sessionId, enabled) }
    }

    fun setSecretChats(sessionId: Long, enabled: Boolean) {
        detailError = null
        runWrite(
            onError = { detailError = it },
            onDone = { refresh() },
            onTimeout = { detailError = timeoutActionLabel; refresh() },
        ) { repository.setCanAcceptSecretChats(sessionId, enabled) }
    }

    fun openTtlSheet() {
        ttlError = null
        ttlOpen = true
    }

    fun closeTtlSheet() {
        ttlOpen = false
        ttlError = null
    }

    fun applyTtl(days: Int) {
        if (days == inactiveTtlDays) {
            ttlOpen = false
            return
        }
        ttlError = null
        runWrite(
            onError = { ttlError = it },
            onDone = { ttlOpen = false; refresh() },
            onTimeout = { ttlError = timeoutActionLabel; refresh() },
        ) { repository.setInactiveSessionTtl(days) }
    }

    private suspend fun loadInternal() {
        loading = true
        error = null
        try {
            when (val request = awaitSessionRequest(SESSION_LOAD_TIMEOUT_MS) { repository.getActiveSessions() }) {
                is SessionAwait.Completed -> request.result.fold(
                    onSuccess = { loaded ->
                        sessions = loaded.sessions.sortedWith(sessionOrder)
                        inactiveTtlDays = loaded.inactiveSessionTtlDays
                        uncertain = false
                        reconcileDialogs()
                    },
                    onFailure = { err ->
                        error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить сеансы"
                    },
                )

                SessionAwait.TimedOut -> error = timeoutLoadLabel
            }
        } catch (c: CancellationException) {
            throw c
        } catch (err: Throwable) {
            error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить сеансы"
        } finally {
            loading = false
        }
    }

    private fun runWrite(
        onError: (String) -> Unit,
        onDone: () -> Unit,
        onTimeout: () -> Unit,
        write: suspend () -> Result<Unit>,
    ) {
        if (busy || loading) return
        busy = true
        scope.launch {
            try {
                when (val request = awaitSessionRequest(SESSION_ACTION_TIMEOUT_MS, write)) {
                    is SessionAwait.Completed -> request.result.fold(
                        onSuccess = { onDone() },
                        onFailure = { err ->
                            onError(err.message?.takeIf { it.isNotBlank() } ?: "Не удалось выполнить действие")
                        },
                    )

                    SessionAwait.TimedOut -> onTimeout()
                }
            } catch (c: CancellationException) {
                throw c
            } catch (err: Throwable) {
                onError(err.message?.takeIf { it.isNotBlank() } ?: "Не удалось выполнить действие")
            } finally {
                busy = false
            }
        }
    }

    private fun reconcileDialogs() {
        val open = detailSessionId
        if (open != null && sessions.none { it.id == open }) {
            closeDetail()
        }
        if (!busy) {
            val chosen = targetSessionId
            if (chosen != null && sessions.none { it.id == chosen && !it.current }) {
                clearDialogState()
            }
            if (confirmTerminateAll && sessions.none { !it.current }) {
                clearDialogState()
            }
        }
    }

    private fun clearDialogState() {
        targetSessionId = null
        confirmTerminateAll = false
        actionError = null
        uncertain = false
    }

    fun titleFor(session: DeviceSession): String =
        session.device.ifBlank { session.platform.ifBlank { session.application.ifBlank { unknownDeviceLabel } } }

    companion object {
        val sessionOrder: Comparator<DeviceSession> = compareByDescending<DeviceSession> { it.current }
            .thenByDescending { it.unconfirmed }
            .thenByDescending { it.passwordPending }
            .thenByDescending { it.lastActive }
    }
}
