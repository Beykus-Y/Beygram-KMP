package com.beykus.beygram.kmp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.*

class MusicWindowsTest {
    private fun pacedDeck(tap: PcmTap? = null): DesktopAudioDeck =
        checkNotNull(
            DesktopAudioDeck.open(tap = tap, sinkProvider = AudioSinkProvider { PacedAudioSink() })
        ) { "Bundled desktop decoder is missing" }

    private fun resourceBytes(name: String): ByteArray =
        checkNotNull(javaClass.classLoader.getResourceAsStream("music/$name")) { "Missing test fixture music/$name" }
            .use { it.readBytes() }

    private fun shortToneWav(durationMs: Int, rate: Int = 16_000): ByteArray {
        val count = rate * durationMs / 1000
        val bytes = ByteArray(44 + count * 2)
        fun ascii(i: Int, s: String) { s.encodeToByteArray().copyInto(bytes, i) }
        fun little(i: Int, n: Int, size: Int) { repeat(size) { bytes[i + it] = (n ushr (8 * it)).toByte() } }
        ascii(0, "RIFF"); little(4, bytes.size - 8, 4); ascii(8, "WAVE"); ascii(12, "fmt "); little(16, 16, 4)
        little(20, 1, 2); little(22, 1, 2); little(24, rate, 4); little(28, rate * 2, 4)
        little(32, 2, 2); little(34, 16, 2); ascii(36, "data"); little(40, count * 2, 4)
        for (i in 0 until count) {
            val sample = (sin(2.0 * Math.PI * 440.0 * i / rate) * 4000.0).toInt()
            little(44 + i * 2, sample, 2)
        }
        return bytes
    }

