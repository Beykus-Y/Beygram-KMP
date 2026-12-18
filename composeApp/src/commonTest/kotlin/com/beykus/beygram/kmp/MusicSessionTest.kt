package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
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
        session.play("B","",MusicMedia.Demo)
        assertEquals(1,deck.loads); assertTrue(session.busy)
        cleanup.complete(Unit)
        testScheduler.runCurrent()
        session.play("B","",MusicMedia.Demo)
        assertEquals(2,deck.loads); assertEquals("B",session.title); assertEquals(1,deck.cleared)
    }
    @Test fun gatedLyricsNeverTreatsAuthenticationAsPublicEvidence() {
        val track=Track(TrackId(Provider.SOUNDCLOUD,"1"),"title","artist")
        assertNull(track.publicLyricsIdentity())
        assertNull(track.copy(visibility=CatalogVisibility.PRIVATE).publicLyricsIdentity())
        assertNotNull(track.copy(visibility=CatalogVisibility.PUBLIC).publicLyricsIdentity())
    }
}