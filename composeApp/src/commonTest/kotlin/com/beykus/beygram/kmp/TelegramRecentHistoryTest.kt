package com.beykus.beygram.kmp

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TelegramRecentHistoryTest {
    private val id = TelegramMusicIdentity(99,1,1)
    private fun origin(message: Long) = TelegramMusicOrigin(id.owner,42,message)
    private fun track(message: Long = 1, duration: Long = 4_000L, allowed: () -> Boolean = { true }) =
        TelegramMusicTrack(origin(message),27,"Synthetic fixture","Fixture",duration,allowed,{ MusicMedia.Local("synthetic.wav") })

    @Test fun thresholdCountsObservedSoundNotPositionAndAllowsOneListenPerOccurrence() {
        val track = track()
        val tracker = TelegramRecentListenTracker()
        assertNull(tracker.observe(null,0))
        fun sample(position: Long, playing: Boolean = true, seek: Long = 0, occurrence: Long = 1, seeking: Boolean = false) =
            TelegramRecentSample(track,occurrence,seek,position,4_000L,playing,seeking)
        assertEquals(2_000L,telegramRecentThreshold(4_000L))
        assertEquals(30_000L,telegramRecentThreshold(180_000L))
        assertEquals(30_000L,telegramRecentThreshold(0L))
        assertNull(tracker.observe(sample(0),0))
        assertNull(tracker.observe(sample(1000),1000))
        assertNull(tracker.observe(sample(3000,seek=1),1001)) // instant forward seek cannot count
        assertNull(tracker.observe(sample(3000,false,seek=1),1002))
        assertNull(tracker.observe(sample(3000,false,seek=1),100_000)) // sleeping while paused
        assertNull(tracker.observe(sample(3000,seek=1),100_001))
        assertSame(track,tracker.observe(sample(4000,seek=1),101_001))
        assertNull(tracker.observe(sample(4000,seek=1),102_001))
        assertNull(tracker.observe(sample(0,occurrence=2),102_002))
        assertSame(track,tracker.observe(sample(3000,occurrence=2),110_000)) // capped at 2s
        assertNull(tracker.observe(sample(3000,occurrence=2),111_000))
    }

    @Test fun lateObserverDoesNotRetroactivelyRecordAlreadyPlayingTrack() {
        val track = track()
        val tracker = TelegramRecentListenTracker()
        fun sample(generation: Long, position: Long) =
            TelegramRecentSample(track,generation,0,position,4_000L,true,false)
        assertNull(tracker.observe(sample(1,1000),0))
        assertNull(tracker.observe(sample(1,4000),3000))
        assertNull(tracker.observe(sample(2,0),3001))
        assertSame(track,tracker.observe(sample(2,3000),6001))
    }

    @Test fun authorizationLossAndNewTrackResetPartialListen() {
        var allowed = true
        val old = track(allowed={ allowed })
        val next = track(2)
        val tracker = TelegramRecentListenTracker()
        assertNull(tracker.observe(null,0))
        fun sample(track: TelegramMusicTrack, generation: Long, position: Long) =
            TelegramRecentSample(track,generation,0,position,4_000L,true,false)
        assertNull(tracker.observe(sample(old,1,0),0))
        assertNull(tracker.observe(sample(old,1,1000),1000))
        allowed = false
        assertNull(tracker.observe(sample(old,1,4000),4000))
        assertNull(tracker.observe(sample(next,2,0),4001))
        assertNull(tracker.observe(sample(next,2,1000),5001))
        assertSame(next,tracker.observe(sample(next,2,2000),6001))
    }

    @Test fun actualMusicSessionExposesOnlyPreparedNativeClockAndFencesSeek() = runTest {
        var position = 0L
        var playing = false
        var loads = 0
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = false
            override val supportsSeek = true
            override suspend fun load(media: MusicMedia) { loads++; position = 0L; playing = false }
            override fun resume() { playing = true }
            override fun pause() { playing = false }
            override fun clear() { playing = false; position = 0L }
            override suspend fun seekTo(positionMs: Long): Boolean { position = positionMs; return true }
            override fun snapshot() = DeckState(position,4_000L,playing)
        }
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        val track = track()
        assertTrue(session.restoreTelegramQueuePaused(listOf(track.queueTrack()),0,2000L,false,
            com.beykus.beygram.kmp.music.PlaybackRepeatMode.Off))
        assertNull(session.telegramRecentSample()) // dormant metadata is not audible
        assertEquals(0,loads)
        session.toggle()
        runCurrent()
        val first = assertNotNull(session.telegramRecentSample())
        assertTrue(first.playing)
        assertEquals(2000L,first.positionMs)
        val tracker = TelegramRecentListenTracker()
        assertNull(tracker.observe(null,0))
        assertNull(tracker.observe(first,0))
        position = 2500L; session.tick()
        assertNull(tracker.observe(session.telegramRecentSample(),500))
        session.seekTo(500L)
        runCurrent()
        val sought = assertNotNull(session.telegramRecentSample())
        assertNotEquals(first.seekRevision,sought.seekRevision)
        assertNull(tracker.observe(sought,501))
        session.toggle() // pause
        assertFalse(assertNotNull(session.telegramRecentSample()).playing)
        assertNull(tracker.observe(session.telegramRecentSample(),1000))
        session.toggle()
        assertNull(tracker.observe(session.telegramRecentSample(),100_000))
        position = 2000L; session.tick()
        assertSame(track,tracker.observe(session.telegramRecentSample(),101_500))
        session.stop()
        assertNull(session.telegramRecentSample())
    }

    private class Storage : TelegramRecentStorage {
        val values = mutableMapOf<Long,String>()
        val journals = mutableMapOf<Long,String>()
        var writes = 0
        override suspend fun read(owner: Long) = values[owner]
        override suspend fun write(owner: Long,value: String) { writes++; values[owner] = value }
        override suspend fun clear(owner: Long) { values.remove(owner) }
        override suspend fun readJournal(owner: Long) = journals[owner]
        override suspend fun writeJournal(owner: Long,value: String) { journals[owner] = value }
        override suspend fun clearJournal(owner: Long) { journals.remove(owner) }
    }

    @Test fun durableOriginsNewestFirstDeduplicateAndCapWithoutMetadataOrCrossOwner() = runTest {
        val storage = Storage()
        val store = TelegramRecentStore(storage)
        for (i in 1..201) assertTrue(store.record(origin(i.toLong()),i.toLong()) { true })
        var entries = assertIs<TelegramRecentRead.Ready>(store.load(99) { true }).entries
        assertEquals(200,entries.size)
        assertEquals(origin(201),entries.first().origin)
        assertEquals(origin(2),entries.last().origin)
        assertTrue(store.record(origin(3),202) { true })
        entries = assertIs<TelegramRecentRead.Ready>(store.load(99) { true }).entries
        assertEquals(origin(3),entries.first().origin)
        assertEquals(200,entries.size)
        assertEquals(entries.map { it.origin }.distinct(),entries.map { it.origin })
        assertFalse(storage.values.getValue(99L).contains("Synthetic"))
        assertFalse(storage.values.getValue(99L).contains("file"))
        assertTrue(assertIs<TelegramRecentRead.Ready>(store.load(100) { true }).entries.isEmpty())
        assertTrue(store.removeDenied(TelegramMusicDenial(id,42,3)) { true })
        assertFalse(assertIs<TelegramRecentRead.Ready>(store.load(99) { true }).entries.any { it.origin == origin(3) })
        assertEquals(TelegramRecentRead.Unavailable,store.load(99) { false })
        val before = storage.writes
        assertFalse(store.record(origin(1),203) { false })
        assertEquals(before,storage.writes)
    }

    @Test fun retiredGrantDuringAtomicWriteRestoresPreviousOwnerRecord() = runTest {
        val values = mutableMapOf<Long,String>()
        var allowed = true
        var retireOnWrite = false
        val journals = mutableMapOf<Long,String>()
        val storage = object : TelegramRecentStorage {
            override suspend fun read(owner: Long) = values[owner]
            override suspend fun write(owner: Long,value: String) {
                values[owner] = value
                if (retireOnWrite) { retireOnWrite = false; allowed = false }
            }
            override suspend fun clear(owner: Long) { values.remove(owner) }
            override suspend fun readJournal(owner: Long) = journals[owner]
            override suspend fun writeJournal(owner: Long,value: String) { journals[owner] = value }
            override suspend fun clearJournal(owner: Long) { journals.remove(owner) }
        }
        val store = TelegramRecentStore(storage)
        assertTrue(store.record(origin(1),100) { allowed })
        retireOnWrite = true
        assertFalse(store.record(origin(2),200) { allowed })
        assertEquals(listOf(TelegramRecentEntry(origin(1),100L)),
            assertIs<TelegramRecentRead.Ready>(store.load(99) { true }).entries)
    }

    @Test fun failedRollbackLeavesDurableMarkerAndReopenFailsClosedUntilRecovered() = runTest {
        val values = mutableMapOf<Long,String>()
        val journals = mutableMapOf<Long,String>()
        var allowed = true
        var retireOnWrite = false
        var failRecovery = false
        fun storage() = object : TelegramRecentStorage {
            override suspend fun read(owner: Long) = values[owner]
            override suspend fun write(owner: Long,value: String) {
                if (failRecovery) error("Injected rollback failure")
                values[owner] = value
                if (retireOnWrite) { retireOnWrite = false; allowed = false; failRecovery = true }
            }
            override suspend fun clear(owner: Long) { values.remove(owner) }
            override suspend fun readJournal(owner: Long) = journals[owner]
            override suspend fun writeJournal(owner: Long,value: String) { journals[owner] = value }
            override suspend fun clearJournal(owner: Long) { journals.remove(owner) }
        }
        val original = TelegramRecentStore(storage())
        assertTrue(original.record(origin(1),100) { allowed })
        retireOnWrite = true
        assertFalse(original.record(origin(2),200) { allowed })
        assertTrue(values.getValue(99L).contains("\"message\":2"))
        assertTrue(journals.containsKey(99L))
        val reopened = TelegramRecentStore(storage())
        assertEquals(TelegramRecentRead.Unavailable,reopened.load(99) { true })
        assertFalse(reopened.record(origin(3),300) { true })
        assertTrue(journals.containsKey(99L))
        failRecovery = false
        assertEquals(listOf(TelegramRecentEntry(origin(1),100L)),
            assertIs<TelegramRecentRead.Ready>(reopened.load(99) { true }).entries)
        assertFalse(journals.containsKey(99L))
    }

    @Test fun overlappingRemountedInstancesSerializeRollbackBeforeNewerCommit() = runTest {
        val values = mutableMapOf<Long,String>()
        val journals = mutableMapOf<Long,String>()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var hold = false
        var failOnce = false
        var allowed = true
        var secondWrites = 0
        fun storage(second: Boolean = false) = object : TelegramRecentStorage {
            override suspend fun read(owner: Long) = values[owner]
            override suspend fun write(owner: Long,value: String) {
                if (second) secondWrites++
                if (failOnce) { failOnce = false; error("First rollback fails") }
                values[owner] = value
                if (hold) {
                    hold = false
                    entered.complete(Unit)
                    release.await()
                    allowed = false
                    failOnce = true
                }
            }
            override suspend fun clear(owner: Long) { values.remove(owner) }
            override suspend fun readJournal(owner: Long) = journals[owner]
            override suspend fun writeJournal(owner: Long,value: String) { journals[owner] = value }
            override suspend fun clearJournal(owner: Long) { journals.remove(owner) }
        }
        val first = TelegramRecentStore(storage())
        val remounted = TelegramRecentStore(storage(true))
        assertTrue(first.record(origin(1),100) { allowed })
        hold = true
        val oldWrite = async { first.record(origin(2),200) { allowed } }
        entered.await()
        val newWrite = async { remounted.record(origin(3),300) { true } }
        runCurrent()
        assertFalse(newWrite.isCompleted)
        assertEquals(0,secondWrites)
        release.complete(Unit)
        assertFalse(oldWrite.await())
        assertTrue(newWrite.await())
        assertEquals(listOf(TelegramRecentEntry(origin(3),300L),TelegramRecentEntry(origin(1),100L)),
            assertIs<TelegramRecentRead.Ready>(remounted.load(99) { true }).entries)
        assertTrue(journals.isEmpty())
    }

    @Test fun invalidForeignOrMalformedRecordsAreNeverOverwrittenAsEmpty() = runTest {
        val storage = Storage()
        val store = TelegramRecentStore(storage)
        storage.values[99] = """{"version":1,"owner":100,"recent":[]}"""
        assertEquals(TelegramRecentRead.Unavailable,store.load(99) { true })
        assertFalse(store.record(origin(1),100) { true })
        storage.values[99] = """{"version":1,"owner":99,"recent":[{"chat":42,"message":1,"played_at":0}]}"""
        assertEquals(TelegramRecentRead.Unavailable,store.load(99) { true })
        assertFalse(store.record(origin(1),100) { true })
        assertEquals(0,storage.writes)
    }
}
