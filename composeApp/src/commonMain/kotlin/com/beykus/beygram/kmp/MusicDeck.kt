package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import io.ktor.client.engine.HttpClientEngine
import kotlin.math.*

/** Common runtime playback contract. Positions are sampled from the real backend, never a UI clock. */
internal sealed interface MusicMedia {
    data object Demo : MusicMedia
    class Local(val ref: String, val artworkSource: LocalTrackArtworkSource? = null) : MusicMedia
    class Stream(
        val url: String,
        val hls: Boolean,
        val headers: Map<String, String> = emptyMap(),
        val trackId: String = "",
        /** True for a 30-second SNIP/preview-only stream: an early end is expected, not a drop. */
        val previewOnly: Boolean = false,
    ) : MusicMedia { override fun toString() = "Catalog stream" }
}
internal data class DeckState(
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val starting: Boolean = false,
    val endedNaturally: Boolean = false,
    val earlyEof: Boolean = false,
    val endReason: String? = null,
)

/**
 * Returns true when a stream terminates noticeably before the known track duration,
 * indicating a truncated/dropped stream rather than natural playback completion.
 */
internal fun isEarlyStreamEof(
    positionMs: Long,
    durationMs: Long,
    previewOnly: Boolean = false,
    lastEofPositionMs: Long? = null,
): Boolean {
    if (previewOnly) return false
    if (durationMs <= 2_000L) return false
    if (lastEofPositionMs != null && kotlin.math.abs(positionMs - lastEofPositionMs) < 1_000L) return false
    // Short tracks get a tighter tolerance so a 6s drop of an 8s track is still detected.
    val tolerance = minOf(3_000L, (durationMs * 0.15).toLong().coerceAtLeast(500L))
    return positionMs < durationMs - tolerance
}
internal interface MusicDeck {
    val supportsCatalogStreams: Boolean
    val supportsSeek: Boolean get() = false
    val supportsVolume: Boolean get() = false
    suspend fun load(media: MusicMedia)
    fun resume()
    fun pause()
    fun snapshot(): DeckState
    fun clear()
    suspend fun seekTo(positionMs: Long): Boolean = false
    fun setVolume(volume: Float) {}
}
internal expect fun newMusicHttpEngine(): HttpClientEngine?
@Composable internal expect fun rememberMusicDeck(): MusicDeck?
@Composable internal expect fun rememberAudioPicker(onAudio: (String, MusicMedia.Local) -> Unit): (() -> Unit)?

/** An original, generated six-note chime; no third-party sample or network request.
 * Low-volume PCM WAV plays through the exact same native path as a user's selected file. */
internal fun afterglowWav(): ByteArray {
    val rate = 16000
    val count = rate * 12
    val samples = ByteArray(44 + count * 2)
    fun ascii(i: Int, s: String) { s.encodeToByteArray().copyInto(samples,i) }
    fun little(i: Int, n: Int, bytes: Int) { repeat(bytes) { samples[i+it] = (n ushr (8*it)).toByte() } }
    ascii(0,"RIFF"); little(4,samples.size-8,4); ascii(8,"WAVE"); ascii(12,"fmt "); little(16,16,4)
    little(20,1,2); little(22,1,2); little(24,rate,4); little(28,rate*2,4)
    little(32,2,2); little(34,16,2); ascii(36,"data"); little(40,count*2,4)
    val notes = doubleArrayOf(261.63, 329.63, 392.00, 493.88, 440.00, 392.00)
    for (i in 0 until count) {
        val t = i.toDouble()/rate
        val beat = t/0.5
        val part = beat-floor(beat)
        val env = minOf(part*32,1.0)*exp(-4*part)*minOf(1.0,(1-part)*30,(12-t)*3)
        val phase = 2*PI*notes[beat.toInt()%notes.size]*part*0.5
        little(44+i*2, ((sin(phase) + 0.16*sin(phase*2))*env*3200).toInt(), 2)
    }
    return samples
}
