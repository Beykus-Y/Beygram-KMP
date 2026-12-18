package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToInt

data class RecordedVoiceNote(
    val path: String,
    val fileName: String = "voice-note.ogg",
    val mimeType: String = "audio/ogg",
    val durationSeconds: Int,
    val waveform: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecordedVoiceNote) return false
        return path == other.path &&
            fileName == other.fileName &&
            mimeType == other.mimeType &&
            durationSeconds == other.durationSeconds &&
            (waveform contentEquals other.waveform)
    }

    override fun hashCode(): Int {
        var result = path.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + durationSeconds
        result = 31 * result + waveform.contentHashCode()
        return result
    }
}

/**
 * Quantizes amplitude samples into 100 5-bit values (0..31) packed into 63 bytes,
 * matching TDLib's `InputVoiceNote.waveform` specification 1-to-1 with BeyGram.
 */
fun packTdLibWaveform(source: List<Int>): ByteArray {
    if (source.isEmpty()) return byteArrayOf()
    val count = 100
    val maximum = source.maxOrNull()?.coerceAtLeast(1) ?: 1
    val values = List(count) { index ->
        val start = index * source.size / count
        val end = ((index + 1) * source.size / count).coerceAtLeast(start + 1).coerceAtMost(source.size)
        val peak = source.subList(start, end).maxOrNull() ?: 0
        ((peak.toDouble() / maximum * 31.0).roundToInt()).coerceIn(0, 31)
    }
    val output = ByteArray((count * 5 + 7) / 8)
    values.forEachIndexed { index, value ->
        val bit = index * 5
        val bits = value shl (bit % 8)
        output[bit / 8] = (output[bit / 8].toInt() or bits).toByte()
        if (bit % 8 > 3) {
            output[bit / 8 + 1] = (output[bit / 8 + 1].toInt() or (value shr (8 - bit % 8))).toByte()
        }
    }
    return output
}

/** Unpacks a 5-bit TDLib waveform into normalized 0f..1f bars for preview/testing. */
fun unpackTdLibWaveform(waveform: ByteArray): List<Float> {
    if (waveform.isEmpty()) return emptyList()
    val count = (waveform.size * 8) / 5
    return List(count.coerceAtMost(100)) { index ->
        val bit = index * 5
        val byteIndex = bit / 8
        val shift = bit % 8
        val low = (waveform[byteIndex].toInt() and 0xFF) ushr shift
        val high = if (shift > 3 && byteIndex + 1 < waveform.size) {
            (waveform[byteIndex + 1].toInt() and 0xFF) shl (8 - shift)
        } else 0
        val value = (low or high) and 0x1F
        value / 31f
    }
}

/**
 * Isolated gateway contract for sending recorded voice messages via TDLib `InputMessageVoiceNote`.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface VoiceRecorderGateway {
    /** Recorder files must be owned by this TDLib account. */
    val voiceAccountRoot: String? get() = null
    suspend fun sendVoiceNote(
        chatId: Long,
        voiceNote: RecordedVoiceNote,
        caption: String = "",
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Voice notes unavailable"))
}

expect class PlatformAudioNoteRecorder {
    val active: Boolean
    val locked: Boolean
    val canceling: Boolean
    val elapsedMs: Long
    val liveAmplitudes: List<Float>

    fun press()
    fun onDrag(cancelNow: Boolean)
    fun lock()
    fun release(cancel: Boolean)
    fun finishLocked()
    fun discardLocked()
    fun dispose()
}

@Composable
expect fun rememberPlatformVoiceRecorder(
    accountRoot: String,
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder

@Composable
expect fun rememberMicrophonePermissionState(): Pair<Boolean, () -> Unit>

internal const val MAX_VOICE_SECONDS = 120
internal const val MAX_VOICE_BYTES = 4 * 1024 * 1024
internal expect fun ownedOpusDraft(root: String, path: String): Boolean
internal expect fun discardOwnedDraft(root: String, path: String)

internal fun voiceRouteRoot(account: String, chatId: Long) = "$account/voice-routes/$chatId"
internal class VoiceSubmissionUnknown : Exception("Submission status unknown; check the chat before recording again")

internal expect val supportsVoiceCapture: Boolean
