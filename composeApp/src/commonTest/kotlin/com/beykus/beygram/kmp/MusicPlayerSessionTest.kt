package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.BgMixEngine
import com.beykus.beygram.kmp.music.BgMixHandoverBlockReason
import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.TrackId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MusicPlayerSessionTest {
    private class FakeDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        override val supportsVolume = true
        var positionMs = 0L
        var durationMs = 1_000L
        var playing = false
        var finishOnTick = false
        var appliedVolume = 1f
        var seeks = mutableListOf<Long>()
        var loadedMedia = mutableListOf<MusicMedia>()
        override suspend fun load(media: MusicMedia) {
            loadedMedia += media
            positionMs = 0; playing = false; finishOnTick = false
        }
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot(): DeckState {
            if (playing) positionMs += 200
            if (finishOnTick && positionMs >= durationMs) {
                positionMs = durationMs; playing = false; finishOnTick = false
            }
            return DeckState(positionMs, durationMs, playing)
        }
        override fun clear() { playing = false; positionMs = 0 }
        override suspend fun seekTo(positionMs: Long): Boolean {
            seeks += positionMs
            this.positionMs = positionMs
            return true
        }
        override fun setVolume(volume: Float) { this.appliedVolume = volume }
        fun finishNow() { positionMs = durationMs; playing = false }
    }

    private fun track(key: String, title: String = key) = QueueTrack(
        key = key,
        title = title,
        artist = "Artist",
        media = MusicMedia.Demo,
        artworkUrl = "https://i1.sndcdn.com/artwork-$key.jpg",
        durationMs = 1_000L,
        bgMixEligible = true,
    )

    @Test fun queueSupportsNextPreviousSeekVolumeShuffleRepeatAndLike() = runTest {
        val deck = FakeDeck()
        val liked = mutableListOf<Pair<String, Boolean>>()
        val session = MusicSession(deck, this, onLikeChanged = { track, value -> liked += track.key to value })
        session.playQueue(listOf(track("a", "Alpha"), track("b", "Beta"), track("c", "Gamma")), startIndex = 0)
        testScheduler.runCurrent()
        assertEquals("Alpha", session.title)
        assertEquals("Artist", session.artist)
        assertEquals("https://i1.sndcdn.com/artwork-a.jpg", session.artworkUrl)
        assertTrue(session.hasNext)
        assertFalse(session.liked)
        session.toggleLike()
        assertTrue(session.liked)
        assertEquals("a" to true, liked.last())

        session.next()
        testScheduler.runCurrent()
        assertEquals("Beta", session.title)
        assertFalse(session.liked)
        session.next()
        testScheduler.runCurrent()
        assertEquals("Gamma", session.title)
        assertFalse(session.hasNext)
        session.previous()
        testScheduler.runCurrent()
        assertEquals("Beta", session.title)

        session.seekToFraction(0.5f)
        testScheduler.runCurrent()
        assertEquals(listOf(500L), deck.seeks)
        session.updateVolume(0.35f)
        assertEquals(0.35f, session.volume)
        assertEquals(0.35f, deck.appliedVolume)

        session.toggleShuffle()
        assertTrue(session.shuffleEnabled)
        assertEquals(session.queueIndex, session.order.first())
        assertEquals(setOf(0, 1, 2), session.order.toSet())
        session.toggleRepeat()
        assertEquals(PlaybackRepeatMode.All, session.repeatMode)
        session.toggleRepeat()
        assertEquals(PlaybackRepeatMode.One, session.repeatMode)
        session.toggleRepeat()
        assertEquals(PlaybackRepeatMode.Off, session.repeatMode)
    }

    @Test fun naturalEndAdvancesQueueAndHonoursRepeatModes() = runTest {
        val deck = FakeDeck()
        val session = MusicSession(deck, this)
        session.playQueue(listOf(track("a", "Alpha"), track("b", "Beta")), startIndex = 0)
        testScheduler.runCurrent()
        // Advance near the end and let the fake finish.
        deck.positionMs = 900
        deck.finishOnTick = true
        session.tick()
        testScheduler.runCurrent()
        // tick() auto-advances to the next queue item.
        assertEquals("Beta", session.title, "List: ${session.queue.map { it.title }}")
        assertTrue(deck.playing)

        // Repeat One replays the same track on natural end.
        session.toggleRepeat(); session.toggleRepeat() // Off -> All -> One
        assertEquals(PlaybackRepeatMode.One, session.repeatMode)
        deck.positionMs = 900
        deck.finishOnTick = true
        session.tick()
        testScheduler.runCurrent()
        assertEquals("Beta", session.title)
        assertTrue(deck.playing)

        // Repeat Off leaves the single/end track ended without inventing another track.
        session.toggleRepeat() // One -> Off
        session.stop()
        testScheduler.runCurrent()
        session.playQueue(listOf(track("a", "Alpha")), startIndex = 0)
        testScheduler.runCurrent()
        deck.positionMs = 900
        deck.finishOnTick = true
        session.tick()
        testScheduler.runCurrent()
        assertEquals("Alpha", session.title)
        assertFalse(deck.playing)
    }

    @Test fun bgMixPreparesEligibleLocalQueueAndReportsUnavailableWithoutEngine() = runTest {
        val deck = FakeDeck()
        val session = MusicSession(deck, this)
        session.playQueue(listOf(track("a", "Alpha"), track("b", "Beta")), startIndex = 0)
        testScheduler.runCurrent()
        session.tick()
        assertEquals(BgMixHandoverBlockReason.NativeUnavailable, session.bgMixBlockReason)
        assertFalse(session.bgMixActive)

        val prepared = mutableListOf<TrackId>()
        val enqueued = mutableListOf<TrackId>()
        val engineEvents = mutableListOf<String>()
        val engine = object : BgMixEngine {
            override suspend fun prepare(track: TrackId) { prepared += track }
            override suspend fun enqueue(track: TrackId) { enqueued += track }
            override fun transitionProgress(): Float? = null
            override suspend fun play() { engineEvents += "play" }
            override suspend fun pause() { engineEvents += "pause" }
            override suspend fun seekTo(positionMs: Long) { engineEvents += "seek:$positionMs" }
            override suspend fun close() {}
        }
        val bgDeck = FakeDeck()
        val bgSession = MusicSession(bgDeck, this, bgMixEngine = engine)
        assertTrue(bgSession.bgMixAvailable)
        bgSession.playQueue(listOf(track("a", "Alpha"), track("b", "Beta")), startIndex = 0)
        testScheduler.runCurrent()
        // Loading sets up playback; first tick while playing evaluates handover.
        bgSession.tick()
        testScheduler.runCurrent()
        // After prepare() the chip leaves the preparing state, becomes active and drives the engine.
        assertFalse(bgSession.bgMixPreparing)
        assertTrue(bgSession.bgMixActive)
        assertEquals(BgMixHandoverBlockReason.Ready, bgSession.bgMixBlockReason)
        assertEquals(listOf(TrackId(Provider.TELEGRAM, "a")), prepared)
        assertEquals(listOf(TrackId(Provider.TELEGRAM, "b")), enqueued)
        assertTrue("play" in engineEvents)
        bgSession.enableBgMix(false)
        assertEquals(BgMixHandoverBlockReason.Disabled, bgSession.bgMixBlockReason)
        assertFalse(bgSession.bgMixActive)
    }
}
