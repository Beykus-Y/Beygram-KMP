package com.beykus.beygram.kmp
import kotlin.test.*

class MusicStartGateTest {
    @Test fun unpauseKeepsSamplingAStaleNativePausedValueUntilPlaying() {
        var time=0L
        val state=VlcTransportState(JvmStartGate { time })
        assertFalse(state.waitingForNative(4))
        state.resume()
        assertTrue(state.waitingForNative(4))
        time+=300_000_000
        assertTrue(state.waitingForNative(2))
        assertFalse(state.waitingForNative(3))
        state.pause()
        assertFalse(state.waitingForNative(4))
        state.resume()
        assertTrue(state.waitingForNative(4))
        assertFalse(state.waitingForNative(3))
        assertFalse(state.waitingForNative(6))
    }

    @Test fun mixerMayStartAfterFirstSnapshotAndNeverPollsAfterPauseEndOrTimeout() {
        var clock=0L
        val gate=JvmStartGate { clock }
        gate.start()
        assertTrue(gate.waiting(false,false))
        clock=500_000_000
        assertTrue(gate.waiting(false,false))
        assertFalse(gate.waiting(true,false))
        assertFalse(gate.waiting(false,false))
        gate.start(); gate.reset(); assertFalse(gate.waiting(false,false))
        gate.start(); assertFalse(gate.waiting(false,true))
        gate.start();clock+=4_000_000_000L
        assertFailsWith<IllegalStateException> { gate.waiting(false,false) }
    }
}
