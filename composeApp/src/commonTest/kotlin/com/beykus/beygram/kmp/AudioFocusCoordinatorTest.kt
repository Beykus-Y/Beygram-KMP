package com.beykus.beygram.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioFocusCoordinatorTest {
    @Test
    fun voiceStartPausesPlayingMusicAndVoiceEndResumesIt() {
        var musicPlaying = true
        var pauseCount = 0
        var resumeCount = 0
        val coordinator = AudioFocusCoordinator(
            isMusicPlaying = { musicPlaying },
            pauseMusic = { pauseCount++; musicPlaying = false },
            resumeMusic = { resumeCount++; musicPlaying = true },
        )

        coordinator.onVoiceStarted()
        assertFalse(musicPlaying)
        assertEquals(1, pauseCount)
        assertTrue(coordinator.resumeAfterVoice)

        coordinator.onVoicePausedOrEnded()
        assertTrue(musicPlaying)
        assertEquals(1, resumeCount)
        assertFalse(coordinator.resumeAfterVoice)
    }

    @Test
    fun voiceStartWhenMusicAlreadyPausedKeepsMusicPausedAfterVoiceEnds() {
        var musicPlaying = false
        var pauseCount = 0
        var resumeCount = 0
        val coordinator = AudioFocusCoordinator(
            isMusicPlaying = { musicPlaying },
            pauseMusic = { pauseCount++; musicPlaying = false },
            resumeMusic = { resumeCount++; musicPlaying = true },
        )

        coordinator.onVoiceStarted()
        assertEquals(0, pauseCount)
        assertFalse(coordinator.resumeAfterVoice)

        coordinator.onVoicePausedOrEnded()
        assertEquals(0, resumeCount)
        assertFalse(musicPlaying)
    }

    @Test
    fun startingMusicManuallyStopsActiveVoiceAndClearsResumeFlag() {
        var musicPlaying = true
        var voiceStopped = 0
        val coordinator = AudioFocusCoordinator(
            isMusicPlaying = { musicPlaying },
            pauseMusic = { musicPlaying = false },
            resumeMusic = { musicPlaying = true },
            stopVoice = { voiceStopped++ },
        )

        coordinator.onVoiceStarted()
        assertTrue(coordinator.voiceActive)
        assertTrue(coordinator.resumeAfterVoice)

        coordinator.onMusicStarted()
        assertEquals(1, voiceStopped)
        assertFalse(coordinator.voiceActive)
        assertFalse(coordinator.resumeAfterVoice)
    }
}
