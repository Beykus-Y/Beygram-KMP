package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.stickers.LocalRawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaState
import kotlinx.coroutines.flow.flowOf
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioSystem
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class DesktopVideoNotePlaybackTest {
    private fun fixture(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/video-note/$name.mp4.b64"))
        .use { Base64.getMimeDecoder().decode(it.readBytes()) }

    private fun withFixture(name: String, block: (Path) -> Unit) {
        val dir = Files.createTempDirectory("beygram-video-note-proof")
        try {
            val source = Files.write(dir.resolve("fixture.mp4"), fixture(name))
            block(source.toRealPath())
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun bundledDecoderProducesRealFramesPcmAndCleanEof() {
        assertTrue(videoNotePlaybackSupported(), "The supported Desktop runner must include the pinned JAVE native binary")
        withFixture("red-blue-tone") { path ->
            val decoder = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), path)
            decoder.use {
                val pcm = assertNotNull(it.decodeAudio(4))
                // Native AAC decoders can retain up to one 1024-sample padded frame.
                val expectedPcm = 4 * DesktopVideoNoteDecoder.SAMPLE_RATE * 4
                assertTrue(kotlin.math.abs(pcm.size - expectedPcm) <= 1024 * 4)
                val peak = pcm.indices.step(2).maxOf { i ->
                    kotlin.math.abs(((pcm[i].toInt() and 255) or ((pcm[i+1].toInt() and 255) shl 8)).toShort().toInt())
                }
                assertTrue(peak > 1000, "The synthetic tone must produce actual non-zero PCM")
                var count = 0
                while (true) {
                    val frame = it.nextFrame() ?: break
                    assertEquals(DesktopVideoNoteDecoder.FRAME_BYTES, frame.size)
                    // FFmpeg BMP pixels are BGR24; full canvas is red then blue.
                    val b = frame[54].toInt() and 255
                    val r = frame[56].toInt() and 255
                    if (count < 50) assertTrue(r > 200 && b < 20) else assertTrue(b > 200 && r < 20)
                    count++
                }
                assertEquals(100, count)
            }
            assertFalse(decoder.hasLiveProcess())
            assertFalse(decoder.hasLiveReaderWorker())
        }
        withFixture("red-blue-silent") { path ->
            val decoder = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), path)
            decoder.use {
                assertNull(it.decodeAudio(4), "Missing audio is not a silent fallback after decode failure")
                assertNotNull(it.nextFrame())
                // Native process backpressures while the next frame is not consumed.
                it.cancel()
            }
            assertFalse(decoder.hasLiveProcess(), "Cancellation must reap the backpressured native decoder")
            assertFalse(decoder.hasLiveReaderWorker())
        }
    }

    @Test fun exactLimitAacPaddingIsTrimmedButMislabelledLongNoteIsRejected() {
        val dir = Files.createTempDirectory("beygram-video-note-aac-limit")
        val ffmpeg = bundledVideoNoteFfmpeg()
        fun generate(seconds: Int): Path {
            val path = dir.resolve("$seconds.mp4")
            // 44.1 kHz AAC ->48 kHz PCM exercises a legitimate resampled/padded final frame.
            val process = ProcessBuilder(
                ffmpeg.toString(), "-nostdin", "-v", "error", "-f", "lavfi",
                "-i", "color=c=red:s=16x16:r=1:d=$seconds",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=$seconds",
                "-map", "0:v", "-map", "1:a", "-c:v", "mpeg4", "-threads", "2",
                "-c:a", "aac", "-movflags", "+faststart", "-shortest", path.toString(),
            ).redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            try {
                assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Synthetic fixture encoding timed out")
                assertEquals(0, process.exitValue(), "Synthetic fixture encoding failed")
            } finally { if (process.isAlive) { process.destroyForcibly(); process.waitFor(2, TimeUnit.SECONDS) } }
            return path.toRealPath()
        }
        try {
            val exactly = DesktopVideoNoteDecoder(ffmpeg, generate(120))
            exactly.use {
                val pcm = assertNotNull(it.decodeAudio(120))
                val cap = DesktopVideoNoteDecoder.MAX_PCM_BYTES
                assertTrue(pcm.size in (cap - 1024 * 4)..cap, "A valid two-minute note must decode without exceeding the Clip cap")
            }
            assertFalse(exactly.hasLiveProcess())
            assertFalse(exactly.hasLiveReaderWorker())
            val longer = DesktopVideoNoteDecoder(ffmpeg, generate(121))
            longer.use { assertFailsWith<IOException> { it.decodeAudio(120) } } // Incorrect TDLib duration does not bypass decoded PCM cap.
            assertFalse(longer.hasLiveProcess())
            assertFalse(longer.hasLiveReaderWorker())
            DesktopVideoNoteDecoder(ffmpeg, dir.resolve("121.mp4").toRealPath()).use {
                assertFailsWith<IOException> { it.decodeAudio(121) }
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun malformedMp4FailsWithoutNativeProcessLeak() {
        val dir = Files.createTempDirectory("beygram-video-note-malformed")
        try {
            val malformed = Files.write(dir.resolve("broken.mp4"), byteArrayOf(1,2,3,4)).toRealPath()
            val audio = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), malformed)
            audio.use { assertFailsWith<IOException> { it.decodeAudio() } }
            assertFalse(audio.hasLiveProcess())
            assertFalse(audio.hasLiveReaderWorker())
            val video = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), malformed)
            video.use { assertFailsWith<IOException> { it.nextFrame() } }
            assertFalse(video.hasLiveProcess())
            assertFalse(video.hasLiveReaderWorker())

            val truncated = Files.write(dir.resolve("truncated.mp4"), fixture("red-blue-tone").copyOf(3_000)).toRealPath()
            val partial = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), truncated)
            partial.use { assertFailsWith<IOException> { while (it.nextFrame() != null) {} } }
            assertFalse(partial.hasLiveProcess())
            assertFalse(partial.hasLiveReaderWorker())

            val oversized = dir.resolve("too-large.mp4")
            java.io.RandomAccessFile(oversized.toFile(), "rw").use { it.setLength(32L * 1024 * 1024 + 1) }
            assertFailsWith<IOException> { DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), oversized.toRealPath()) }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun stalledNativeReadTimesOutAndReapsChild() {
        // Test a genuinely stalled process, not a simulated reader. This executable fixture is POSIX-only.
        org.junit.Assume.assumeTrue("POSIX executable fixture", Files.isExecutable(Path.of("/bin/sleep")))
        withFixture("red-blue-silent") { path ->
            val script = Files.writeString(path.parent.resolve("stall-decoder"), "#!/bin/sh\nexec /bin/sleep 30\n")
            Files.setPosixFilePermissions(script, setOf(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE,
            ))
            val stalled = DesktopVideoNoteDecoder(script, path, 150, 150)
            stalled.use {
                val error = assertFailsWith<IOException> { it.nextFrame() }
                assertTrue(error.message.orEmpty().contains("timed out"))
            }
            assertFalse(stalled.hasLiveProcess())
            assertFalse(stalled.hasLiveReaderWorker())

            // Also cancel the same real stalled process while a demand read
            // is outstanding, before the original frame deadline.
            val cancelled = DesktopVideoNoteDecoder(script, path)
            val caller = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val read = caller.submit<IOException> { assertFailsWith<IOException> { cancelled.nextFrame() } }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (!cancelled.hasPendingRead() && System.nanoTime() < deadline) Thread.sleep(1)
                assertTrue(cancelled.hasPendingRead(), "Native pipe must have one outstanding demand read")
                cancelled.cancel()
                val error = read.get(2, TimeUnit.SECONDS)
                assertFalse(error.message.orEmpty().contains("timed out"), "Cancellation must not wait for the frame deadline")
            } finally {
                cancelled.close()
                caller.shutdownNow()
                assertTrue(caller.awaitTermination(2, TimeUnit.SECONDS))
            }
            assertFalse(cancelled.hasLiveProcess())
            assertFalse(cancelled.hasLiveReaderWorker())
        }
    }

    @Test fun desktopDurationLimitIsExplicitAndDoesNotDownloadOrPlay() = runDesktopComposeUiTest(260, 260) {
        var requests = 0
        var played = 0
        val rawLoader = RawMediaLoader { requests++; flowOf(RawMediaState.Unavailable) }
        val ref = UiMediaRef(1L, 77, UiMediaKind.Document, 1024L, 360, 360, allowed = true, message = 101)
        val note = UiVideoNoteData(ref, durationSeconds = 121, isViewed = false)
        setContent {
            BeyGramTheme {
                CompositionLocalProvider(LocalRawMediaLoader provides rawLoader) {
                    VideoNoteMessageBubble(note, onPlayed = { played++ })
                }
            }
        }
        onNodeWithTag("videoNoteBubble", useUnmergedTree = true).performClick()
        onNodeWithText("Максимальная длительность: 2:00").assertIsDisplayed()
        runOnIdle { assertEquals(0, requests); assertEquals(0, played) }
    }

    @Test fun onlyAudioMasterCanDropLateDecodedFrames() {
        // After a real dispatcher/decoder stall the silent master must wait for actual presentation.
        assertEquals(VideoFrameDecision.RenderAndReanchor, desktopVideoFrameDecision(false, 120, 420))
        assertEquals(VideoFrameDecision.Render, desktopVideoFrameDecision(false, 160, 160))
        assertEquals(VideoFrameDecision.RenderAndReanchor, desktopVideoFrameDecision(false, 200, 300))
        assertEquals(VideoFrameDecision.Drop, desktopVideoFrameDecision(true, 120, 420))
        assertEquals(VideoFrameDecision.Render, desktopVideoFrameDecision(true, 160, 200))
    }

    @Test fun actualSilentNoteRendersRedBlueAndRespectsCoordinatorPauseAndStop() {
        withFixture("red-blue-silent") { exerciseBubble(it, naturalEnd = false) }
    }

    @Test fun actualSilentNoteNaturalEofReleasesCoordinatorFocus() {
        withFixture("red-blue-silent") { exerciseBubble(it, naturalEnd = true) }
    }

    @Test fun actualAudioNoteRendersWhileRealJavaSoundClipPlaysAndReleasesAtEof() {
        org.junit.Assume.assumeTrue("requires configured Java Sound proof job", System.getenv("BEYGRAM_VOICE_SOUND_PROOF") == "1")
        org.junit.Assume.assumeTrue("Windows hosted runner has no mixer; native PCM/frame tests still run",
            AudioSystem.getMixerInfo().isNotEmpty() || System.getenv("BEYGRAM_ALLOW_HEADLESS_WINDOWS") != "1")
        AudioSystem.getClip().close()
        withFixture("red-blue-tone") { exerciseBubble(it, naturalEnd = true) }
    }

    private fun exerciseBubble(path: Path, naturalEnd: Boolean) = runDesktopComposeUiTest(260, 260) {
        var requests = 0
        var played = 0
        val focusEvents = mutableListOf<String>()
        val coordinator = VideoNotePlaybackCoordinator({ focusEvents += "acquire" }, { focusEvents += "release" })
        val rawLoader = RawMediaLoader {
            requests++
            flowOf(RawMediaState.Ready(bytes = null, privatePath = path.toString()))
        }
        val ref = UiMediaRef(1L, 77, UiMediaKind.Document, Files.size(path), 360, 360, allowed = true, message = 101)
        val note = UiVideoNoteData(ref, durationSeconds = 4, isViewed = false)
        setContent {
            BeyGramTheme {
                CompositionLocalProvider(
                    LocalVideoNotePlaybackCoordinator provides coordinator,
                    LocalRawMediaLoader provides rawLoader,
                ) {
                    VideoNoteMessageBubble(note, onPlayed = { played++ })
                }
            }
        }
        val bubble = onNodeWithTag("videoNoteBubble", useUnmergedTree = true)
        runOnIdle { assertEquals(0, requests) }
        bubble.performClick()
        waitUntil(conditionDescription = "first actual decoded video progress", timeoutMillis = 12_000) {
            (coordinator.active?.positionMs ?: 0L) >= 120L
        }
        runOnIdle { coordinator.toggle() } // The same callback used by the upper video-note bar.
        waitForIdle()
        assertEquals(false, coordinator.active?.playing)
        fun checkColor(red: Boolean) {
            val image = bubble.captureToImage()
            val pixel = IntArray(1)
            image.readPixels(pixel, startX = image.width / 3, startY = image.height / 3, width = 1, height = 1)
            val r = (pixel.single() shr 16) and 255
            val b = pixel.single() and 255
            if (red) assertTrue(r > 200 && b < 30, "Real red frame not rendered: $r/$b")
            else assertTrue(b > 200 && r < 30, "Real blue frame not rendered: $r/$b")
        }
        checkColor(red = true)
        val pausePosition = assertNotNull(coordinator.active).positionMs
        val pausedAt = System.nanoTime()
        waitUntil(conditionDescription = "real playback position remains frozen after pause", timeoutMillis = 3_000) {
            assertEquals(pausePosition, coordinator.active?.positionMs)
            System.nanoTime() - pausedAt >= 350_000_000L
        }
        runOnIdle { coordinator.toggle() }
        var injectedStall = false
        waitUntil(conditionDescription = "resumed video presents decoded blue frame", timeoutMillis = 6_000) {
            val active = assertNotNull(coordinator.active, "Video retired before reaching its real blue frames")
            if (!naturalEnd && !injectedStall && active.playing && active.positionMs > pausePosition) {
                // The manual-stop silent-note test intentionally stalls the real composition
                // dispatcher after resumed playback has advanced; no fake clock or decoder.
                runOnIdle { Thread.sleep(300) }
                injectedStall = true
            }
            active.positionMs >= 2_200L
        }
        checkColor(red = false)
        if (!naturalEnd) assertTrue(injectedStall)
        if (naturalEnd) {
            // Let the real decoded clip complete; do not close it from the test.
            waitUntil(conditionDescription = "natural native EOF releases video owner", timeoutMillis = 6_000) { coordinator.active == null }
            onNodeWithText("Не удалось воспроизвести").assertDoesNotExist()
        } else {
            // The music/voice arbiter retires this native surface instead of allowing overlapping playback.
            runOnIdle { coordinator.close(releaseFocus = false) }
        }
        waitForIdle()
        assertNull(coordinator.active)
        runOnIdle {
            assertEquals(1, requests)
            assertEquals(1, played)
            assertEquals(if (naturalEnd) listOf("acquire", "release", "acquire", "release")
                else listOf("acquire", "release", "acquire"), focusEvents)
        }
    }
}
