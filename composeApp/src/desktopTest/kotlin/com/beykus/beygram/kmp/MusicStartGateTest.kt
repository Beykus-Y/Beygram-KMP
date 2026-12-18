package com.beykus.beygram.kmp

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.test.*

class MusicStartGateTest {
    @Test fun gateStartsWaitingOnlyAfterResumeAndDisarmsOnRealStartEndOrPause() {
        var time = 0L
        val gate = PlaybackGate(timeoutNs = 25_000_000_000L) { time }
        assertFalse(gate.waiting(running = false, ended = false))
        gate.start()
        assertTrue(gate.waiting(running = false, ended = false))
        time += 300_000_000
        assertTrue(gate.waiting(running = false, ended = false))
        assertFalse(gate.waiting(running = true, ended = false))
        // Once audio was observed running the gate is disarmed until the next resume().
        assertFalse(gate.waiting(running = false, ended = false))
        gate.start(); gate.reset(); assertFalse(gate.waiting(false, false))
        gate.start(); assertFalse(gate.waiting(false, true))
        gate.start(); time += 25_000_000_000L
        assertFailsWith<IllegalStateException> { gate.waiting(false, false) }
    }

    @Test fun demoDeckReportsDurationStartingGateAndFrozenPause() = runBlocking {
        val frames = AtomicLong()
        val energy = AtomicLong()
        val deck = checkNotNull(
            DesktopAudioDeck.open(
                tap = PcmTap { samples, sampleRate, channels ->
                    assertEquals(48_000, sampleRate)
                    assertEquals(2, channels)
                    if (samples.isNotEmpty()) {
                        frames.addAndGet((samples.size / channels).toLong())
                        energy.addAndGet(samples.sumOf { abs(it.toInt()).toLong() })
                    }
                },
                sinkProvider = AudioSinkProvider { PacedAudioSink() },
            )
        ) { "Bundled desktop decoder is missing" }
        try {
            assertTrue(deck.supportsCatalogStreams)
            assertEquals(DeckState(0, 0, false), deck.snapshot())
            deck.load(MusicMedia.Demo)
            val loaded = deck.snapshot()
            assertFalse(loaded.playing)
            assertFalse(loaded.starting)
            assertEquals(0, loaded.positionMs)
            assertTrue(loaded.durationMs in 11_500..12_500, "duration=${loaded.durationMs}")

            deck.resume()
            val immediate = deck.snapshot()
            assertTrue(immediate.playing || immediate.starting, "resume must arm the start gate")
            withTimeout(6_000) {
                while (true) {
                    val s = deck.snapshot()
                    if (s.playing && s.positionMs >= 250 && frames.get() > 0 && energy.get() > 0) break
                    delay(25)
                }
            }

            deck.pause()
            val paused = deck.snapshot()
            assertFalse(paused.playing)
            assertFalse(paused.starting)
            delay(350)
            val stillPaused = deck.snapshot()
            assertEquals(paused.positionMs, stillPaused.positionMs, "position must not advance while paused")

            deck.resume()
            withTimeout(5_000) { while (deck.snapshot().positionMs < paused.positionMs + 250) delay(25) }
            withTimeout(2_000) { while (!deck.snapshot().playing) delay(20) }
            val resumed = deck.snapshot()
            assertTrue(resumed.playing)
            assertFalse(resumed.starting)

            deck.clear()
            val framesAfterClear = frames.get()
            delay(150)
            assertEquals(framesAfterClear, frames.get(), "no PCM may be delivered after clear")
            assertEquals(DeckState(0, 0, false), deck.snapshot())
        } finally {
            deck.clear()
        }
    }
}
