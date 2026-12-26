package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.videonotes.VideoNotePlaybackCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import java.util.Base64
import kotlin.test.*

private fun voiceFixture(): ByteArray = ChatVoiceNativeTest::class.java.getResourceAsStream("/chat-voice.ogg.b64")!!
    .use { Base64.getMimeDecoder().decode(it.readBytes()) }

@OptIn(ExperimentalTestApi::class)
class ChatVoiceNativeTest {
    @Test fun routeLifetimeCancelsPendingOwnersOnTrueExitButNotDirectChatSwitch() = runDesktopComposeUiTest(640, 480) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val chat = mutableStateOf<Long?>(22L)
        val visible = mutableStateOf(true)
        val live = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(0, 4))
        val ref = ChatMediaRef(22, 9, ChatMediaKind.Voice, 4, canDownload = true, messageId = 102)
        val ui = UiMediaRef(22, 9, UiMediaKind.Voice, 4, 0, 0, true, 102)
        var playing = false
        var resumes = 0
        val player = object : ChatVoicePlayer {
            override suspend fun load(bytes: ByteArray) = Unit
            override fun resume(): Boolean { playing = true; resumes++; return true }
            override fun pause() { playing = false }
            override fun snapshot() = VoiceSnapshot(0, 5000, playing)
            override fun clear() { playing = false }
        }
        val gateway = object : ChatMediaGateway {
            override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = live
            override fun voiceStillAllowed(ref: ChatMediaRef) = true
            override suspend fun validateVoice(ref: ChatMediaRef) = true
        }
        var released = 0
        var cancelledVideo = 0
        val session = VoiceSession(player, scope, gateway, onReleaseFocus = { released++ })
        val video = VideoNotePlaybackCoordinator(
            acquireAudio = session::stopForMusic, releaseAudio = { released++ },
        )
        val videoOwner = Any()
        val videoRef = UiMediaRef(22, 19, UiMediaKind.VideoNote, 4, 0, 0, true, 103)
        try {
            setContent { ChatPlaybackRouteLifetime(session, video, chat.value, visible.value) }
            runOnIdle {
                session.toggle(ui, ref) {}
                assertTrue(session.state.loading)
                assertTrue(video.request(videoOwner, videoRef) { cancelledVideo++ })
                chat.value = 23L
            }
            runOnIdle {
                assertTrue(session.state.loading)
                assertEquals(0, cancelledVideo)
                chat.value = null
            }
            runOnIdle {
                assertNull(session.active)
                assertFalse(session.state.loading)
                assertEquals(1, cancelledVideo)
                assertFalse(video.start(videoOwner, videoRef, 5000, {}, {}))
                live.value = ChatMediaTransfer.Cached(null, byteArrayOf(1, 2, 3, 4))
            }
            runOnIdle {
                assertFalse(playing)
                assertEquals(0, resumes)
                assertNull(video.active)
                chat.value = 22L
            }
            runOnIdle {
                session.toggle(ui, ref) {}
                assertTrue(playing)
                assertEquals(1, resumes)
                chat.value = 23L
            }
            runOnIdle {
                assertTrue(playing)
                assertEquals(ui, session.active)
                visible.value = false
            }
            runOnIdle {
                assertFalse(playing)
                assertNull(session.active)
                assertEquals(2, released)
                visible.value = true
            }
            runOnIdle {
                assertFalse(playing)
                assertEquals(1, resumes)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun packetDecodeProducesOriginalToneAndExactTrimmedLength(): Unit = runBlocking {
        val audio = decodeOggVoice(voiceFixture())
        assertEquals(1,audio.channels)
        assertEquals(5 * 48_000 * 2 + 19_200,audio.pcm.size)
        assertTrue(audio.pcm.count { it.toInt() != 0 } > 10000)
        assertFailsWith<IllegalArgumentException> { decodeOggVoice(voiceFixture().copyOf(900)) }
    }

    @Test fun actualDesktopWorkspacePlaysPausesAndReleasesOnRouteSwitch() {
        org.junit.Assume.assumeTrue("requires configured Java Sound output",System.getenv("BEYGRAM_VOICE_SOUND_PROOF") == "1")
        val engines = javax.sound.sampled.AudioSystem.getMixerInfo()
        println("Java Sound mixers: " + engines.joinToString { it.name })
        org.junit.Assume.assumeTrue(
            "Windows CI has no Java Sound mixer; decoded PCM and packaged startup are verified separately.",
            engines.isNotEmpty() || System.getenv("BEYGRAM_ALLOW_HEADLESS_WINDOWS") != "1",
        )
        val probe = javax.sound.sampled.AudioSystem.getClip()
        probe.close()
        runDesktopComposeUiTest(1120,720) {
            val fixture = VoiceFixtureTelegram()
            fun time() = onNodeWithTag("chatVoiceClock",useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            setContent { App(fixture) }
            onNodeWithTag("chatListRow-22").performClick()
            onNodeWithContentDescription("Воспроизвести голосовое сообщение").assertIsDisplayed()
            runOnIdle { assertEquals(0,fixture.requests) }
            onNodeWithContentDescription("Воспроизвести голосовое сообщение").performClick()
            waitUntil(timeoutMillis = 12_000) {
                onAllNodes(hasTestTag("chatVoiceClock") and hasText("0:01 / 0:05"), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() ||
                    onAllNodesWithText("Не удалось воспроизвести это голосовое сообщение.").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Не удалось воспроизвести это голосовое сообщение.").assertDoesNotExist()
            assertTrue(time() != "0:00 / 0:05")
            onNodeWithContentDescription("Пауза голосового сообщения").performClick()
            waitForIdle()
            // The pause control switches to Resume and the clock freezes (no real-time sleep needed).
            onNodeWithContentDescription("Продолжить голосовое сообщение").assertIsDisplayed()
            val paused = time()
            mainClock.advanceTimeBy(1_100)
            waitForIdle()
            assertEquals(paused,time())
            onNodeWithContentDescription("Продолжить голосовое сообщение").performClick()
            waitUntil(timeoutMillis = 10_000) { time() != paused }
            onNodeWithTag("musicNavButton").performClick()
            onNodeWithTag("musicBackToChats").performClick()
            onNodeWithContentDescription("Воспроизвести голосовое сообщение").assertIsDisplayed()
            runOnIdle { assertEquals(1,fixture.requests); assertEquals(1,fixture.listened) }
            onNodeWithTag("chatVoiceClock",useUnmergedTree=true).assertDoesNotExist()
            onNodeWithTag("slimChatMediaBar", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun paginationAndRealReadMarkerDriveWorkspace() = runDesktopComposeUiTest(1120,720) {
        val fixture = VoiceFixtureTelegram()
        setContent { App(fixture) }
        onNodeWithTag("chatListRow-22").performClick()
        onNodeWithContentDescription("Прочитано").assertIsDisplayed()
        onNodeWithContentDescription("Отправлено").assertIsDisplayed()
        onNodeWithText("Загрузить старые сообщения").performClick()
        onNodeWithText("First page marker").assertIsDisplayed()
        runOnIdle { assertEquals(listOf(22L to 100L),fixture.pages) }
    }
}

private class VoiceFixtureTelegram: Telegram, ChatMediaGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = emptyFlow<Long>()
    val pages = mutableListOf<Pair<Long,Long>>()
    var requests = 0
    var listened = 0
    override val supportsOlderHistory get() = true
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId:Int,apiHash:String) = error("Offline fixture")
    override suspend fun authenticate(step:LoginStep,value:String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(22,"Voice fixture"))
    override suspend fun open(chat:Long) {}
    override suspend fun history(chat:Long) = listOf(
        TextRow(100,"Oldest initial",true,sentAtEpochSeconds=1734480000,outboxReadThrough=100),
        TextRow(101,"Unconfirmed read",true,sentAtEpochSeconds=1734480100,outboxReadThrough=100),
        TextRow(102,"",false,media=ChatMediaSummary(ChatMediaKind.Voice,ref,durationSeconds=5))
    )
    override suspend fun olderHistory(chat:Long,before:Long): List<TextRow> {
        pages += chat to before
        return listOf(TextRow(98,"First page marker",false),TextRow(100,"Duplicate",true))
    }
    override suspend fun leave(chat:Long) {}
    override suspend fun send(chat:Long,text:String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    private val ref = ChatMediaRef(22,9,ChatMediaKind.Voice,null,canDownload=true,messageId=102)
    override fun voiceStillAllowed(ref: ChatMediaRef): Boolean = ref == this.ref
    override suspend fun validateVoice(ref: ChatMediaRef): Boolean = voiceStillAllowed(ref)
    override suspend fun reportVoiceStarted(ref: ChatMediaRef) { check(ref == this.ref); listened++ }
    override fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> {
        assertEquals(this.ref,ref)
        requests++
        return MutableStateFlow(ChatMediaTransfer.Cached(null,voiceFixture()))
    }
}
