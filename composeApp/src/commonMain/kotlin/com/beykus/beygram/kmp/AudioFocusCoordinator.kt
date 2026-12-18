package com.beykus.beygram.kmp

/**
 * Coordinates audio focus between Contour A (in-chat voice/video notes) and Contour B
 * (background music: Yandex Music, SoundCloud, local files).
 *
 * - Starting a voice/video note pauses background music and records [resumeAfterVoice] = true
 *   only when music was actively playing.
 * - Ending, pausing, or closing the voice/video note automatically resumes background music
 *   from the exact same position if [resumeAfterVoice] is true.
 * - If music was already paused before the voice note started, it stays paused afterwards.
 */
internal class AudioFocusCoordinator(
    private val isMusicPlaying: () -> Boolean,
    private val pauseMusic: () -> Unit,
    private val resumeMusic: () -> Unit,
    private val stopVoice: () -> Unit = {},
) {
    var resumeAfterVoice: Boolean = false
        private set
    var voiceActive: Boolean = false
        private set

    fun onVoiceStarted() {
        if (!voiceActive) {
            voiceActive = true
            if (isMusicPlaying()) {
                resumeAfterVoice = true
                pauseMusic()
            }
        }
    }

    fun onVoicePausedOrEnded() {
        if (!voiceActive) return
        voiceActive = false
        if (resumeAfterVoice) {
            resumeAfterVoice = false
            resumeMusic()
        }
    }

    fun onMusicStarted() {
        resumeAfterVoice = false
        if (voiceActive) {
            voiceActive = false
            stopVoice()
        }
    }
}
