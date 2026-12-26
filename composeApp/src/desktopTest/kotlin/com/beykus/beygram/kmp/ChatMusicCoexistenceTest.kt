package com.beykus.beygram.kmp

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.*
import com.beykus.beygram.kmp.ui.stickers.DecodedSticker
import com.beykus.beygram.kmp.ui.stickers.StickerMessageBubble
import com.beykus.beygram.kmp.ui.stickers.UiStickerData
import com.beykus.beygram.kmp.ui.stickers.UiStickerFormat
import com.beykus.beygram.kmp.ui.stickers.parseTgsLottie
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Real chat/composer and music dock with actual bundled FFmpeg PCM decoding, no live data. */
@OptIn(ExperimentalTestApi::class)
class ChatMusicCoexistenceTest {
    @Test
    fun animatedStickerTypingSendingAndIncomingUpdatesPreservePositiveDecodedAudioAndClockProgress() {
        val wav = File.createTempFile("beygram-m37-tone-", ".wav")
        val nonSilentSamples = AtomicLong(0L)
        val deck = try {
            wav.writeBytes(toneWav())
            assertNotNull(DesktopAudioDeck.open(
                tap = PcmTap { samples, _, _ ->
                    nonSilentSamples.addAndGet(samples.count { it.toInt() != 0 }.toLong())
                },
                sinkProvider = AudioSinkProvider { PacedAudioSink() },
            ), "Bundled FFmpeg must be available for this proof")
        } catch (e: Throwable) {
            wav.delete()
            throw e
        }
        try {
            runDesktopComposeUiTest(1120,760) {
                val animation = DecodedSticker.LottieTgs(assertNotNull(parseTgsLottie(stickerJson)))
                val sticker = UiStickerData(UiStickerFormat.Tgs, file = null, emoji = "△", width = 128, height = 128)
                val first = UiChat(42,"Inbox fixture","Synthetic chat")
                val second = UiChat(99,"Second fixture","Synthetic chat")
                var selected by mutableStateOf<Long?>(42L)
                var inbox by mutableStateOf(listOf(UiMessage(1,"[Media]",false)))
                var sent by mutableStateOf(emptyList<Pair<Long,String>>())
                setContent {
                    BeyGramTheme {
                        MaterialTheme {
                            val scope = rememberCoroutineScope()
                            val session = remember(deck,scope) { MusicSession(deck,scope) }
                            DisposableEffect(session) { onDispose { session.stop() } }
                            LaunchedEffect(session) {
                                session.play("Synthetic tone","Local fixture",MusicMedia.Local(wav.absolutePath))
                                while (isActive) {
                                    delay(180)
                                    session.tick()
                                }
                            }
                            CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(
                                chatListBottomDock = { ChatListMusicDock(session,panelOpen = false,onTogglePanel = {}) },
                            )) {
                                ChatWorkspace(
                                    state = ChatWorkspaceState(
                                        chats = listOf(first,second),selectedChatId = selected,
                                        messages = if (selected == 42L) inbox else listOf(UiMessage(90,"Other chat",false)),
                                    ),
                                    actions = ChatWorkspaceActions(
                                        openChat = { selected = it },closeChat = { selected = null },
                                        sendMessage = { chat,text ->
                                            sent += chat to text
                                            if (chat == 42L) inbox = inbox + UiMessage(10,text,true)
                                        },
                                    ),
                                    hooks = ChatWorkspaceHooks(messageCustomMedia = { message ->
                                        if (message.id == 1L) {
                                            StickerMessageBubble(sticker,modifier = Modifier.testTag("m37Sticker"),
                                                playing = true,predecoded = animation)
                                            true
                                        } else false
                                    }),
                                )
                            }
                        }
                    }
                }
                // Do not wait for an infinite sticker animation to become idle: advance only the
                // Compose clock explicitly. Native PCM time/position still uses actual wall time.
                mainClock.autoAdvance = false
                fun activePause() = hasTestTag("miniPlayPause") and hasContentDescription("Пауза") and isEnabled()
                waitUntil(timeoutMillis = 20_000) {
                    mainClock.advanceTimeBy(180L)
                    val state = deck.snapshot()
                    state.playing && state.positionMs >= 300L && nonSilentSamples.get() > 0L &&
                        onAllNodes(activePause(),useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }

                fun stickerPixels(): IntArray {
                    val frame = onNodeWithTag("m37Sticker",useUnmergedTree = true).captureToImage()
                    return IntArray(frame.width*frame.height).also { frame.readPixels(it) }
                }
                onNodeWithTag("m37Sticker",useUnmergedTree = true).assertIsDisplayed()
                val a = stickerPixels()
                mainClock.advanceTimeBy(400L)
                val b = stickerPixels()
                assertTrue(!a.contentEquals(b), "The visible TGS sticker must really animate")
                val before = deck.snapshot().positionMs
                val samplesBefore = nonSilentSamples.get()
                onNodeWithTag("composerField",useUnmergedTree = true).performTextInput("Synthetic sent text")
                mainClock.advanceTimeByFrame()
                onNodeWithTag("composerSend",useUnmergedTree = true).performClick()
                mainClock.advanceTimeBy(180L)
                waitUntil(timeoutMillis = 4_000) {
                    mainClock.advanceTimeByFrame()
                    sent == listOf(42L to "Synthetic sent text") &&
                        onAllNodesWithText("Synthetic sent text").fetchSemanticsNodes().isNotEmpty()
                }
                runOnIdle { assertEquals(listOf(42L to "Synthetic sent text"),sent) }
                runOnIdle { inbox = inbox + UiMessage(11,"Synthetic incoming text",false) }
                mainClock.advanceTimeBy(180L)
                onNodeWithText("Synthetic incoming text").assertIsDisplayed()
                onNodeWithText("Second fixture").performClick()
                mainClock.advanceTimeBy(180L)
                onNodeWithText("Other chat").assertIsDisplayed()
                onNodeWithText("Inbox fixture").performClick()
                mainClock.advanceTimeBy(180L)
                onNodeWithText("Synthetic incoming text").assertIsDisplayed()
                onNodeWithTag("miniPlayer",useUnmergedTree = true).assertIsDisplayed()
                waitUntil(timeoutMillis = 8_000) {
                    mainClock.advanceTimeBy(180L)
                    val state = deck.snapshot()
                    state.playing && state.positionMs >= before+1_000L && nonSilentSamples.get() > samplesBefore
                }
                val after = deck.snapshot().positionMs
                onNode(activePause(),useUnmergedTree = true).assertIsDisplayed()
                println("M37_CHAT_PCM positionBeforeMs=" + before + " positionAfterMs=" + after +
                    " decodedNonSilentSamples=" + nonSilentSamples.get() + " sentCount=" + sent.size)
            }
        } finally {
            deck.shutdown()
            wav.delete()
        }
    }

