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
