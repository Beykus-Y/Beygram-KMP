package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.stickers.DecodedSticker
import com.beykus.beygram.kmp.ui.stickers.LocalRawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaState
import com.beykus.beygram.kmp.ui.stickers.StickerMessageBubble
import com.beykus.beygram.kmp.ui.stickers.UiStickerData
import com.beykus.beygram.kmp.ui.stickers.UiStickerFormat
import com.beykus.beygram.kmp.ui.stickers.decodeStickerPayload
import com.beykus.beygram.kmp.ui.stickers.decompressTgsBytes
import com.beykus.beygram.kmp.ui.stickers.parseTgsLottie
import com.beykus.beygram.kmp.ui.stickers.LocalChatPlaybackActiveUi
import com.beykus.beygram.kmp.ui.videonotes.VideoNotePlaybackCoordinator
import com.beykus.beygram.kmp.ui.videonotes.UiVideoNoteData
import com.beykus.beygram.kmp.ui.videonotes.VideoNoteMessageBubble
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StickersAndVideoNotesUiTest {

    private fun gzipString(json: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToByteArray()) }
        return out.toByteArray()
    }

    private fun sampleLottieJson(): String = """
        {
          "v": "5.7.4",
          "fr": 60,
          "ip": 0,
          "op": 60,
          "w": 200,
          "h": 200,
          "layers": [
            {
              "ty": 4,
              "ind": 1,
              "ip": 0,
              "op": 60,
              "ks": {
                "a": { "a": 0, "k": [0, 0] },
                "p": {
                  "a": 1,
                  "k": [
                    { "t": 0, "s": [40, 100], "e": [160, 100], "o": { "x": 0, "y": 0 }, "i": { "x": 1, "y": 1 } },
                    { "t": 60, "s": [160, 100] }
                  ]
                },
                "s": { "a": 0, "k": [100, 100] },
                "r": { "a": 0, "k": 0 },
                "o": { "a": 0, "k": 100 }
              },
              "shapes": [
                {
                  "ty": "gr",
                  "it": [
                    { "ty": "el", "p": { "a": 0, "k": [0, 0] }, "s": { "a": 0, "k": [60, 60] } },
                    { "ty": "fl", "c": { "a": 0, "k": [0.95, 0.25, 0.25, 1] }, "o": { "a": 0, "k": 100 } },
                    { "ty": "tr", "p": { "a": 0, "k": [0, 0] }, "a": { "a": 0, "k": [0, 0] }, "s": { "a": 0, "k": [100, 100] }, "r": { "a": 0, "k": 0 }, "o": { "a": 0, "k": 100 } }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    private fun sampleWebpBytes(): ByteArray {
        val surface = Surface.makeRasterN32Premul(64, 64)
        return try {
            val paint = Paint().apply { color = 0xFF3366FF.toInt() }
            surface.canvas.drawCircle(32f, 32f, 24f, paint)
            paint.close()
            surface.makeImageSnapshot().use { img ->
                img.encodeToData(EncodedImageFormat.WEBP)!!.bytes
            }
        } finally {
            surface.close()
        }
    }

    @Test
    fun decodedSkiaImagesRemainReadableAfterDecoderRelease() = runBlocking {
        val bytes = sampleWebpBytes()
        val decoded = assertIs<DecodedSticker.StaticImage>(decodeStickerPayload(UiStickerFormat.Webp, bytes))
        val thumbnail = assertNotNull(com.beykus.beygram.kmp.ui.videonotes.decodeVideoNoteMinithumbnail(bytes))
        for (image in listOf(decoded.bitmap, thumbnail)) {
            assertEquals(64, image.width)
            assertEquals(64, image.height)
            val pixel = IntArray(1)
            image.readPixels(pixel, startX = 32, startY = 32, width = 1, height = 1)
            // Compression can slightly change RGB, but the center must retain its opaque blue.
            assertEquals(255, pixel[0] ushr 24)
            assertTrue((pixel[0] and 255) > 180)
            assertTrue((pixel[0] and 255) > ((pixel[0] ushr 16) and 255))
        }
    }

    @Test
    fun tgsGzippedLottieDecodesSafelyAndRejectsMalformedBytes() = runBlocking {
        val gz = gzipString(sampleLottieJson())
        val decompressed = assertNotNull(decompressTgsBytes(gz))
        val parsed = assertNotNull(parseTgsLottie(decompressed))
        assertEquals(200f, parsed.width)
        assertEquals(60f, parsed.frameRate)

        val decoded = decodeStickerPayload(UiStickerFormat.Tgs, gz)
        assertIs<DecodedSticker.LottieTgs>(decoded)

        assertNull(decodeStickerPayload(UiStickerFormat.Tgs, byteArrayOf(0x1F, 0x8B.toByte(), 1, 2, 3)))
        assertNull(decodeStickerPayload(UiStickerFormat.Webp, byteArrayOf(1, 2, 3, 4)))
        assertEquals(DecodedSticker.WebmFallback, decodeStickerPayload(UiStickerFormat.Webm, byteArrayOf(9, 9)))
    }

    @Test
    fun lottieParentChainsArePreparedOnceAndCyclesAreBounded() {
        val animation = assertNotNull(parseTgsLottie("""{
            "w":200,"h":200,"fr":60,"ip":0,"op":60,"layers":[
                {"ty":3,"ind":1}, {"ty":4,"ind":2,"parent":1,"shapes":[]},
                {"ty":3,"ind":3,"parent":4}, {"ty":3,"ind":4,"parent":3}
            ]
        }"""))
        val plans = animation.drawLayers
        assertEquals(listOf(1,2), plans.first { it.layer.index == 2 }.parentChain.map { it.index })
        assertEquals(2, plans.first { it.layer.index == 3 }.parentChain.size)
        assertTrue(plans === animation.drawLayers)
    }

    @Test
    fun staticWebpAndAnimatedTgsRenderIntoStickerBubbleAndWebmFallsBackCleanly() = runDesktopComposeUiTest(220, 220) {
        val webpBytes = sampleWebpBytes()
        val tgsBytes = gzipString(sampleLottieJson())
        val refWebp = UiMediaRef(1L, 10, UiMediaKind.Document, webpBytes.size.toLong(), 64, 64, allowed = true)
        val refTgs = UiMediaRef(1L, 11, UiMediaKind.Document, tgsBytes.size.toLong(), 200, 200, allowed = true)
        val refWebm = UiMediaRef(1L, 12, UiMediaKind.Document, 100L, 200, 200, allowed = false)

        val rawLoader = RawMediaLoader { ref ->
            when (ref.file) {
                10 -> flowOf(RawMediaState.Ready(webpBytes))
                11 -> flowOf(RawMediaState.Ready(tgsBytes))
                else -> flowOf(RawMediaState.Unavailable)
            }
        }

        var currentSticker by mutableStateOf(
            UiStickerData(UiStickerFormat.Webp, file = refWebp, emoji = "🎨", width = 64, height = 64)
        )

        var chatVisible by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalRawMediaLoader provides rawLoader, LocalChatPlaybackActiveUi provides chatVisible) {
                BeyGramTheme {
                    StickerMessageBubble(sticker = currentSticker, playing = true)
                }
            }
        }

        mainClock.autoAdvance = false
        mainClock.advanceTimeByFrame()
        waitUntil(timeoutMillis = 15_000) {
            mainClock.advanceTimeByFrame()
            val frame = onRoot().captureToImage()
            val px = IntArray(1)
            frame.readPixels(px, startX = 80, startY = 80, width = 1, height = 1)
            px[0] != 0
        }

        currentSticker = UiStickerData(UiStickerFormat.Tgs, file = refTgs, emoji = "✨", width = 200, height = 200)
        mainClock.advanceTimeByFrame()
        waitUntil(timeoutMillis = 15_000) {
            mainClock.advanceTimeByFrame()
            val decodedRendered = onAllNodesWithText("✨").fetchSemanticsNodes().isEmpty()
            if (!decodedRendered) return@waitUntil false
            val frame = onRoot().captureToImage()
            val px = IntArray(160 * 160)
            frame.readPixels(px, startX = 0, startY = 0, width = 160, height = 160)
            px.any { it != 0 }
        }
        val tgsFrame1 = onRoot().captureToImage()
        mainClock.advanceTimeBy(400)
        val tgsFrame2 = onRoot().captureToImage()
        val p1 = IntArray(160 * 160)
        val p2 = IntArray(160 * 160)
        tgsFrame1.readPixels(p1, startX = 0, startY = 0, width = 160, height = 160)
        tgsFrame2.readPixels(p2, startX = 0, startY = 0, width = 160, height = 160)
        assertTrue(p1.indices.any { p1[it] != p2[it] }, "Animated TGS frame must change across time")
        chatVisible = false
        mainClock.advanceTimeByFrame()
        fun pixels(): IntArray = IntArray(160 * 160).also { pixels ->
            onRoot().captureToImage().readPixels(pixels, startX = 0, startY = 0, width = 160, height = 160)
        }
        val frozen = pixels()
        mainClock.advanceTimeBy(600)
        assertTrue(frozen.contentEquals(pixels()), "Hidden chat must not continue rendering TGS frames")
        chatVisible = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(400)
        assertTrue(!frozen.contentEquals(pixels()), "Returning to chat must resume TGS rendering")

        currentSticker = UiStickerData(UiStickerFormat.Webm, file = refWebm, emoji = "🎬", width = 200, height = 200)
        repeat(3) { mainClock.advanceTimeByFrame() }
        onNodeWithText("🎬").assertIsDisplayed()
    }

    @Test
    fun videoNoteCoordinatorRetiresOldOwnersAndRejectsForbiddenNotes() {
        val events = mutableListOf<String>()
        val controller = VideoNotePlaybackCoordinator({ events += "acquire" }, { events += "release" })
        val refA = UiMediaRef(1L, 10, UiMediaKind.Document, 100, 360, 360, true, message = 101)
        val refB = refA.copy(file = 11, message = 102)
        val a = Any(); val b = Any()
        assertFalse(controller.request(a, refA.copy(allowed = false), {}))
        assertFalse(controller.start(a, refA.copy(allowed = false), 12_000, {}, {}))
        assertNull(controller.active)
        assertTrue(controller.request(a, refA, {}))
        controller.start(a, refA, 12_000, { events += "toggle-a" }, { events += "stop-a" })
        controller.update(a, true, 1_000, 12_000)
        assertEquals(1_000L, controller.active?.positionMs)
        assertTrue(controller.request(b, refB, {}))
        controller.start(b, refB, 8_000, { events += "toggle-b" }, { events += "stop-b" })
        assertEquals(listOf("acquire", "stop-a", "acquire"), events)
        controller.update(a, false, 12_000, 12_000)
        controller.detach(a)
        assertEquals(refB, controller.active?.ref)
        controller.toggle()
        controller.setPlaying(b, false)
        assertEquals(false, controller.active?.playing)
        controller.setPlaying(b, true)
        controller.close(releaseFocus = false)
        assertNull(controller.active)
        assertEquals(listOf("acquire", "stop-a", "acquire", "toggle-b", "release", "acquire", "stop-b"), events)
    }

    @Test
    fun supersededPendingVideoCannotStealAudioWhenItsDownloadCompletesLate() {
        var acquisitions = 0
        var aCancelled = 0
        val controller = VideoNotePlaybackCoordinator({ acquisitions++ }, {})
        val a = Any(); val b = Any()
        val refA = UiMediaRef(1L, 10, UiMediaKind.Document, 100, 360, 360, true, message = 101)
        val refB = refA.copy(file = 11, message = 102)
        assertTrue(controller.request(a, refA) { aCancelled++ })
        assertTrue(controller.request(b, refB, {}))
        assertEquals(1, aCancelled)
        assertTrue(controller.start(b, refB, 1_000, {}, {}))
        assertFalse(controller.start(a, refA, 1_000, {}, {}))
        assertEquals(refB, controller.active?.ref)
        assertEquals(1, acquisitions)
        // Music/voice takes the arbiter: a pending note must no longer become active.
        assertTrue(controller.request(a, refA) { aCancelled++ })
        controller.close(releaseFocus = false)
        assertEquals(2, aCancelled)
        assertFalse(controller.start(a, refA, 1_000, {}, {}))
        assertNull(controller.active)
        assertEquals(1, acquisitions)
    }

    @Test
    fun manualToggleOfActiveVideoSupersedesPendingDownload() {
        val events = mutableListOf<String>()
        val controller = VideoNotePlaybackCoordinator({ events += "acquire" }, { events += "release" })
        val a = Any(); val b = Any()
        val refA = UiMediaRef(1L, 10, UiMediaKind.Document, 100, 360, 360, true, message = 101)
        val refB = refA.copy(file = 11, message = 102)
        assertTrue(controller.request(a, refA, {}))
        assertTrue(controller.start(a, refA, 1_000, {
            controller.setPlaying(a, controller.active?.playing != true)
        }, { events += "stop-a" }))

        // Tap A's playing bubble while B is downloading: pause A, not auto-start B later.
        assertTrue(controller.request(b, refB) { events += "cancel-b" })
        controller.toggle(b) // A stale/non-active toggle must not cancel the real intent.
        assertEquals(listOf("acquire"), events)
        controller.toggle(a)
        assertFalse(controller.start(b, refB, 1_000, {}, {}))
        assertEquals(refA, controller.active?.ref)
        assertEquals(false, controller.active?.playing)

        // Tap the active-note mini-player while another request is pending: resume A only.
        assertTrue(controller.request(b, refB) { events += "cancel-b" })
        controller.toggle()
        assertFalse(controller.start(b, refB, 1_000, {}, {}))
        assertEquals(refA, controller.active?.ref)
        assertEquals(true, controller.active?.playing)
        assertEquals(listOf("acquire", "cancel-b", "release", "cancel-b", "acquire"), events)
    }

    @Test
    fun videoNoteBubbleOnDesktopRejectsInvalidMediaWithoutFakePlayback() = runDesktopComposeUiTest(260, 260) {
        val videoRef = UiMediaRef(1L, 77, UiMediaKind.Document, 1024L, 360, 360, allowed = true)
        var downloadRequests = 0
        var playedCount = 0

        val rawLoader = RawMediaLoader {
            downloadRequests++
            flow {
                emit(RawMediaState.Downloading(256L, 1024L))
                emit(RawMediaState.Ready(bytes = byteArrayOf(1, 2, 3), privatePath = null))
            }
        }

        val note = UiVideoNoteData(
            file = videoRef,
            durationSeconds = 12,
            lengthPx = 360,
            isViewed = false,
        )

        setContent {
            CompositionLocalProvider(LocalRawMediaLoader provides rawLoader) {
                BeyGramTheme {
                    VideoNoteMessageBubble(
                        videoNote = note,
                        timeLabel = "15:40",
                        onPlayed = { playedCount++ },
                    )
                }
            }
        }

        mainClock.autoAdvance = false
        mainClock.advanceTimeByFrame()
        onNodeWithText("0:12").assertIsDisplayed()
        onNodeWithContentDescription("Видеосообщение, 0:12").performClick()
        repeat(5) { mainClock.advanceTimeBy(40) }

        // Invalid bytes without a validated account path must never produce fake playback.
        // On unsupported hosts the explicit unavailable state remains.
        val expected = if (com.beykus.beygram.kmp.ui.videonotes.videoNotePlaybackSupported())
            "Не удалось воспроизвести" else "Недоступно"
        assertEquals(1, downloadRequests)
        assertEquals(0, playedCount)
        onNodeWithText(expected).assertIsDisplayed()
        repeat(30) { mainClock.advanceTimeBy(33) }
        onNodeWithText(expected).assertIsDisplayed()
        // Second click does not re-download nor start a fake timer.
        onNodeWithContentDescription("Видеосообщение, 0:12").performClick()
        mainClock.advanceTimeByFrame()
        assertEquals(1, downloadRequests)
        assertEquals(0, playedCount)
    }
}