    @Test fun fmp4HlsReachesDecodedPcmAndPausesOnWindows() {
        org.junit.Assume.assumeTrue(System.getenv("BEYGRAM_WINDOWS_HLS_PROOF") == "1")
        runBlocking {
            val root = File(checkNotNull(System.getenv("BEYGRAM_HLS_DIR"))).canonicalFile
            val served = ConcurrentHashMap.newKeySet<String>()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/") { ex ->
                val name = ex.requestURI.path.removePrefix("/")
                val file = File(root, name)
                if (name !in root.list().orEmpty() || !file.isFile) {
                    ex.sendResponseHeaders(404, -1)
                } else {
                    ex.responseHeaders.set(
                        "Content-Type",
                        if (name.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "audio/mp4",
                    )
                    val bytes = file.readBytes()
                    served += name
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                ex.close()
            }
            server.start()
            val frames = AtomicLong()
            val energy = AtomicLong()
            val tap = PcmTap { samples, sampleRate, channels ->
                assertEquals(48_000, sampleRate)
                assertEquals(2, channels)
                if (samples.isNotEmpty()) {
                    frames.addAndGet((samples.size / channels).toLong())
                    energy.addAndGet(samples.sumOf { abs(it.toInt()).toLong() })
                }
            }
            val deck = pacedDeck(tap)
            try {
                deck.load(MusicMedia.Stream("http://127.0.0.1:${server.address.port}/tone.m3u8", true))
                val loaded = deck.snapshot()
                assertTrue(loaded.durationMs in 10_000..14_000, "unexpected HLS duration=${loaded.durationMs}")
                deck.resume()
                withTimeout(30_000) {
                    while (deck.snapshot().positionMs < 900 || frames.get() < 40_000 || energy.get() == 0L) delay(40)
                }
                assertTrue(deck.snapshot().playing)
                deck.pause()
                withTimeout(4_000) { while (deck.snapshot().playing) delay(30) }
                val before = deck.snapshot().positionMs
                delay(650)
                val duringPause = deck.snapshot()
                assertFalse(duringPause.playing)
                assertFalse(duringPause.starting)
                assertTrue(
                    abs(duringPause.positionMs - before) < 150,
                    "position moved while paused: $before -> ${duringPause.positionMs}",
                )
                deck.resume()
                withTimeout(6_000) { while (deck.snapshot().positionMs < before + 500) delay(40) }
                assertTrue("tone.m3u8" in served)
                assertTrue("init.mp4" in served)
                assertTrue(served.any { it.endsWith(".m4s") })
                println(
                    "Desktop fMP4 AAC (bundled FFmpeg, no VLC): non-zero decoded PCM; " +
                        "frames=${frames.get()}, abs-sample sum=${energy.get()}, " +
                        "duration=${loaded.durationMs}, paused at=$before"
                )
            } finally {
                deck.clear()
                server.stop(0)
            }
        }
    }

    @Test fun httpMp3StreamPlaysThroughBundledDecoder() = runBlocking {
        val mp3 = resourceBytes("tone.mp3")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/tone.mp3") { ex ->
            ex.responseHeaders.set("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, mp3.size.toLong())
            ex.responseBody.use { it.write(mp3) }
            ex.close()
        }
        server.start()
        val frames = AtomicLong()
        val energy = AtomicLong()
        val deck = pacedDeck(PcmTap { samples, _, channels ->
            if (samples.isNotEmpty()) {
                frames.addAndGet((samples.size / channels).toLong())
                energy.addAndGet(samples.sumOf { abs(it.toInt()).toLong() })
            }
        })
        try {
            deck.load(MusicMedia.Stream("http://127.0.0.1:${server.address.port}/tone.mp3", false))
            val loaded = deck.snapshot()
            assertTrue(loaded.durationMs > 500, "HTTP MP3 duration=${loaded.durationMs}")
            deck.resume()
            withTimeout(8_000) {
                while (deck.snapshot().positionMs < 150 || frames.get() == 0L || energy.get() == 0L) delay(25)
            }
            assertTrue(deck.snapshot().playing)
            assertTrue(energy.get() > 0)
        } finally {
            deck.clear()
            server.stop(0)
        }
    }

    @Test fun localAudioFormatsDecodeAndReportDuration() = runBlocking {
        val directory = Files.createTempDirectory("beygram-audio-formats").toFile()
        try {
            for (name in listOf("mp3", "m4a", "flac", "ogg")) {
                val file = File(directory, "tone.$name").also { it.writeBytes(resourceBytes("tone.$name")) }
                val frames = AtomicLong()
                val energy = AtomicLong()
                val deck = pacedDeck(PcmTap { samples, sampleRate, channels ->
                    assertEquals(48_000, sampleRate)
                    assertEquals(2, channels)
                    if (samples.isNotEmpty()) {
                        frames.addAndGet((samples.size / channels).toLong())
                        energy.addAndGet(samples.sumOf { abs(it.toInt()).toLong() })
                    }
                })
                try {
                    deck.load(MusicMedia.Local(file.absolutePath))
                    val loaded = deck.snapshot()
                    assertTrue(loaded.durationMs in 900..1_700, "$name duration=${loaded.durationMs}")
                    deck.resume()
                    withTimeout(8_000) {
                        while (deck.snapshot().positionMs < 100 || frames.get() == 0L || energy.get() == 0L) delay(20)
                    }
                    assertTrue(energy.get() > 0, "$name produced no PCM energy")
                } finally {
                    deck.clear()
                }
            }
            val wav = File(directory, "afterglow.wav").also { it.writeBytes(afterglowWav()) }
            val energy = AtomicLong()
            val wavDeck = pacedDeck(PcmTap { samples, _, _ ->
                if (samples.isNotEmpty()) energy.addAndGet(samples.sumOf { abs(it.toInt()).toLong() })
            })
            try {
                wavDeck.load(MusicMedia.Local(wav.absolutePath))
                assertTrue(wavDeck.snapshot().durationMs in 11_500..12_500, "WAV duration=${wavDeck.snapshot().durationMs}")
                wavDeck.resume()
                withTimeout(6_000) {
                    while (wavDeck.snapshot().positionMs < 100 || energy.get() == 0L) delay(20)
                }
            } finally {
                wavDeck.clear()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun finishedTrackEndsHonestlyAndResumesFromStart() = runBlocking {
        val wav = File.createTempFile("beygram-short-", ".wav")
        try {
            wav.writeBytes(shortToneWav(300))
            val deck = pacedDeck()
            try {
                deck.load(MusicMedia.Local(wav.absolutePath))
                val loaded = deck.snapshot()
                assertTrue(loaded.durationMs in 250..350, "short WAV duration=${loaded.durationMs}")
                deck.resume()
                withTimeout(5_000) {
                    while (true) {
                        val s = deck.snapshot()
                        if (!s.playing && !s.starting) break
                        delay(20)
                    }
                }
                val ended = deck.snapshot()
                assertFalse(ended.playing)
                assertFalse(ended.starting)
                assertEquals(loaded.durationMs, ended.positionMs)

                deck.resume()
                withTimeout(4_000) {
                    while (true) {
                        val s = deck.snapshot()
                        if (s.playing && s.positionMs >= 80) break
                        delay(20)
                    }
                }
            } finally {
                deck.clear()
            }
        } finally {
            wav.delete()
        }
    }

    @Test fun streamHeadersReachBundledDecoder() = runBlocking {
        val mp3 = resourceBytes("tone.mp3")
        val seenReferer = java.util.concurrent.atomic.AtomicReference<String?>()
        val seenAgent = java.util.concurrent.atomic.AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/tone.mp3") { ex ->
            val referer = ex.requestHeaders.getFirst("Referer")
            val agent = ex.requestHeaders.getFirst("User-Agent")
            seenReferer.set(referer)
            seenAgent.set(agent)
            if (referer == "https://soundcloud.com/") {
                ex.responseHeaders.set("Content-Type", "audio/mpeg")
                ex.sendResponseHeaders(200, mp3.size.toLong())
                ex.responseBody.use { it.write(mp3) }
            } else {
                ex.sendResponseHeaders(403, -1)
            }
            ex.close()
        }
        server.start()
        val deck = pacedDeck()
        try {
            deck.load(
                MusicMedia.Stream(
                    "http://127.0.0.1:${server.address.port}/tone.mp3",
                    false,
                    mapOf("Referer" to "https://soundcloud.com/", "User-Agent" to "BeyGramTest/1.0"),
                ),
            )
            val loaded = deck.snapshot()
            assertTrue(loaded.durationMs > 500, "HTTP MP3 duration=${loaded.durationMs}")
            deck.resume()
            withTimeout(8_000) { while (deck.snapshot().positionMs < 150) delay(25) }
            assertEquals("https://soundcloud.com/", seenReferer.get())
            assertEquals("BeyGramTest/1.0", seenAgent.get())
        } finally {
            deck.clear()
            server.stop(0)
        }
    }

    @Test fun seekRepositionsBundledDecoderAndKeepsDuration() = runBlocking {
        val file = File.createTempFile("beygram-seek-", ".mp3")
        try {
            file.writeBytes(resourceBytes("tone.mp3"))
            val deck = pacedDeck()
            try {
                deck.load(MusicMedia.Local(file.absolutePath))
                val loaded = deck.snapshot()
                assertTrue(loaded.durationMs > 700, "duration=${loaded.durationMs}")
                assertTrue(deck.supportsSeek)
                assertTrue(deck.supportsVolume)
                deck.resume()
                withTimeout(6_000) { while (deck.snapshot().positionMs < 150) delay(20) }
                val target = loaded.durationMs / 2
                assertTrue(deck.seekTo(target))
                val sought = deck.snapshot()
                assertTrue(sought.durationMs == loaded.durationMs, "duration changed: ${sought.durationMs} vs ${loaded.durationMs}")
                assertTrue(sought.positionMs >= target - 50, "seek position=${sought.positionMs} target=$target")
                assertTrue(sought.playing || sought.starting)
                withTimeout(5_000) { while (deck.snapshot().positionMs < target + 80) delay(20) }
                val backward = deck.seekTo(100L)
                assertTrue(backward)
                val back = deck.snapshot()
                assertTrue(back.positionMs in 0L..(target - 100), "back seek position=${back.positionMs}")
                // Volume changes are accepted without disturbing decoding.
                deck.setVolume(0.25f)
                withTimeout(5_000) { while (deck.snapshot().positionMs < 220) delay(20) }
            } finally {
                deck.clear()
            }
        } finally {
            file.delete()
        }
    }

    @Test fun failedLoadLeavesDeckIdle() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        server.start()
        val deck = pacedDeck()
        try {
            assertFailsWith<Exception> {
                withTimeout(10_000) {
                    deck.load(MusicMedia.Stream("http://127.0.0.1:${server.address.port}/missing.m3u8", true))
                }
            }
            assertEquals(DeckState(0, 0, false), deck.snapshot())
            assertFailsWith<Exception> {
                deck.load(MusicMedia.Local(File("beygram-definitely-missing-audio.wav").absolutePath))
            }
            assertEquals(DeckState(0, 0, false), deck.snapshot())
            assertFailsWith<Exception> {
                deck.load(MusicMedia.Stream("file:///etc/passwd", false))
            }
            assertEquals(DeckState(0, 0, false), deck.snapshot())
        } finally {
            deck.clear()
            server.stop(0)
        }
    }
}
