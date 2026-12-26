package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class TelegramMusicSessionTest {
    private class Storage : TelegramMusicStorage {
        val records = mutableMapOf<Long,String>()
        override suspend fun read(owner: Long) = records[owner]
        override suspend fun write(owner: Long,value: String) { records[owner] = value }
        override suspend fun clear(owner: Long) { records.remove(owner) }
    }
    private class Deck : MusicDeck {
        override val supportsCatalogStreams = false
        override val supportsSeek = true
        var position = 0L
        var loads = 0
        var resumes = 0
        var playing = false
        override suspend fun load(media: MusicMedia) { loads++; position = 0L; playing = false }
        override fun resume() { resumes++; playing = true }
        override fun pause() { playing = false }
        override fun clear() { playing = false; position = 0L }
        override suspend fun seekTo(positionMs: Long): Boolean { position = positionMs; return true }
        override fun snapshot() = DeckState(position,12_000L,playing)
    }
    private class Gateway : TelegramMusicGateway {
        override val supported = true
        val ownerState = MutableStateFlow<Long?>(99)
        override val identity = ownerState.map { it?.let { TelegramMusicIdentity(it,0,1) } }
        override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
        override val connected = MutableStateFlow(true)
        override val authorityChanges = MutableSharedFlow<Unit>()
        override fun currentIdentity() = ownerState.value?.let { TelegramMusicIdentity(it,0,1) }
        override fun validClick(identity: TelegramMusicIdentity,ref: com.beykus.beygram.kmp.ui.UiMediaRef) = currentIdentity() == identity
        override fun connectedNow() = connected.value
        val lookups = mutableListOf<TelegramMusicOrigin>()
        val available = mutableSetOf<Long>(1,2,3)
        var prepares = 0
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup {
            lookups.add(origin)
            gate?.await()
            if (origin.owner != ownerState.value || identity != currentIdentity()) return TelegramMusicLookup.Unavailable
            if (origin.message !in available) return TelegramMusicLookup.Denied
            return TelegramMusicLookup.Found(TelegramMusicTrack(origin,1,"Synthetic title","Synthetic author",12_000,
                { origin.owner == ownerState.value && origin.message in available },
                { prepares++; MusicMedia.Local("synthetic-local-fixture.wav") }))
        }
    }
    private fun saved() = SavedTelegramMusicSession(99,
        (1L..3L).map { TelegramMusicOrigin(99,42,it) },1,500,true,PlaybackRepeatMode.One)

    @Test fun storeOnlyKeepsOriginsAndScopesByVerifiedOwner() = runTest {
        val disk = Storage()
        var now = 100_000L
        val store = TelegramMusicSessionStore(disk) { now }
        val record = saved()
        store.save(record)
        assertEquals(record,TelegramMusicSessionStore(disk) { now }.load(99))
        assertNull(store.load(101))
        assertEquals(setOf("version","owner","saved_at","index","position","shuffle","repeat","origins"),
            kotlinx.serialization.json.Json.parseToJsonElement(disk.records.getValue(99)).let {
                (it as kotlinx.serialization.json.JsonObject).keys
            })
        val raw = disk.records.getValue(99)
        disk.records[101] = raw
        assertNull(store.load(101))
        store.clear(101)
        assertEquals(record,store.load(99))
        now += MUSIC_RESUME_AGE_MS + 1
        assertNull(store.load(99))
        assertFalse(99L in disk.records,"Expired authorized record must be removed")
        now = 99_999
        disk.records[99] = raw
        assertNull(store.load(99))
        disk.records[99] = "{broken"
        assertNull(store.load(99))
        disk.records[99] = raw
        now = 100_000
        store.save(record.copy(origins=listOf(record.origins[0],record.origins[0])))
        assertEquals(record,store.load(99))
    }

    @Test fun freshSessionRestoresPausedWithoutPreparingAndExplicitPlaySeeksExactly() = runTest {
        val gateway = Gateway()
        gateway.available.remove(1L)
        val deck = Deck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        assertTrue(restoreTelegramMusic(saved(),session,gateway) { true })
        assertEquals(listOf(2L,3L),session.queue.map { it.telegramMusic?.origin?.message })
        assertEquals(0,session.queueIndex)
        assertEquals(500L,session.status.positionMs)
        assertEquals(PlaybackRepeatMode.One,session.repeatMode)
        assertTrue(session.shuffleEnabled)
        assertFalse(session.status.playing)
        session.tick()
        assertEquals(500L,session.status.positionMs)
        assertEquals(0,gateway.prepares)
        assertEquals(0,deck.loads)
        assertEquals(0,deck.resumes)
        assertEquals(500L,session.savedTelegramMusic(99)?.positionMs)
        session.toggle()
        advanceUntilIdle()
        assertEquals(1,gateway.prepares)
        assertEquals(1,deck.loads)
        assertEquals(1,deck.resumes)
        assertEquals(500L,deck.position)
        assertTrue(session.status.playing)
        gateway.ownerState.value = 101
        assertFalse(session.enforceTelegramMusicAuthority())
        assertFalse(deck.playing)
        assertTrue(session.title.isBlank())
        assertNull(session.savedTelegramMusic(101))
    }

    @Test fun authoritativeDenialClearsOnlyMatchingOwnerWhileTransientPreserves() = runTest {
        val disk = Storage()
        val store = TelegramMusicSessionStore(disk) { 100_000 }
        val record = saved()
        val other = record.copy(owner=100,origins=record.origins.map { it.copy(owner=100) })
        store.save(record)
        store.save(other)
        val gateway = Gateway()
        val deck = Deck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        gateway.connected.value = false
        assertFalse(restoreTelegramMusic(record,session,gateway,onDenied = { store.clearDenied(it) }) { true })
        assertEquals(record,store.load(99))
        gateway.connected.value = true
        gateway.available.remove(2L)
        assertFalse(restoreTelegramMusic(record,session,gateway,onDenied = { store.clearDenied(it) }) { true })
        assertNull(store.load(99))
        assertEquals(other,store.load(100))
        assertEquals(0,deck.loads)
    }
    @Test fun queuedPersistenceWriteCannotSaveReplacedSameOwnerQueue() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val disk = object : TelegramMusicStorage {
            val records = mutableMapOf<Long,String>()
            override suspend fun read(owner: Long) = records[owner]
            override suspend fun write(owner: Long,value: String) {
                if (owner == 100L) { started.complete(Unit); release.await() }
                records[owner] = value
            }
            override suspend fun clear(owner: Long) { records.remove(owner) }
        }
        val store = TelegramMusicSessionStore(disk) { 100_000 }
        val gateway = Gateway()
        val deck = Deck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        val first = saved()
        assertTrue(restoreTelegramMusic(first,session,gateway) { true })
        val stale = assertNotNull(session.savedTelegramMusic(99))
        val stamp = session.telegramPersistenceStamp()
        val other = stale.copy(owner=100,origins=stale.origins.map { it.copy(owner=100) })
        val blocker = launch { store.save(other) }
        started.await()
        val pending = launch { store.save(stale) { session.telegramPersistenceStamp() == stamp } }
        runCurrent()
        session.stop()
        val replacement = first.copy(origins=listOf(first.origins.last()),currentIndex=0,positionMs=2000)
        assertTrue(restoreTelegramMusic(replacement,session,gateway) { true })
        assertNotEquals(stamp,session.telegramPersistenceStamp())
        release.complete(Unit)
        blocker.join(); pending.join()
        assertNull(store.load(99),"An old queued write must not overwrite the replacement session")
        assertEquals(other,store.load(100))
        val next = assertNotNull(session.savedTelegramMusic(99))
        store.save(next)
        assertEquals(next,store.load(99))
        assertEquals(0,deck.loads)
    }

    @Test fun wrongOwnerOfflineMissingAndStaleRestorationNeverPrepare() = runTest {
        val gateway = Gateway()
        val deck = Deck()
        val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
        gateway.ownerState.value = 101
        assertFalse(restoreTelegramMusic(saved(),session,gateway) { true })
        assertTrue(gateway.lookups.isEmpty())
        gateway.ownerState.value = 99
        gateway.connected.value = false
        assertFalse(restoreTelegramMusic(saved(),session,gateway) { true })
        assertTrue(gateway.lookups.isEmpty())
        gateway.connected.value = true
        gateway.available.remove(2L)
        assertFalse(restoreTelegramMusic(saved(),session,gateway) { true })
        assertTrue(session.title.isEmpty())
        gateway.available.add(2)
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val pending = async { restoreTelegramMusic(saved(),session,gateway) { true } }
        runCurrent()
        gateway.ownerState.value = 101
        gate.complete(Unit)
        assertFalse(pending.await())
        assertEquals(0,gateway.prepares)
        assertEquals(0,deck.loads)
        assertTrue(session.title.isEmpty())
    }
}
