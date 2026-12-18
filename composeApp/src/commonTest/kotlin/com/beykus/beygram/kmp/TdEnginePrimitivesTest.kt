package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import io.xbot.tdlib.api.Error as TdApiError
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TdEnginePrimitivesTest {
    @Test fun coalescedPublisherDoesNotPublishTwiceWhenFlushSupersedesScheduledRun() = runTest {
        var publishes = 0
        val publisher = CoalescedPublisher(backgroundScope, delayMs = 100) { publishes++ }
        publisher.request()
        runCurrent()
        publisher.flushNow()
        assertEquals(1, publishes)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, publishes)

        publisher.request()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, publishes)

        publisher.request()
        publisher.request()
        publisher.request()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(3, publishes)
    }

    @Test fun coalescedPublisherRequestAfterFlushPublishesLater() = runTest {
        var publishes = 0
        val publisher = CoalescedPublisher(backgroundScope, delayMs = 50) { publishes++ }
        publisher.flushNow()
        assertEquals(1, publishes)
        publisher.request()
        advanceTimeBy(49)
        runCurrent()
        assertEquals(1, publishes)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, publishes)
    }

    @Test fun priorityLaneSemaphoreGrantsHighestPriorityFirstAndBreaksTiesFifo() = runTest {
        val semaphore = PriorityLaneSemaphore(maxPermits = 1)
        val holder = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        backgroundScope.launch {
            semaphore.withPermit(10) { holder.await() }
        }
        runCurrent()
        val order = listOf("low-4" to 4, "mid-24a" to 24, "high-32" to 32, "mid-24b" to 24)
        for ((name, priority) in order) {
            val gate = CompletableDeferred<Unit>()
            gates += gate
            backgroundScope.launch {
                semaphore.withPermit(priority) {
                    started += name
                    gate.await()
                }
            }
            runCurrent()
        }
        assertTrue(started.isEmpty())
        fun release(name: String) {
            val index = order.indexOfFirst { it.first == name }
            gates[index].complete(Unit)
            runCurrent()
        }
        holder.complete(Unit)
        runCurrent()
        assertEquals(listOf("high-32"), started)
        release("high-32")
        assertEquals(listOf("high-32", "mid-24a"), started)
        release("mid-24a")
        // The two priority-24 waiters tie; the earlier arrival runs first.
        assertEquals(listOf("high-32", "mid-24a", "mid-24b"), started)
        release("mid-24b")
        assertEquals(listOf("high-32", "mid-24a", "mid-24b", "low-4"), started)
    }

    @Test fun lowPriorityWaiterAgesAndCannotStarveUnderContinuousHighPriorityArrivals() = runTest {
        val semaphore = PriorityLaneSemaphore(maxPermits = 1, agingStep = 4)
        val holder = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        backgroundScope.launch { semaphore.withPermit(99) { holder.await() } }
        runCurrent()
        gates["low"] = CompletableDeferred()
        backgroundScope.launch {
            semaphore.withPermit(4) {
                started += "low"
                gates.getValue("low").await()
            }
        }
        runCurrent()
        holder.complete(Unit)
        var high = 0
        var guard = 0
        while ("low" !in started && guard++ < 20) {
            val id = "high-${high++}"
            gates[id] = CompletableDeferred()
            backgroundScope.launch {
                semaphore.withPermit(32) {
                    started += id
                    gates.getValue(id).await()
                }
            }
            runCurrent()
            // Release whoever currently holds the permit.
            val active = started.lastOrNull() ?: break
            gates[active]?.complete(Unit)
            runCurrent()
            if (active == "low") break
        }
        assertTrue("low" in started, "low priority waiter starved: $started")
        assertTrue(started.indexOf("low") <= 8, "Aging should promote the waiter quickly: $started")
    }

    @Test fun cancelledWaiterIsRemovedAndDoesNotLeakPermit() = runTest {
        val semaphore = PriorityLaneSemaphore(maxPermits = 1)
        val holder = CompletableDeferred<Unit>()
        backgroundScope.launch { semaphore.withPermit(10) { holder.await() } }
        runCurrent()
        val cancelledStarted = CompletableDeferred<Unit>()
        val cancelledJob = backgroundScope.launch {
            semaphore.withPermit(32) { cancelledStarted.complete(Unit) }
        }
        runCurrent()
        cancelledJob.cancel()
        runCurrent()
        assertFalse(cancelledStarted.isCompleted)
        val next = CompletableDeferred<Unit>()
        backgroundScope.launch {
            semaphore.withPermit(4) { next.complete(Unit) }
        }
        runCurrent()
        holder.complete(Unit)
        runCurrent()
        assertTrue(next.isCompleted)
    }

    @Test fun tokenPromotesQueuedWaiter() = runTest {
        val semaphore = PriorityLaneSemaphore(maxPermits = 1)
        val holder = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        backgroundScope.launch { semaphore.withPermit(99) { holder.await() } }
        runCurrent()
        val token = PriorityLaneSemaphore.Token()
        val promotedGate = CompletableDeferred<Unit>()
        backgroundScope.launch {
            semaphore.withPermit(4, token) {
                order += "promoted"
                promotedGate.await()
            }
        }
        runCurrent()
        val otherGate = CompletableDeferred<Unit>()
        backgroundScope.launch {
            semaphore.withPermit(24) {
                order += "other"
                otherGate.await()
            }
        }
        runCurrent()
        semaphore.promote(token, 32)
        holder.complete(Unit)
        runCurrent()
        assertEquals(listOf("promoted"), order)
        promotedGate.complete(Unit)
        runCurrent()
        assertEquals(listOf("promoted", "other"), order)
    }

    @Test fun floodWaitClassificationParsesRetryAfterAndIsTransient() {
        val flood = TdException(TdApiError(420, "FLOOD_WAIT_7"))
        assertTrue(TdErrorClassification.isFloodWait(flood))
        assertEquals(7L, TdErrorClassification.floodRetryAfterSeconds(flood))
        assertTrue(TdErrorClassification.isTransientDownloadError(flood))

        val oddCodeFlood = TdException(TdApiError(400, "FLOOD_WAIT_3"))
        assertTrue(TdErrorClassification.isFloodWait(oddCodeFlood))
        assertTrue(TdErrorClassification.isTransientDownloadError(oddCodeFlood))
        assertEquals(3L, TdErrorClassification.floodRetryAfterSeconds(oddCodeFlood))

        val forbidden = TdException(TdApiError(403, "Forbidden"))
        assertFalse(TdErrorClassification.isFloodWait(forbidden))
        assertFalse(TdErrorClassification.isTransientDownloadError(forbidden))
        assertEquals(null, TdErrorClassification.floodRetryAfterSeconds(forbidden))
    }

    @Test fun mediaGrantBoundsNeverEvictLiveRefsAndBlacklistsArePerChat() {
        fun ref(chat: Long, file: Int) = ChatMediaRef(chat, file, ChatMediaKind.Photo, 100, canDownload = true)
        val old = ref(1, 1)
        val live = ref(1, 2)
        val newer = (3..6).map { ref(1, it) }
        var previous: Set<ChatMediaRef> = linkedSetOf(old, live)
        for (item in newer) {
            previous = ChatMediaLedger.boundGrants(previous, item, limit = 3) { it == live }
        }
        assertEquals(3, previous.size)
        assertTrue(live in previous, "Observed ref must survive grant trimming")
        assertFalse(old in previous)
        assertTrue(ref(1, 6) in previous)

        var ledger = ChatMediaLedger.putPerChat(emptyMap(), chat = 1L, entries = mapOf(1L to 10L, 2L to 20L), limit = 2)
        ledger = ChatMediaLedger.putPerChat(ledger, chat = 2L, entries = mapOf(9L to 90L), limit = 2)
        ledger = ChatMediaLedger.putPerChat(ledger, chat = 1L, entries = mapOf(3L to 30L), limit = 2)
        assertEquals(mapOf(2L to 20L, 3L to 30L), ledger[1L])
        assertEquals(mapOf(9L to 90L), ledger[2L], "A busy chat must not flush another chat's revoked ids")
    }

    @Test fun mediaLoaderMapsNullImageBytesToFailedExceptVoicePayload() = runTest {
        val ref = UiMediaRef(chat = 1, file = 5, kind = UiMediaKind.Photo, bytes = 10, width = 1, height = 1, allowed = true)
        val nullBytesGateway = object : Telegram, ChatMediaGateway {
            override val login: Flow<LoginStep> = flowOf(LoginStep.Ready)
            override val changedChats: Flow<Long> = flowOf()
            override suspend fun start() = ""
            override suspend fun configure(apiId: Int, apiHash: String) {}
            override suspend fun authenticate(step: LoginStep, value: String) {}
            override suspend fun chats(): List<ChatRow> = emptyList()
            override suspend fun open(chat: Long) {}
            override suspend fun history(chat: Long): List<TextRow> = emptyList()
            override suspend fun leave(chat: Long) {}
            override suspend fun send(chat: Long, text: String) {}
            override suspend fun shutdown() {}
            override fun close() {}
            override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = flowOf(ChatMediaTransfer.Cached(null))
        }
        assertIs<UiMediaState.Failed>(mediaLoader(nullBytesGateway)!!.load(ref).first())

        val voiceGateway = object : Telegram, ChatMediaGateway {
            override val login: Flow<LoginStep> = flowOf(LoginStep.Ready)
            override val changedChats: Flow<Long> = flowOf()
            override suspend fun start() = ""
            override suspend fun configure(apiId: Int, apiHash: String) {}
            override suspend fun authenticate(step: LoginStep, value: String) {}
            override suspend fun chats(): List<ChatRow> = emptyList()
            override suspend fun open(chat: Long) {}
            override suspend fun history(chat: Long): List<TextRow> = emptyList()
            override suspend fun leave(chat: Long) {}
            override suspend fun send(chat: Long, text: String) {}
            override suspend fun shutdown() {}
            override fun close() {}
            override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> =
                flowOf(ChatMediaTransfer.Cached(null, byteArrayOf(1, 2, 3)))
        }
        val voiceRef = ref.copy(kind = UiMediaKind.Voice)
        val voiceState = voiceGateway.let { mediaLoader(it)!!.load(voiceRef).first() }
        assertIs<UiMediaState.Cached>(voiceState)
        assertEquals(null, voiceState.image)
    }
}
