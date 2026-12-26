package com.beykus.beygram.kmp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ChatMediaDownloadsTest {
    private val ref = ChatMediaRef(22,77,ChatMediaKind.Photo,100,120,80,true)
    private fun event(bytes: Long, complete: Boolean = false) =
        ChatMediaFile(77,100,bytes,true,complete,"fixture-only")
    @Test fun cancelledOwnerReleasesRegistrySlotEvenWhileRegistryMutexIsContended() = runTest {
        val registryMutex = kotlinx.coroutines.sync.Mutex()
        val registry = SharedMediaFileLocks(registryMutex)
        val entered = CompletableDeferred<Unit>()
        val owner = launch {
            registry.withLock(77) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        assertEquals(1, registry.activeSlotCount())
        registryMutex.lock()
        try {
            owner.cancel()
            runCurrent()
            // Cleanup must wait for the registry lock rather than abort from cancellation.
            assertFalse(owner.isCompleted)
        } finally {
            registryMutex.unlock()
        }
        owner.join()
        assertEquals(0, registry.activeSlotCount())
        assertEquals("new owner", registry.withLock(77) { "new owner" })
        assertEquals(0, registry.activeSlotCount())
    }

    @Test fun coalescesTwoObserversAndCancelsOnlyAfterLastViewerLeaves() = runTest {
        var nativeRequests = 0
        var cancels = 0
        val media = ChatMediaDownloads(backgroundScope,{ true },{ nativeRequests++; event(0) },
            { cancels++ },{ _,_ -> byteArrayOf(42) })
        val a = backgroundScope.launch { media.observe(ref).collect {} }
        val b = backgroundScope.launch { media.observe(ref).collect {} }
        runCurrent()
        assertEquals(1,nativeRequests)
        a.cancelAndJoin()
        assertEquals(0,cancels)
        b.cancelAndJoin()
        assertEquals(1,cancels)
    }
    @Test fun terminalUpdateIsCachedAndOversizeOrDeniedAvoidsNativeRequest() = runTest {
        var nativeRequests = 0
        var reads = 0
        val media = ChatMediaDownloads(backgroundScope,{ it.chatId != 12L },{ nativeRequests++; event(0) },
            { error("Completed transfer should not cancel") },{ _,_ -> reads++; byteArrayOf(42) })
        val finished = async { media.observe(ref).first { it is ChatMediaTransfer.Cached } }
        runCurrent()
        media.update(event(100,true))
        assertContentEquals(byteArrayOf(42),(finished.await() as ChatMediaTransfer.Cached).imageBytes)
        assertIs<ChatMediaTransfer.Cached>(media.observe(ref).first { it is ChatMediaTransfer.Cached })
        assertEquals(1,nativeRequests)
        assertEquals(1,reads)
        assertEquals(ChatMediaTransfer.Unavailable,media.observe(ref.copy(chatId = 12)).first())
        assertEquals(ChatMediaTransfer.TooLarge,media.observe(ref.copy(sizeBytes = 9_000_000)).first())
        assertEquals(1,nativeRequests)
    }
    @Test fun revokingOneMessageKeepsOtherAuthorizedObserverOfSameFileAlive() = runTest {
        var requests = 0
        var cancels = 0
        var reads = 0
        val redacted = ref.copy(messageId = 100)
        val surviving = ref.copy(messageId = 200)
        val permitted = mutableSetOf(redacted,surviving)
        val media = ChatMediaDownloads(backgroundScope,{ it in permitted },{ requests++; event(0) },
            { cancels++ },{ source,_ ->
                assertEquals(surviving, source)
                reads++
                byteArrayOf(42)
            })
        val a = async { media.observe(redacted).first { it == ChatMediaTransfer.Unavailable } }
        val b = async { media.observe(surviving).first { it is ChatMediaTransfer.Cached } }
        runCurrent()
        assertEquals(1,requests)
        permitted.remove(redacted)
        media.invalidate { it == redacted }
        assertEquals(ChatMediaTransfer.Unavailable,a.await())
        assertEquals(0,cancels)
        media.update(event(100,true))
        assertIs<ChatMediaTransfer.Cached>(b.await())
        assertEquals(1,reads)
        assertEquals(0,cancels)
        assertEquals(1,requests)
    }
    @Test fun previewLimitCannotPoisonLargerPhotoAndRequestsNeverOwnNativeFileTogether() = runTest {
        var owner = false
        val requests = mutableListOf<ChatMediaKind>()
        val media = ChatMediaDownloads(backgroundScope,{ true }, { source ->
            check(!owner); owner = true
            requests += source.kind
            event(0)
        }, { owner = false }, { _, _ ->
            owner = false; byteArrayOf(42)
        })
        val preview = async { media.observe(ref.copy(kind = ChatMediaKind.Thumbnail,sizeBytes = null))
            .first { it == ChatMediaTransfer.TooLarge } }
        val viewer = async { media.observe(ref.copy(sizeBytes = null)).first { it is ChatMediaTransfer.Cached } }
        runCurrent()
        assertEquals(listOf(ChatMediaKind.Thumbnail), requests)
        media.update(ChatMediaFile(77,3_000_000,2_097_153,true,false,"fixture-only"))
        assertEquals(ChatMediaTransfer.TooLarge,preview.await())
        runCurrent()
        assertEquals(listOf(ChatMediaKind.Thumbnail,ChatMediaKind.Photo), requests)
        media.update(ChatMediaFile(77,3_000_000,3_000_000,false,true,"fixture-only"))
        assertIs<ChatMediaTransfer.Cached>(viewer.await())
    }
    @Test fun inactiveIncompleteFileFailsRetriesAndDoesNotWaitForTimeout() = runTest {
        var requests = 0
        val media = ChatMediaDownloads(backgroundScope, { true }, { ref ->
            requests++
            ChatMediaFile(ref.fileId, 100, 0, active = false, complete = false, privatePath = "fixture")
        }, { }, { _, _ -> error("Must not read inactive file") },
            maxRetries = 2,
            retryBaseDelayMs = 10,
            jitter = { 0L },
            downloadTimeoutMs = 10_000,
        )
        val result = media.observe(ref).first { it == ChatMediaTransfer.Failed }
        assertEquals(ChatMediaTransfer.Failed, result)
        assertEquals(3, requests)
    }

    @Test fun transientFloodWaitHonoursRetryAfterAndSucceeds() = runTest {
        var attempts = 0
        val media = ChatMediaDownloads(backgroundScope, { true }, { ref ->
            attempts++
            if (attempts == 1) throw io.xbot.tdlib.client.TdException(io.xbot.tdlib.api.Error(400, "FLOOD_WAIT_2"))
            ChatMediaFile(ref.fileId, 100, 100, active = false, complete = true, privatePath = "fixture")
        }, { }, { _, _ -> byteArrayOf(7) },
            maxRetries = 1,
            retryBaseDelayMs = 5,
            jitter = { 0L },
        )
        val result = media.observe(ref).first { it is ChatMediaTransfer.Cached }
        assertTrue(result is ChatMediaTransfer.Cached)
        assertEquals(2, attempts)
        assertTrue(currentTime >= 2_000L, "FLOOD_WAIT_2 should wait at least 2000ms, was $currentTime")
    }

    @Test fun interactiveObserverPromotesPrefetchedEntryAheadOfEarlierPrefetch() = runTest {
        val order = mutableListOf<Int>()
        val media = ChatMediaDownloads(backgroundScope, { true }, { ref ->
            order += ref.fileId
            ChatMediaFile(ref.fileId, 100, 0, active = true, complete = false, privatePath = "fixture")
        }, { }, { _, _ -> byteArrayOf(1) },
            fastConcurrency = 1,
            bulkConcurrency = 1,
        )
        val blocker = ChatMediaRef(1, 10, ChatMediaKind.Thumbnail, 100, canDownload = true)
        val prefetchedFirst = ChatMediaRef(1, 12, ChatMediaKind.Avatar, 100, canDownload = true)
        val prefetchedSecond = ChatMediaRef(1, 11, ChatMediaKind.Avatar, 100, canDownload = true)
        val blockerJob = backgroundScope.launch { media.observe(blocker).collect {} }
        runCurrent()
        assertEquals(listOf(10), order)

        val prefetchJob = backgroundScope.launch { media.prefetch(listOf(prefetchedFirst, prefetchedSecond)) }
        runCurrent()
        prefetchJob.join()
        assertEquals(listOf(10), order, "Both prefetches must queue behind the saturated fast lane")

        // Interactive observer joins the second prefetch entry; without promotion FIFO would start file 12 first.
        val interactiveJob = backgroundScope.launch { media.observe(prefetchedSecond).collect {} }
        runCurrent()
        media.update(ChatMediaFile(10, 100, 100, active = false, complete = true, privatePath = "p10"))
        runCurrent()
        assertEquals(listOf(10, 11), order, "Promoted interactive entry must start before the earlier prefetch")

        media.update(ChatMediaFile(11, 100, 100, active = false, complete = true, privatePath = "p11"))
        runCurrent()
        assertEquals(listOf(10, 11, 12), order)
        blockerJob.cancel()
        interactiveJob.cancel()
    }

    @Test fun completedPrefetchDoesNotLeakJobSlot() = runTest {
        val requested = mutableListOf<Int>()
        val media = ChatMediaDownloads(backgroundScope, { true }, { ref ->
            requested += ref.fileId
            ChatMediaFile(ref.fileId, 10, 10, active = false, complete = true, privatePath = "fixture")
        }, { }, { _, _ -> byteArrayOf(1) })
        val first = ChatMediaRef(1, 41, ChatMediaKind.Avatar, 10, canDownload = true)
        val second = ChatMediaRef(1, 42, ChatMediaKind.Avatar, 10, canDownload = true)
        media.prefetch(listOf(first), maxItems = 1)
        runCurrent()
        assertEquals(listOf(41), requested)
        media.prefetch(listOf(second), maxItems = 1)
        runCurrent()
        assertEquals(listOf(41, 42), requested, "Finished prefetch must free its slot")
    }

    @Test fun clearMemoryCacheForcesFreshNativeRequest() = runTest {
        var nativeRequests = 0
        var reads = 0
        val media = ChatMediaDownloads(backgroundScope, { true }, { nativeRequests++; event(0) },
            { }, { _, _ -> reads++; byteArrayOf(42) })
        val finished = async { media.observe(ref).first { it is ChatMediaTransfer.Cached } }
        runCurrent()
        media.update(event(100, true))
        assertContentEquals(byteArrayOf(42), (finished.await() as ChatMediaTransfer.Cached).imageBytes)
        assertEquals(1, nativeRequests)
        media.clearMemoryCache()
        val again = async { media.observe(ref).first { it is ChatMediaTransfer.Cached } }
        runCurrent()
        assertEquals(2, nativeRequests)
        media.update(event(100, true))
        assertIs<ChatMediaTransfer.Cached>(again.await())
        assertEquals(2, reads)
    }

    @Test fun protectionRevokesAVisibleTransferAndSuppressesFutureRequest() = runTest {
        var permitted = true
        var cancels = 0
        val media = ChatMediaDownloads(backgroundScope,{ permitted },{ event(0) },
            { cancels++ },{ _,_ -> error("Protected media must not be opened") })
        val observed = async { media.observe(ref).first { it == ChatMediaTransfer.Unavailable } }
        runCurrent()
        permitted = false
        media.disallow(22)
        assertEquals(ChatMediaTransfer.Unavailable, observed.await())
        assertEquals(1,cancels)
        assertEquals(ChatMediaTransfer.Unavailable,media.observe(ref).first())
    }
}
