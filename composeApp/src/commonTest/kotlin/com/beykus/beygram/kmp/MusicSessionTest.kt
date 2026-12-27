package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class MusicSessionTest {
    @Test fun cancelledLoadRetiresBeforeReplacementCanUseSameDeck() = runTest {
        val cleanup = CompletableDeferred<Unit>()
        val retiring = CompletableDeferred<Unit>()
        val deck = object : MusicDeck {
            var loads=0; var cleared=0
            override val supportsCatalogStreams = false
            override suspend fun load(media:MusicMedia) {
                if(++loads == 1) try { awaitCancellation() }
                finally { withContext(NonCancellable) { retiring.complete(Unit);cleanup.await() } }
            }
            override fun resume() {}
            override fun pause() {}
            override fun snapshot() = DeckState(0,1000,false)
            override fun clear() { cleared++ }
        }
        val session=MusicSession(deck,this)
        session.play("A","",MusicMedia.Demo)
        session.stop()
        retiring.await()
        // A play request while the previous load is still retiring is queued, not dropped.
        session.play("B","",MusicMedia.Demo)
        assertEquals(1,deck.loads); assertTrue(session.busy)
        cleanup.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(2,deck.loads); assertEquals("B",session.title); assertEquals(1,deck.cleared)
        session.play("B","",MusicMedia.Demo)
        testScheduler.runCurrent()
        assertEquals(3,deck.loads); assertEquals("B",session.title)
    }

    private class ControllableDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        var loads = 0
        var playing = false
        var position = 0L
        var duration = 180_000L
        var endedNaturally = false
        var earlyEof = false
        var failSnapshot = false
        var loadGate: CompletableDeferred<Unit>? = null
        override suspend fun load(media: MusicMedia) {
            loads++
            loadGate?.await()
            playing = false
            position = 0L
            endedNaturally = false
            earlyEof = false
        }
        override fun resume() { playing = true; earlyEof = false; endedNaturally = false }
        override fun pause() { playing = false }
        override fun snapshot(): DeckState {
            if (failSnapshot) error("output disconnected")
            return DeckState(position, duration, playing, endedNaturally = endedNaturally, earlyEof = earlyEof)
        }
        override fun clear() { playing = false; position = 0L; endedNaturally = false; earlyEof = false }
    }

    @Test fun pauseDuringNativeStartupCancelsPendingPlayInsteadOfRestartingGate() = runTest {
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = false
            var starting = false
            var resumes = 0
            var pauses = 0
            override suspend fun load(media: MusicMedia) { starting = false }
            override fun resume() { resumes++; starting = true }
            override fun pause() { pauses++; starting = false }
            override fun snapshot() = DeckState(0, 12_000, false, starting = starting)
            override fun clear() { starting = false }
        }
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.play("Synthetic", "", MusicMedia.Demo)
        advanceUntilIdle()
        assertTrue(session.status.starting)
        assertEquals(1, deck.resumes)
        session.toggle()
        assertFalse(session.status.starting)
        assertFalse(session.advancing)
        assertEquals(1, deck.pauses)
        assertEquals(1, deck.resumes, "Pause must not re-arm the startup gate")
        session.toggle()
        assertTrue(session.status.starting)
        assertEquals(2, deck.resumes)
        session.stop()
    }

    @Test fun externalPauseDuringCallDoesNotReconnectAndExplicitPlayResumes() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        var resolves = 0
        val track = QueueTrack(
            key = "yandex:1:0", title = "Track", artist = "Artist",
            media = MusicMedia.Stream("https://cdn.example/1.mp3", false, trackId = "1"),
            durationMs = 180_000L,
            resolve = { resolves++; MusicMedia.Stream("https://cdn.example/2.mp3", false, trackId = "1") },
        )
        session.playQueue(listOf(track), 0)
        advanceUntilIdle()
        assertTrue(session.status.playing)
        deck.position = 30_000L
        session.tick()
        // Phone call / focus loss: deck stops without earlyEof or natural end.
        deck.playing = false
        session.tick()
        assertTrue(session.pausedExternally)
        assertFalse(session.advancing)
        assertEquals(1, deck.loads)
        assertEquals(0, resolves)
        assertEquals("Track", session.title)
        // Explicit user play resumes the same instance instead of reconnecting.
        session.toggle()
        assertFalse(session.pausedExternally)
        assertTrue(deck.playing)
        assertEquals(1, deck.loads)
        assertEquals(0, resolves)
    }

    @Test fun onExternalPauseFlagSuppressesAutoReconnect() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.playQueue(listOf(QueueTrack("k", "T", "A", MusicMedia.Demo, durationMs = 180_000L)), 0)
        advanceUntilIdle()
        deck.position = 30_000L
        session.onExternalPause()
        deck.playing = false
        session.tick()
        assertEquals(1, deck.loads)
        assertTrue(session.pausedExternally)
        assertFalse(session.advancing)
    }

    @Test fun naturalEndOfSingleTrackStopsWithoutReconnect() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.playQueue(listOf(QueueTrack("k", "T", "A", MusicMedia.Demo, durationMs = 180_000L)), 0)
        advanceUntilIdle()
        deck.position = 180_000L
        deck.playing = false
        deck.endedNaturally = true
        session.tick()
        advanceUntilIdle()
        assertEquals(1, deck.loads)
        assertEquals("", session.error)
        assertFalse(session.advancing)
        assertFalse(session.pausedExternally)
    }

    @Test fun previewOnlyStreamEndingAt30sDoesNotReconnect() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        var resolves = 0
        val stream = MusicMedia.Stream("https://cdn.example/preview.mp3", false, previewOnly = true)
        val track = QueueTrack(
            key = "yandex:2:0", title = "Preview", artist = "Artist", media = stream,
            durationMs = 180_000L, previewOnly = true,
            resolve = { resolves++; stream },
        )
        session.playQueue(listOf(track), 0)
        advanceUntilIdle()
        deck.position = 30_000L
        deck.duration = 30_000L
        deck.playing = false
        deck.earlyEof = true
        session.tick()
        advanceUntilIdle()
        assertEquals(1, deck.loads)
        assertEquals(0, resolves)
        assertEquals("", session.error)
        assertFalse(session.advancing)
    }

    @Test fun repeatedEofAtSamePositionStopsInsteadOfReconnectLoop() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        var resolves = 0
        val track = QueueTrack(
            key = "yandex:3:0", title = "Flaky", artist = "Artist",
            media = MusicMedia.Stream("https://cdn.example/a.mp3", false, trackId = "3"),
            durationMs = 180_000L,
            resolve = { resolves++; MusicMedia.Stream("https://cdn.example/b.mp3", false, trackId = "3") },
        )
        session.playQueue(listOf(track), 0)
        advanceUntilIdle()
        deck.position = 10_000L
        deck.playing = false
        deck.earlyEof = true
        session.tick()
        advanceUntilIdle()
        assertEquals(1, resolves)
        assertEquals(2, deck.loads)
        // Same EOF position after reconnect: do not loop, stop with an honest error.
        deck.position = 10_000L
        deck.playing = false
        deck.earlyEof = true
        session.tick()
        advanceUntilIdle()
        assertEquals(1, resolves)
        assertTrue(session.error.contains("Поток прервался"))
        assertFalse(session.advancing)
    }

    @Test fun hardwareOutputFailureDoesNotReconnect() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck, this, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.playQueue(listOf(QueueTrack("k", "T", "A", MusicMedia.Demo, durationMs = 180_000L)), 0)
        advanceUntilIdle()
        deck.failSnapshot = true
        session.tick()
        advanceUntilIdle()
        assertEquals(1, deck.loads)
        assertTrue(session.error.contains("Аудиоустройство недоступно"))
        assertFalse(session.advancing)
        assertTrue(session.queue.isNotEmpty())
    }

    @Test fun pauseForVoiceWhileBusyKeepsQueueAndDoesNotAutoplay() = runTest {
        val deck = ControllableDeck()
        val gate = CompletableDeferred<Unit>()
        deck.loadGate = gate
        val arbiter = ChatAudioArbiter()
        var noteInterruptions = 0
        arbiter.attach(Any()) { noteInterruptions++ }
        val session = MusicSession(deck, this, arbiter::beforeMusic, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.playQueue(
            listOf(QueueTrack("a", "Alpha", "A", MusicMedia.Demo), QueueTrack("b", "Beta", "B", MusicMedia.Demo)),
            0,
        )
        assertTrue(session.busy)
        session.pauseForVoice()
        // Queue/dock are preserved (the old code called stop() and wiped them).
        assertEquals(2, session.queue.size)
        assertEquals("Alpha", session.title)
        assertFalse(session.error.isNotEmpty())
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(deck.playing)
        assertEquals(0, noteInterruptions, "preparation must not stop the active note")
        assertEquals(1, deck.loads)
        assertEquals("Alpha", session.title)
        // Voice ends: music resumes the same track.
        session.resumeAfterVoice()
        advanceUntilIdle()
        assertTrue(deck.playing)
        assertEquals(1, noteInterruptions)
        assertEquals(1, deck.loads)
    }

    @Test fun voiceFinishesBeforePreparationDoesSoOriginalAutoplayCanResume() = runTest {
        val deck = ControllableDeck()
        val gate = CompletableDeferred<Unit>()
        deck.loadGate = gate
        val arbiter = ChatAudioArbiter()
        var beforeMusic = 0
        arbiter.attach(Any()) { beforeMusic++ }
        val session = MusicSession(deck, this, arbiter::beforeMusic, ioDispatcher = StandardTestDispatcher(testScheduler))
        session.play("fixture", "", MusicMedia.Demo)
        assertTrue(session.busy)
        session.pauseForVoice()
        session.resumeAfterVoice()
        assertFalse(deck.playing)
        assertEquals(0, beforeMusic)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(deck.playing)
        assertEquals(1, beforeMusic)
        assertEquals(1, deck.loads)
    }

    @Test fun earlyEofClassificationHandlesPreviewRepeatAndShortTracks() {
        assertFalse(isEarlyStreamEof(30_000L, 180_000L, previewOnly = true))
        assertFalse(isEarlyStreamEof(10_000L, 180_000L, lastEofPositionMs = 10_500L))
        assertTrue(isEarlyStreamEof(10_000L, 180_000L, lastEofPositionMs = 5_000L))
        assertTrue(isEarlyStreamEof(4_000L, 8_000L))
        assertFalse(isEarlyStreamEof(8_000L, 8_000L))
        assertFalse(isEarlyStreamEof(1_500L, 1_800L))
    }
    @Test fun toggleFailureRetiresPollingAndOutput() = runTest {
        val deck=object: MusicDeck {
            override val supportsCatalogStreams=false
            override suspend fun load(media:MusicMedia) {}
            override fun resume() {}
            override fun pause() { error("fixture output disconnected") }
            override fun snapshot()=DeckState(240,1000,true)
            override fun clear() {}
        }
        val s=MusicSession(deck,this)
        s.play("Fixture","",MusicMedia.Demo)
        assertTrue(s.advancing)
        s.toggle()
        assertFalse(s.advancing)
        assertTrue(s.error.isNotEmpty())
    }

    @Test fun gatedLyricsNeverTreatsAuthenticationAsPublicEvidence() {
        val track=Track(TrackId(Provider.SOUNDCLOUD,"1"),"title","artist")
        assertNull(track.publicLyricsIdentity())
        assertNull(track.copy(visibility=CatalogVisibility.PRIVATE).publicLyricsIdentity())
        assertNotNull(track.copy(visibility=CatalogVisibility.PUBLIC).publicLyricsIdentity())
    }
    @Test fun failedSoundCloudReconnectNeverReloadsStaleSignedMediaAndUserCanRetryFresh() = runTest {
        val deck = ControllableDeck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        val row = SoundCloudTrack("101",title="Fixture",artist="Fixture",durationMs=180_000L,playable=true)
        val stale = PlaybackStream("https://fixture.sndcdn.com/old.mp3",false,false)
        val ids = mutableListOf<String>()
        var succeeds = false
        val queue = buildSoundCloudQueue(listOf(row),"101",0,stale) { id ->
            ids += id
            if (succeeds) PlaybackStream("https://fixture.sndcdn.com/new.mp3",false,false) else null
        }
        session.playQueue(queue,0)
        advanceUntilIdle()
        assertTrue(deck.playing)
        assertEquals(1,deck.loads)
        assertTrue(ids.isEmpty())
        deck.position = 10_000L
        deck.playing = false
        deck.earlyEof = true
        session.tick()
        advanceUntilIdle()
        assertEquals(listOf("101"),ids)
        assertEquals(1,deck.loads,"Failed fresh resolution must not load expired media again")
        assertFalse(deck.playing)
        assertFalse(session.advancing)
        assertTrue(session.error.isNotBlank())
        assertEquals("101",session.currentTrack?.catalogTrackId)
        succeeds = true
        session.toggle()
        advanceUntilIdle()
        assertEquals(listOf("101","101"),ids)
        assertEquals(2,deck.loads)
        assertTrue(deck.playing)
        assertEquals("",session.error)
    }

    @Test fun freshFailurePreservesOtherProviderResolutionRulesAndSpecificSoundCloudError() = runTest {
        val stale = MusicMedia.Stream("https://fixture.sndcdn.com/old.mp3",false,trackId="1")
        val track = QueueTrack("soundcloud:1:0","Fixture","Fixture",media=stale,durationMs=180_000L,
            bgMixEligible=false,catalogProvider=Provider.SOUNDCLOUD,catalogTrackId="1",resolve={ null })
        assertNull(track.resolveMedia(forceFresh=true))
        assertSame(stale,track.resolveMedia())
        assertSame(stale,track.copy(catalogProvider=Provider.YANDEX).resolveMedia(forceFresh=true))
        val deck = ControllableDeck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        val exact = "SoundCloud ограничил частоту запросов. Попробуйте позже."
        session.playQueue(listOf(track.copy(resolve={ throw SoundCloudResolveFailure(exact) })))
        advanceUntilIdle()
        deck.position=8_000L
        deck.earlyEof=true
        deck.playing=false
        session.tick()
        advanceUntilIdle()
        assertEquals(1,deck.loads)
        assertEquals(exact,session.error)
        assertFalse(session.advancing)
    }

    @Test fun soundCloudResolverOwnerSurvivesPanelRemountWithoutSharingOtherSessions() = runTest {
        val transport = MusicTransport(io.ktor.client.engine.mock.MockEngine { error("No request expected") })
        try {
            val first = MusicSession(null,this)
            val second = MusicSession(null,this)
            assertSame(first.soundCloudClient(transport),first.soundCloudClient(transport))
            assertNotSame(first.soundCloudClient(transport),second.soundCloudClient(transport))
            assertFalse(transport.isClosed)
        } finally { transport.close() }
    }

}