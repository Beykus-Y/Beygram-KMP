package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.CatalogVisibility
import com.beykus.beygram.kmp.music.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlin.test.*

class SoundCloudQueueParityTest {
    private class Deck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        var position = 4_000L
        var playing = false
        var loaded: MusicMedia? = null
        var gate: CompletableDeferred<Unit>? = null
        val writes = mutableListOf<String>()
        override suspend fun load(media: MusicMedia) {
            writes += "load"; gate?.await(); loaded = media; playing = false
        }
        override fun resume() { writes += "resume"; playing = true }
        override fun pause() { writes += "pause"; playing = false }
        override fun snapshot() = DeckState(position, 180_000L, playing)
        override fun clear() { writes += "clear"; loaded = null; playing = false }
        override suspend fun seekTo(positionMs: Long): Boolean { writes += "seek"; position = positionMs; return true }
    }

    private fun track(id: String, onResolve: () -> Unit = {}): QueueTrack = QueueTrack(
        key = "soundcloud:$id:fixture",
        title = "Fixture $id",
        artist = "Fixture artist",
        durationMs = 180_000,
        bgMixEligible = false,
        resolve = { onResolve(); MusicMedia.Stream("https://fixture.invalid/$id", false, trackId = id) },
        catalogProvider = Provider.SOUNDCLOUD,
        catalogVisibility = CatalogVisibility.PUBLIC,
        catalogTrackId = id,
    )

    private fun MusicSession.ids() = queue.map { it.catalogTrackId }
    private fun MusicSession.traversal() = order.map { queue[it].catalogTrackId }

    @Test fun nonFirstPausedSelectionMovesExistingAndInsertsNextWithoutRestart() = runTest {
        val deck = Deck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        var resolved = 0
        val a = track("1")
        val b = track("2")
        val c = track("3")
        val d = track("4") { resolved++ }
        session.playQueue(listOf(a,b,c), 1)
        advanceUntilIdle()
        assertEquals(1, session.orderPos)
        assertSame(b, session.currentTrack)
        session.toggle()
        assertFalse(deck.playing)
        val before = deck.writes.toList()
        val source = deck.loaded
        val state = session.status
        val old = assertNotNull(session.soundCloudNextIntent(a))
        assertTrue(session.queueSoundCloudNext(a, old))
        assertEquals(listOf("2","1","3"), session.ids())
        assertEquals(session.ids(), session.traversal())
        assertSame(b, session.currentTrack)
        assertFalse(session.queueSoundCloudNext(a, old), "Queue revision invalidates stale menu")
        assertTrue(session.queueSoundCloudNext(d, assertNotNull(session.soundCloudNextIntent(d))))
        assertEquals(listOf("2","4","1","3"), session.ids())
        assertEquals(session.ids(), session.traversal())
        assertSame(source, deck.loaded)
        assertEquals(4_000L, deck.position)
        assertEquals(state, session.status)
        assertEquals(before, deck.writes)
        assertEquals(0, resolved)
        assertEquals(0, session.orderPos)
        session.next()
        advanceUntilIdle()
        assertEquals("4", session.currentTrack?.catalogTrackId)
        assertEquals(1, resolved)
    }

    @Test fun playingShuffledQueueRetainsRemainingTraversalAndCurrentSource() = runTest {
        val deck = Deck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val tracks = listOf(track("1"), track("2"), track("3"), track("4"))
        session.toggleShuffle()
        session.playQueue(tracks, 2)
        advanceUntilIdle()
        val before = session.traversal()
        val source = deck.loaded
        val calls = deck.writes.toList()
        val candidate = tracks.first()
        assertTrue(session.queueSoundCloudNext(candidate, assertNotNull(session.soundCloudNextIntent(candidate))))
        val expected = before.filterNot { it == "1" }.toMutableList().apply { add(indexOf("3") + 1, "1") }
        assertEquals(expected, session.traversal())
        assertEquals(listOf("2","3","1","4"), session.ids())
        assertEquals("3", session.currentTrack?.catalogTrackId)
        assertTrue(deck.playing)
        assertSame(source, deck.loaded)
        assertEquals(4_000L, deck.position)
        assertEquals(calls, deck.writes)
        session.next()
        advanceUntilIdle()
        assertEquals("1", session.currentTrack?.catalogTrackId)
    }

    @Test fun ownerGenerationRevisionAndRealDeckStateAreRechecked() = runTest {
        val firstDeck = Deck()
        val secondDeck = Deck()
        val first = MusicSession(firstDeck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val second = MusicSession(secondDeck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val queue = listOf(track("1"),track("2"))
        val candidate = track("3")
        first.playQueue(queue); second.playQueue(queue)
        advanceUntilIdle()
        val original = assertNotNull(first.soundCloudNextIntent(candidate))
        assertFalse(second.queueSoundCloudNext(candidate, original))
        first.toggleShuffle()
        assertFalse(first.queueSoundCloudNext(candidate, original))
        val beforeReplacement = assertNotNull(first.soundCloudNextIntent(candidate))
        first.playQueue(queue)
        advanceUntilIdle()
        assertFalse(first.queueSoundCloudNext(candidate, beforeReplacement))
        val beforeExternalPause = assertNotNull(first.soundCloudNextIntent(candidate))
        firstDeck.playing = false // status has not yet been sampled from the actual backend
        val calls = firstDeck.writes.toList()
        assertFalse(first.queueSoundCloudNext(candidate, beforeExternalPause))
        assertEquals(calls, firstDeck.writes)
        assertEquals(listOf("1","2"), first.ids())
        first.stop()
        assertNull(first.soundCloudNextIntent(candidate))
        assertFalse(first.queueSoundCloudNext(candidate, beforeExternalPause))
    }

    @Test fun idleBusyPrivateUnknownOtherProviderAndUnsafeQueuesCannotBeEdited() = runTest {
        val deck = Deck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val a = track("1")
        val candidate = track("2")
        assertNull(session.soundCloudNextIntent(candidate))
        val gate = CompletableDeferred<Unit>()
        deck.gate = gate
        session.playQueue(listOf(a))
        assertTrue(session.busy)
        assertNull(session.soundCloudNextIntent(candidate))
        gate.complete(Unit); advanceUntilIdle()
        assertNotNull(session.soundCloudNextIntent(candidate))
        for (invalid in listOf(
            a, candidate.copy(catalogVisibility = CatalogVisibility.UNKNOWN),
            candidate.copy(catalogVisibility = CatalogVisibility.PRIVATE),
            candidate.copy(catalogProvider = Provider.YANDEX),
            candidate.copy(bgMixEligible = true),
            candidate.copy(resolve = null),
        )) assertNull(session.soundCloudNextIntent(invalid))
        for (invalidQueue in listOf(
            listOf(a.copy(catalogProvider = Provider.TELEGRAM)),
            listOf(a.copy(catalogProvider = Provider.YANDEX)),
            listOf(a.copy(catalogVisibility = CatalogVisibility.PRIVATE)),
            listOf(a.copy(catalogVisibility = CatalogVisibility.UNKNOWN)),
            listOf(a.copy(bgMixEligible = true)),
            listOf(a, a.copy(key = "duplicate")),
        )) {
            session.playQueue(invalidQueue)
            advanceUntilIdle()
            assertNull(session.soundCloudNextIntent(candidate))
        }
    }
}
