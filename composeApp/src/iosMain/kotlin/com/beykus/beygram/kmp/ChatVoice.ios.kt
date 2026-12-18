@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** VoiceSession retains ownership of consent/revocation, duration limits and listened receipts.
 * Only explicit user playback activates the same native transport used by the music deck.
 */
@Composable internal actual fun rememberChatVoicePlayer(): ChatVoicePlayer? {
    val host = appleAudioHost?.takeIf { it.supportsVoice() } ?: return null
    return remember(host) { AppleChatVoice(host.makeOutput()) }
}

internal class AppleChatVoice(private val output: AppleAudioOutput) : ChatVoicePlayer {
    override suspend fun load(bytes: ByteArray) {
        clear()
        require(bytes.size in 1..VOICE_LIMIT)
        check(output.prepareBytes(bytes.appleAudioData(), voice = true)) { "Invalid iOS voice input" }
        // Check a finite decoded duration before authorizing any audio. The Telegram duration is
        // advisory, and the same two-minute policy applies on iOS as on Desktop and Android.
        withTimeout(12_000) {
            while (true) {
                check(!output.hasFailed()) { "Unsupported voice format" }
                val duration = output.durationMs()
                if (duration > 0) { require(duration <= VOICE_MAX_SECONDS * 1000L); break }
                delay(45)
            }
        }
    }

    override fun resume() = output.startAudio()
    override fun pause() = output.pauseAudio()
    override fun snapshot(): VoiceSnapshot {
        check(!output.hasFailed()) { "iOS voice transport failed" }
        return VoiceSnapshot(output.positionMs(), output.durationMs(), output.isPlaying(), output.isWaiting())
    }
    override fun clear() = output.closeAudio()
}
