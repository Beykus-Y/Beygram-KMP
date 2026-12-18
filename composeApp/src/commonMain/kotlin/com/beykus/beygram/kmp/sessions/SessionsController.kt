package com.beykus.beygram.kmp.sessions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Settings-only presentation state; mutation ownership stays in the account's gateway. */
class SessionsController(
    private val repository: SessionsRepository,
    private val scope: CoroutineScope,
) {
    var sessions by mutableStateOf<List<DeviceSession>>(emptyList())
        private set
    var inactiveTtlDays by mutableStateOf<Int?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var targetSessionId by mutableStateOf<Long?>(null)
        private set
    var detailSessionId by mutableStateOf<Long?>(null)
        private set

    private var snapshot: ActiveSessions? = null
    private var loadingNow = false
    private var pending: SessionTermination? = null

    val currentSession: DeviceSession? get() = sessions.firstOrNull { it.current }
    val otherSessions: List<DeviceSession> get() = sessions.filterNot { it.current }
    val detailSession: DeviceSession? get() = sessions.firstOrNull { it.id == detailSessionId }
    val chosenTerminationSession: DeviceSession? get() = sessions.firstOrNull { it.id == targetSessionId && !it.current }

    fun refresh() {
        if (loadingNow || repository.revocation.value.inFlight) return
        loadingNow = true
        loading = true
        snapshot = null
        closeTerminateDialog()
        error = null
        scope.launch {
            try {
                repository.getActiveSessions().fold(
                    onSuccess = { loaded ->
                        snapshot = loaded
                        sessions = loaded.sessions.sortedWith(sessionOrder)
                        inactiveTtlDays = loaded.inactiveSessionTtlDays
                        if (detailsMissing()) closeDetail()
                    },
                    onFailure = { showSnapshotFailure() },
                )
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                showSnapshotFailure()
            } finally {
                loading = false
                loadingNow = false
            }
        }
    }

    fun openDetail(sessionId: Long) {
        if (!loading && snapshot != null && sessions.any { it.id == sessionId }) detailSessionId = sessionId
    }

    fun closeDetail() {
        detailSessionId = null
    }

    fun askTerminate(sessionId: Long) {
        if (loading || !repository.revocation.value.canStart) return
        val confirmedList = snapshot ?: return
        val current = confirmedList.currentId ?: return
        if (confirmedList.sessions.none { it.id == sessionId && !it.current }) return
        pending = SessionTermination(confirmedList.accountId, current, sessionId)
        targetSessionId = sessionId
        closeDetail()
    }

    fun closeTerminateDialog() {
        pending = null
        targetSessionId = null
    }

    fun terminateConfirmed() {
        if (loading || !repository.revocation.value.canStart) return
        val request = pending ?: return
        val state = snapshot ?: return
        if (request.accountId != state.accountId || request.currentId != state.currentId ||
            state.sessions.none { it.id == request.targetId && !it.current }) return
        if (repository.terminateConfirmed(request)) closeTerminateDialog()
    }

    fun titleFor(session: DeviceSession): String = session.device.ifBlank {
        session.platform.ifBlank { session.application.ifBlank { "Unknown device" } }
    }

    private fun detailsMissing(): Boolean = detailSessionId?.let { id -> sessions.none { it.id == id } } == true

    private fun showSnapshotFailure() {
        error = "Could not verify active devices."
        snapshot = null
        sessions = emptyList()
        inactiveTtlDays = null
        closeDetail()
        closeTerminateDialog()
    }

    companion object {
        val sessionOrder: Comparator<DeviceSession> = compareByDescending<DeviceSession> { it.current }
            .thenByDescending { it.unconfirmed }
            .thenByDescending { it.passwordPending }
            .thenByDescending { it.lastActive }
    }
}
