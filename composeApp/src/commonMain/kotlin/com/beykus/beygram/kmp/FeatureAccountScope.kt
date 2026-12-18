package com.beykus.beygram.kmp

import io.xbot.tdlib.api.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A paused or superseded feature request must not publish titles, previews or media grants. */
internal class FeatureAccountScope(private val lifetime: Job?, private val isReady: () -> Boolean) {
    internal class Ticket(val lifetime: Job)
    internal class Retired : CancellationException("Folder/search account changed")
    private val lock = Mutex()
    private val ticket = MutableStateFlow(Ticket(Job(lifetime)))

    fun current(): Ticket? = ticket.value.takeIf { isReady() && it.lifetime.isActive }
    fun requireCurrent(expected: Ticket) {
        if (current() !== expected) throw Retired()
    }

    suspend fun invalidate() = lock.withLock {
        val old = ticket.value
        ticket.value = Ticket(Job(lifetime))
        old.lifetime.cancel(Retired())
    }

    suspend fun <T> publish(expected: Ticket, block: () -> T): T = lock.withLock {
        requireCurrent(expected)
        block()
    }

    suspend fun <T> request(block: suspend (Ticket) -> T): T = coroutineScope {
        val current = current() ?: throw Retired()
        val request = async(start = CoroutineStart.LAZY) { block(current) }
        val listener = current.lifetime.invokeOnCompletion { request.cancel(Retired()) }
        try {
            requireCurrent(current)
            val value = request.await()
            requireCurrent(current)
            value
        } finally {
            listener.dispose()
        }
    }

    suspend fun <T> result(block: suspend (Ticket) -> T): Result<T> = try {
        Result.success(request(block))
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal fun Message.canShowWorkspacePreview(): Boolean =
    canBeSaved && selfDestructType == null && ephemeralContent == null && restrictionInfo == null

internal fun Message.workspacePreview(limit: Int): String =
    if (!canShowWorkspacePreview()) "" else chatBody().take(limit).replace('\n', ' ').replace('\r', ' ')
