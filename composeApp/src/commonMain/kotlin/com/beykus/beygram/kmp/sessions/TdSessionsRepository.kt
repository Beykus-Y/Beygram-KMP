package com.beykus.beygram.kmp.sessions

import io.xbot.tdlib.api.ConfirmSession
import io.xbot.tdlib.api.GetActiveSessions
import io.xbot.tdlib.api.Sessions
import io.xbot.tdlib.api.SetInactiveSessionTtl
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.api.TerminateAllOtherSessions
import io.xbot.tdlib.api.TerminateSession
import io.xbot.tdlib.api.ToggleSessionCanAcceptCalls
import io.xbot.tdlib.api.ToggleSessionCanAcceptSecretChats
import kotlinx.coroutines.CancellationException

interface SessionsRepository {
    suspend fun getActiveSessions(): Result<ActiveSessions>
    suspend fun terminateSession(sessionId: Long): Result<Unit>
    suspend fun terminateAllOtherSessions(): Result<Unit>
    suspend fun confirmSession(sessionId: Long): Result<Unit>
    suspend fun setInactiveSessionTtl(days: Int): Result<Unit>
    suspend fun setCanAcceptCalls(sessionId: Long, canAcceptCalls: Boolean): Result<Unit>
    suspend fun setCanAcceptSecretChats(sessionId: Long, canAcceptSecretChats: Boolean): Result<Unit>
}

class TdSessionsRepository internal constructor(
    private val send: suspend (TdFunction<out TdObject>) -> TdObject,
) : SessionsRepository {
    override suspend fun getActiveSessions(): Result<ActiveSessions> = runCatchingExceptCancellation {
        activeSessionsOf(send(GetActiveSessions) as Sessions)
    }

    override suspend fun terminateSession(sessionId: Long): Result<Unit> = runCatchingExceptCancellation {
        send(TerminateSession(sessionId = sessionId))
        Unit
    }

    override suspend fun terminateAllOtherSessions(): Result<Unit> = runCatchingExceptCancellation {
        send(TerminateAllOtherSessions)
        Unit
    }

    override suspend fun confirmSession(sessionId: Long): Result<Unit> = runCatchingExceptCancellation {
        send(ConfirmSession(sessionId = sessionId))
        Unit
    }

    override suspend fun setInactiveSessionTtl(days: Int): Result<Unit> = runCatchingExceptCancellation {
        require(days in 1..366) { "Inactive session TTL must be between 1 and 366 days" }
        send(SetInactiveSessionTtl(inactiveSessionTtlDays = days))
        Unit
    }

    override suspend fun setCanAcceptCalls(sessionId: Long, canAcceptCalls: Boolean): Result<Unit> =
        runCatchingExceptCancellation {
            send(ToggleSessionCanAcceptCalls(sessionId = sessionId, canAcceptCalls = canAcceptCalls))
            Unit
        }

    override suspend fun setCanAcceptSecretChats(sessionId: Long, canAcceptSecretChats: Boolean): Result<Unit> =
        runCatchingExceptCancellation {
            send(
                ToggleSessionCanAcceptSecretChats(
                    sessionId = sessionId,
                    canAcceptSecretChats = canAcceptSecretChats,
                )
            )
            Unit
        }

    private inline fun <T> runCatchingExceptCancellation(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