    /** Single 440 Hz test signal, not a recording or a musical work. 45s, 16kHz mono PCM. */
    private fun toneWav(): ByteArray {
        val rate = 16_000
        val frames = rate * 45
        val pcmBytes = frames * 2
        val bytes = ByteBuffer.allocate(44+pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        fun ascii(value: String) { bytes.put(value.toByteArray(Charsets.US_ASCII)) }
        ascii("RIFF"); bytes.putInt(36+pcmBytes); ascii("WAVE"); ascii("fmt "); bytes.putInt(16)
        bytes.putShort(1.toShort()); bytes.putShort(1.toShort())
        bytes.putInt(rate); bytes.putInt(rate*2); bytes.putShort(2.toShort()); bytes.putShort(16.toShort())
        ascii("data"); bytes.putInt(pcmBytes)
        repeat(frames) { i -> bytes.putShort((sin(2.0*PI*440.0*i/rate)*2400.0).toInt().toShort()) }
        return bytes.array()
    }

    private val stickerJson = """{"w":128,"h":128,"fr":30,"ip":0,"op":60,"layers":[
        {"ty":4,"ind":1,"ip":0,"op":60,"ks":{"p":{"a":1,"k":[
          {"t":0,"s":[0,0],"e":[40,0]},{"t":60,"s":[40,0]}]}},
        "shapes":[{"ty":"rc","p":{"a":0,"k":[20,64]},"s":{"a":0,"k":[26,30]},"r":{"a":0,"k":4}},
          {"ty":"fl","c":{"a":0,"k":[0.9,0.2,0.1,1]},"o":{"a":0,"k":100}}]}
      ]}"""
}
