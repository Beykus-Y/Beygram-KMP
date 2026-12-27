package com.beykus.beygram.kmp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteArtworkCacheTest {
    @Test fun byteBoundedLruEvictsByBytesAndKeepsRecentlyUsed() {
        val lru = ByteBoundedLru<String>(maxBytes = 100L) { it.length.toLong() }
        lru.put("a", "x".repeat(40))
        lru.put("b", "y".repeat(40))
        assertEquals(80L, lru.sizeBytes)
        // Touch "a" so "b" becomes the least-recently-used entry.
        assertEquals("x".repeat(40), lru.get("a"))
        lru.put("c", "z".repeat(40))
        assertEquals(80L, lru.sizeBytes)
        assertEquals(2, lru.size)
        assertNull(lru.get("b"))
        assertEquals("x".repeat(40), lru.get("a"))
        assertEquals("z".repeat(40), lru.get("c"))
    }

    @Test fun byteBoundedLruIgnoresOversizeEntriesAndReplacesExistingKeys() {
        val lru = ByteBoundedLru<String>(maxBytes = 100L) { it.length.toLong() }
        lru.put("huge", "h".repeat(101))
        assertEquals(0, lru.size)
        assertEquals(0L, lru.sizeBytes)
        lru.put("a", "1".repeat(60))
        lru.put("a", "2".repeat(30))
        assertEquals(30L, lru.sizeBytes)
        assertEquals("2".repeat(30), lru.get("a"))
    }

    @Test fun lruReplacementAndClearPreserveWeightAndAccessOrder() {
        val lru = ByteBoundedLru<Int>(maxBytes = 10L) { it.toLong() }
        lru.put("zero", -1)
        lru.put("zero", 0)
        assertEquals(0L, lru.sizeBytes)
        lru.put("a", 5)
        lru.put("b", 5)
        assertEquals(5, lru.get("a"))
        lru.put("c", 5)
        assertNull(lru.get("b"))
        assertEquals(5, lru.get("a"))
        assertEquals(5, lru.get("c"))
        assertEquals(10L, lru.sizeBytes)
        lru.put("a", 11)
        assertNull(lru.get("a"))
        assertEquals(5L, lru.sizeBytes)
        lru.clear()
        assertEquals(0L, lru.sizeBytes)
        assertEquals(0, lru.size)
    }

    @Test fun cancelledCoverOwnerTransfersLoadToVisibleWaiterWithoutNegativeCache(): Unit = runTest {
        val cache = ArtworkLoadCache<String>(100L) { it.length.toLong() }
        val url = "https://fixture.invalid/cover.png"
        val ownerEntered = CompletableDeferred<Unit>()
        var ownerCalls = 0
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.load(url) {
                ownerCalls++
                ownerEntered.complete(Unit)
                awaitCancellation()
            }
        }
        ownerEntered.await()
        val retryGate = CompletableDeferred<Unit>()
        var retryCalls = 0
        suspend fun retryLoader(): String {
            retryCalls++
            retryGate.await()
            return "decoded synthetic picture"
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { cache.load(url, ::retryLoader) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { cache.load(url, ::retryLoader) }
        owner.cancelAndJoin()
        retryGate.complete(Unit)
        assertEquals("decoded synthetic picture", first.await())
        assertEquals("decoded synthetic picture", second.await())
        assertEquals(1, ownerCalls)
        assertEquals(1, retryCalls)
        assertEquals("decoded synthetic picture", cache.load(url) { error("Positive cache lost result") })
    }

    @Test fun actualFailedCoverRemainsNegativeCachedButCancelledOnlyLoadCanRetry(): Unit = runTest {
        val cache = ArtworkLoadCache<String>(100L) { it.length.toLong() }
        var attempts = 0
        assertNull(cache.load("https://fixture.invalid/missing.png") { attempts++; null })
        assertNull(cache.load("https://fixture.invalid/missing.png") { error("Negative cache retried immediately") })
        assertEquals(1, attempts)
        val entered = CompletableDeferred<Unit>()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.load("https://fixture.invalid/cancelled.png") {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        owner.cancelAndJoin()
        assertEquals("new request succeeded", cache.load("https://fixture.invalid/cancelled.png") { "new request succeeded" })
    }

    @Test fun artworkUrlValidationRejectsNonHttpsAndControlCharacters() {
        assertTrue(isValidArtworkUrl("https://i1.sndcdn.com/artwork-1.jpg"))
        assertFalse(isValidArtworkUrl("http://i1.sndcdn.com/artwork-1.jpg"))
        assertFalse(isValidArtworkUrl("https://example.com/a b.jpg"))
        assertFalse(isValidArtworkUrl("https://example.com/\n"))
        assertFalse(isValidArtworkUrl("https://"))
    }

    @Test fun redirectResolverRejectsHttpsToHttpDowngradeAndAllowsRelativeHttps() {
        assertNull(resolveArtworkRedirect("https://cdn.example/cover.jpg", "http://cdn.example/cover.jpg"))
        val relative = resolveArtworkRedirect("https://cdn.example/a/cover.jpg", "/b/cover.jpg")
        assertEquals("https://cdn.example/b/cover.jpg", relative)
        val absolute = resolveArtworkRedirect("https://cdn.example/a.jpg", "https://other.example/b.jpg")
        assertEquals("https://other.example/b.jpg", absolute)
        // Scheme-relative targets inherit https from the base URL and stay encrypted.
        assertEquals("https://evil.example/b.jpg", resolveArtworkRedirect("https://cdn.example/a.jpg", "//evil.example/b.jpg"))
        assertNull(resolveArtworkRedirect("https://cdn.example/a.jpg", "http://cdn.example/b.jpg"))
    }
}
