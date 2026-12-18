package com.beykus.beygram.kmp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StreamDropReconnectTest {

    private class DroppingFakeDeck : MusicDeck {
        override val supportsCatalogStreams: Boolean = true
        override val supportsSeek: Boolean = true
        override val supportsVolume: Boolean = true

        var state: DeckState = DeckState(0, 0, false)
        var loadCount = 0
        val seekTargets = mutableListOf<Long>()
        var loadGate: CompletableDeferred<Unit>? = null

        override suspend fun load(media: MusicMedia) {
            loadCount++
            loadGate?.await()
            state = DeckState(0L, 180_000L, playing = false, starting = false)
        }

        override fun resume() {
            state = state.copy(playing = true, starting = false, earlyEof = false, endedNaturally = false)
        }

        override fun pause() {
            state = state.copy(playing = false, starting = false)
        }

        override suspend fun seekTo(positionMs: Long): Boolean {
            seekTargets += positionMs
            state = state.copy(positionMs = positionMs)
            return true
        }

        override fun snapshot(): DeckState = state

        override fun clear() {
            state = DeckState(0, 0, false)
        }
    }

    @Test
    fun earlyEofAt10sReconnectsInsteadOfSkippingToNextTrack() = runTest {
        val deck = DroppingFakeDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        var resolveCalls = 0
        val track1 = QueueTrack(
            key = "yandex:101:0",
            title = "First Track",
            artist = "Artist A",
            media = MusicMedia.Stream("https://cdn.example/track1-v1.mp3", hls = false, trackId = "101"),
            durationMs = 180_000L,
            resolve = {
                resolveCalls++
                MusicMedia.Stream("https://cdn.example/track1-v${resolveCalls + 1}.mp3", hls = false, trackId = "101")
            },
        )
        val track2 = QueueTrack(
            key = "yandex:102:1",
            title = "Second Track",
            artist = "Artist B",
            media = MusicMedia.Stream("https://cdn.example/track2.mp3", hls = false, trackId = "102"),
            durationMs = 200_000L,
        )

        session.playQueue(listOf(track1, track2), startIndex = 0)
        advanceUntilIdle()
        assertEquals("First Track", session.title)
        assertEquals(1, deck.loadCount)
        assertTrue(session.advancing)

        // Simulate stream dropping early at 10s out of 180s.
        deck.state = DeckState(
            positionMs = 10_000L,
            durationMs = 180_000L,
            playing = false,
            starting = false,
            endedNaturally = false,
            earlyEof = true,
            endReason = "early_eof",
        )
        session.tick()
        advanceUntilIdle()

        // Must stay on First Track, re-resolve fresh URL, seek back to 10_000ms, and resume!
        assertEquals("First Track", session.title, "Player must NOT skip to Second Track on early EOF")
        assertEquals(0, session.queueIndex)
        assertEquals(1, resolveCalls, "Must re-resolve stream URL on reconnect")
        assertEquals(2, deck.loadCount)
        assertEquals(listOf(10_000L), deck.seekTargets)
        assertTrue(session.status.playing)
        assertEquals("", session.error)
    }

    @Test
    fun exhaustingReconnectRetriesShowsErrorWithoutSkipping() = runTest {
        val deck = DroppingFakeDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val track1 = QueueTrack(
            key = "yandex:201:0",
            title = "Unstable Track",
            artist = "Artist A",
            media = MusicMedia.Stream("https://cdn.example/t1.mp3", hls = false, trackId = "201"),
            durationMs = 180_000L,
            resolve = { MusicMedia.Stream("https://cdn.example/t1-retry.mp3", hls = false, trackId = "201") },
        )
        val track2 = QueueTrack(
            key = "yandex:202:1",
            title = "Next Track",
            artist = "Artist B",
            media = MusicMedia.Stream("https://cdn.example/t2.mp3", hls = false, trackId = "202"),
            durationMs = 180_000L,
        )

        session.playQueue(listOf(track1, track2), startIndex = 0)
        advanceUntilIdle()

        // Drop 3 times in a row at 10s: 2 reconnect attempts, then honest error & pause on track 1.
        repeat(MusicSession.MAX_RECONNECT_ATTEMPTS + 1) {
            deck.state = DeckState(10_000L, 180_000L, playing = false, earlyEof = true, endReason = "early_eof")
            session.tick()
            advanceUntilIdle()
        }

        assertEquals("Unstable Track", session.title, "Must NOT silently skip after retries are exhausted")
        assertEquals(0, session.queueIndex)
        assertFalse(session.advancing)
        assertTrue(session.error.contains("Поток прервался"), "Expected honest error, got: ${session.error}")
    }

    @Test
    fun rapidTrackSwitchSupersedesInFlightLoadViaPlaybackGeneration() = runTest {
        val deck = DroppingFakeDeck()
        val gate = CompletableDeferred<Unit>()
        deck.loadGate = gate
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))

        val t1 = QueueTrack("k1", "Track One", "A", MusicMedia.Demo, durationMs = 120_000L)
        val t2 = QueueTrack("k2", "Track Two", "B", MusicMedia.Demo, durationMs = 120_000L)

        session.playQueue(listOf(t1, t2), startIndex = 0)
        val gen1 = session.playbackGeneration
        assertEquals("Track One", session.title)
        assertTrue(session.busy)

        // Immediately switch to next track while Track One is still suspended in deck.load().
        deck.loadGate = null
        session.next()
        val gen2 = session.playbackGeneration
        assertTrue(gen2 > gen1)
        assertEquals("Track Two", session.title)

        // Release old gate; late completion from gen1 must be ignored.
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("Track Two", session.title)
        assertEquals(1, session.queueIndex)
        assertTrue(session.status.playing)
    }

    @Test
    fun naturalEofAdvancesToNextTrackExactlyOnce() = runTest {
        val deck = DroppingFakeDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        val t1 = QueueTrack("k1", "Track One", "A", MusicMedia.Demo, durationMs = 180_000L)
        val t2 = QueueTrack("k2", "Track Two", "B", MusicMedia.Demo, durationMs = 180_000L)
        val t3 = QueueTrack("k3", "Track Three", "C", MusicMedia.Demo, durationMs = 180_000L)

        session.playQueue(listOf(t1, t2, t3), startIndex = 0)
        advanceUntilIdle()

        deck.state = DeckState(180_000L, 180_000L, playing = false, endedNaturally = true, endReason = "natural_eof")
        session.tick()
        advanceUntilIdle()

        assertEquals("Track Two", session.title)
        assertEquals(1, session.queueIndex)
    }
}
