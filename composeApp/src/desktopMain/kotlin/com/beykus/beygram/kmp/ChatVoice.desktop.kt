package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import io.github.jaredmdobson.concentus.OpusDecoder
import java.io.ByteArrayOutputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@Composable internal actual fun rememberChatVoicePlayer(): ChatVoicePlayer? =
    remember { DesktopChatVoice() }

internal class DesktopChatVoice: ChatVoicePlayer {
    private var clip: Clip? = null
    private var requested: TimeMark? = null
    private var ended = false

    override suspend fun load(bytes: ByteArray) {
        clear()
        val decoded = withContext(Dispatchers.Default) { decodeOggVoice(bytes) }
        var candidate: Clip? = null
        try {
            withContext(Dispatchers.IO) {
                val line = AudioSystem.getClip().also { candidate = it }
                line.open(AudioFormat(48000f,16,decoded.channels,true,false),decoded.pcm,0,decoded.pcm.size)
            }
            clip = candidate
            candidate = null
        } finally { candidate?.close() }
    }
    override fun resume(): Boolean {
        val line = clip ?: return false
        if (ended || line.framePosition >= line.frameLength) {
            line.framePosition = 0
            ended = false
        }
        requested = TimeSource.Monotonic.markNow()
        line.start()
        return true
    }
    override fun pause() { requested = null; clip?.stop() }
    override fun snapshot(): VoiceSnapshot {
        val line = checkNotNull(clip)
        val position = line.microsecondPosition / 1000L
        val duration = line.microsecondLength / 1000L
        val running = line.isRunning
        val frameEnded = line.framePosition >= line.frameLength && duration > 0L
        if (frameEnded) ended = true
        if (running || ended || frameEnded) requested = null
        check(requested?.elapsedNow()?.inWholeMilliseconds?.let { it < 4000 } != false) { "Audio mixer did not start" }
        return VoiceSnapshot(
            if (ended) duration else position,
            duration,
            running,
            requested != null,
            ended = ended,
        )
    }
    override fun clear() { requested = null; ended = false; clip?.close(); clip = null }
}

internal data class VoicePcm(val channels: Int, val pcm: ByteArray)

/** Ogg Opus mapping family 0 (mono/stereo). Bounded single stream; ignore and never log metadata.
 * RFC 7845: skip codec pre-roll and respect end trimming in the final granule.
 */
internal suspend fun decodeOggVoice(bytes: ByteArray): VoicePcm {
    require(bytes.size in 1..VOICE_LIMIT)
    val context = currentCoroutineContext()
    val pcm = ByteArrayOutputStream()
    val packet = ByteArrayOutputStream()
    var serial = 0L
    var seq = 0L
    var index = 0
    var count = 0
    var channels = 0
    var preSkip = 0
    var frames = 0
    var eos = false
    var granule = 0L
    var decoder: OpusDecoder? = null
    val scratch = ShortArray(5760 * 2)
    val maxFrames = VOICE_MAX_SECONDS * 48_000
    fun u(i: Int) = bytes[i].toInt() and 0xff
    fun ByteArray.le(i:Int,n:Int): Long = (0 until n).fold(0L) { v,k -> v or ((this[i+k].toLong() and 255L) shl (k*8)) }
    fun ByteArray.header(magic: String): Boolean = size >= magic.length && magic.indices.all { this[it] == magic[it].code.toByte() }
    while (index < bytes.size) {
        context.ensureActive()
        require(!eos && bytes.size - index >= 27 && bytes.copyOfRange(index,index+4).header("OggS") && u(index+4) == 0)
        val flags = u(index+5)
        val pageSerial = bytes.le(index+14,4)
        val page = bytes.le(index+18,4)
        if (seq == 0L) { require(flags and 2 != 0); serial = pageSerial }
        else require(flags and 2 == 0)
        require(pageSerial == serial && page == seq++ && (flags and 1 != 0) == (packet.size() > 0))
        val table = u(index+26)
        val start = index+27
        require(table > 0 && start + table <= bytes.size)
        var at = start+table
        for (i in start until start+table) {
            val n = u(i)
            val limit = if (count < 2) 65536 else 8192
            require(at+n <= bytes.size && packet.size()+n <= limit)
            packet.write(bytes,at,n)
            at += n
            if (n == 255) continue
            val data = packet.toByteArray()
            packet.reset()
            when (count++) {
                0 -> {
                    require(data.size == 19 && data.header("OpusHead") && data[8].toInt() in 1..15 && data[18].toInt() == 0)
                    channels = data[9].toInt()
                    require(channels in 1..2)
                    preSkip = data.le(10,2).toInt()
                    decoder = OpusDecoder(48_000,channels).also { it.setGain(data.le(16,2).toShort().toInt()) }
                }
                1 -> require(data.header("OpusTags"))
                else -> {
                    context.ensureActive()
                    require(data.isNotEmpty())
                    val decoded = checkNotNull(decoder).decode(data,0,data.size,scratch,0,5760,false)
                    require(decoded in 1..5760 && frames + decoded <= maxFrames + preSkip + 5760)
                    val from = (preSkip - frames).coerceIn(0,decoded)
                    for (s in from * channels until decoded * channels) {
                        val sample = scratch[s].toInt()
                        pcm.write(sample and 255); pcm.write(sample shr 8 and 255)
                    }
                    frames += decoded
                }
            }
        }
        eos = flags and 4 != 0
        if (eos) granule = bytes.le(index+6,8)
        index = at
    }
    val audible = granule - preSkip
    require(eos && packet.size() == 0 && count > 2 && granule <= frames && audible in 1..maxFrames.toLong())
    val length = audible.toInt() * 2 * channels
    return VoicePcm(channels,pcm.toByteArray().let { if (it.size == length) it else it.copyOf(length) })
}
