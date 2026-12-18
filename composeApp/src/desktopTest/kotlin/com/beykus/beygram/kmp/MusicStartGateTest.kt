package com.beykus.beygram.kmp
import kotlin.test.*

class MusicStartGateTest {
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
