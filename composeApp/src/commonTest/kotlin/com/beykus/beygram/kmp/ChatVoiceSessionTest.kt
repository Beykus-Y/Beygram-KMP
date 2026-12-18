package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaRef
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatVoiceSessionTest {
    private val ref = ChatMediaRef(9,11,ChatMediaKind.Voice,4,canDownload=true,messageId=17)
    private val ui = UiMediaRef(9,11,UiMediaKind.Voice,4,0,0,true,17)
    private class Gateway : ChatMediaGateway {
        var permitted = true
        var checks = 0
        var marks = 0
        var transfers = 0
        val live = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(0,4))
        override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> { transfers++; return live }
        override fun voiceStillAllowed(ref: ChatMediaRef) = permitted
        override suspend fun validateVoice(ref: ChatMediaRef): Boolean { checks++; return permitted }
        override suspend fun reportVoiceStarted(ref: ChatMediaRef) { if (permitted) marks++ }
    }
    private class Player : ChatVoicePlayer {
        var position = 0L
        var playing = false
        var resumes = 0
        var onLoss: (() -> Unit)? = null
        override suspend fun load(bytes: ByteArray) = Unit
        override fun resume(): Boolean { playing = true; resumes++; return true }
        override fun pause() { playing = false }
        override fun snapshot() = VoiceSnapshot(position,5000,playing)
        override fun clear() { playing = false }
        override fun onForegroundLost(callback: (() -> Unit)?) { onLoss = callback }
    }
    @Test fun lossDuringDownloadNeedsFreshExplicitPlayAndCompetingMusicStopsVoice() = runTest {
        val player=Player()
        val remote=Gateway()
        val session=VoiceSession(player,backgroundScope,remote)
        val arbiter=ChatAudioArbiter()
        player.onForegroundLost(session::stop)
        arbiter.attach(session,session::stop)
        session.toggle(ui,ref) {}
        runCurrent()
        assertTrue(session.state.loading)
        player.onLoss!!.invoke()
        remote.live.value=ChatMediaTransfer.Cached(null,byteArrayOf(1))
        runCurrent()
        assertFalse(player.playing)
        var musicPaused = false
        session.toggle(ui,ref) { musicPaused = true }
        runCurrent()
        assertTrue(musicPaused)
        assertTrue(player.playing)
        var musicPlaying=false
        val music=MusicSession(object : MusicDeck {
            override val supportsCatalogStreams=false
            override suspend fun load(media: MusicMedia) = Unit
            override fun resume() { assertFalse(player.playing); musicPlaying=true }
            override fun pause() { musicPlaying=false }
            override fun clear() { musicPlaying=false }
            override fun snapshot()=DeckState(0,1000,musicPlaying)
        },backgroundScope,arbiter::beforeMusic)
        music.play("Fixture","Fixture",MusicMedia.Demo)
        runCurrent()
        assertFalse(player.playing)
        assertTrue(musicPlaying)
        assertNull(session.active)
        session.toggle(ui,ref,music::pauseForVoice)
        runCurrent()
        assertTrue(player.playing)
        assertFalse(musicPlaying)
        music.toggle() // The persistent music dock's Resume has the same ownership gate.
        assertFalse(player.playing)
        assertTrue(musicPlaying)
        assertEquals(2,player.resumes)
        assertNull(session.active)
    }
    @Test fun listenedRequiresAdvancingPositionAndResumeRevalidatesScopedGrant() = runTest {
        val player=Player()
        val remote=Gateway()
        remote.live.value=ChatMediaTransfer.Cached(null,byteArrayOf(1))
        val session=VoiceSession(player,backgroundScope,remote)
        session.toggle(ui,ref) {}
        runCurrent()
        assertEquals(0,remote.marks)
        player.position=100
        session.tick()
        runCurrent()
        assertEquals(1,remote.marks)
        session.toggle(ui,ref) {}
        assertFalse(player.playing)
        remote.permitted=false
        session.toggle(ui,ref) {}
        runCurrent()
        assertFalse(player.playing)
        assertTrue(session.state.error)
        assertEquals(2,remote.checks)
        assertEquals(1,player.resumes)
        assertEquals(1,remote.marks)
    }
    @Test fun aClosedTransferCannotKeepPlayingAFormerlyCachedNote() = runTest {
        val player=Player()
        val remote=object : ChatMediaGateway {
            override fun voiceStillAllowed(ref: ChatMediaRef) = true
            override suspend fun validateVoice(ref: ChatMediaRef) = true
            override fun transferMedia(ref: ChatMediaRef) = flowOf(ChatMediaTransfer.Cached(null,byteArrayOf(1)))
        }
        val session=VoiceSession(player,backgroundScope,remote)
        session.toggle(ui,ref) {}
        runCurrent()
        assertFalse(player.playing)
        assertTrue(session.state.error)
    }
}
