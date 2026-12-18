package com.beykus.beygram.kmp.voicerecorder

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Capped, in-process Opus encoding. No external process, network or WAV fallback. */
internal fun encodePcmToVoiceFile(
    pcmBytes: ByteArray,
    sampleRate: Int,
    outputDir: File,
): EncodedVoiceFile? {
    if (sampleRate !in setOf(16_000, 48_000) || pcmBytes.size !in 2..sampleRate * 2 * MAX_VOICE_SECONDS ||
        pcmBytes.size % 2 != 0) return null
    if (!outputDir.mkdirs() && !outputDir.isDirectory) return null
    val session = File(outputDir, UUID.randomUUID().toString())
    if (!session.mkdir()) return null
    val target = File(session, "voice-note.ogg")
    return try {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        val enc = OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_VOIP)
        enc.bitrate = 32_000
        val scale = 48_000 / sampleRate
        val preSkip = enc.lookahead * scale
        val end = pcmBytes.size / 2L * scale + preSkip
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray()).put(1).put(1).putShort(preSkip.toShort())
            .putInt(sampleRate).putShort(0).put(0).array()
        val vendor = "BeyGram".toByteArray()
        val tags = ByteBuffer.allocate(16 + vendor.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusTags".toByteArray()).putInt(vendor.size).put(vendor).putInt(0).array()
        val serial = UUID.randomUUID().hashCode()
        target.outputStream().buffered().use { out ->
            writeOpusPage(out, head, serial, 0, 0L, 2)
            writeOpusPage(out, tags, serial, 1, 0L, 0)
            val frame = ShortArray(sampleRate / 50)
            val packet = ByteArray(1275)
            var cursor = 0
            var page = 2
            while (cursor.toLong() * scale < end) {
                check(!Thread.currentThread().isInterrupted && System.nanoTime() - deadline < 0)
                for (i in frame.indices) {
                    val j = (cursor+i)*2
                    frame[i] = if (j+1 < pcmBytes.size) ((pcmBytes[j].toInt() and 255) or
                        (pcmBytes[j+1].toInt() shl 8)).toShort() else 0
                }
                val n = enc.encode(frame, 0, frame.size, packet, 0, packet.size)
                check(n in 1..packet.size)
                cursor += frame.size
                val at = cursor.toLong() * scale
                writeOpusPage(out, packet.copyOf(n), serial, page++, minOf(end, at), if (at >= end) 4 else 0)
            }
        }
        check(target.length() in 1L..MAX_VOICE_BYTES.toLong())
        EncodedVoiceFile(target, "audio/ogg")
    } catch (e: Exception) {
        target.delete()
        session.delete()
        null
    }
}

private fun writeOpusPage(out: OutputStream, packet: ByteArray, serial: Int, index: Int, granule: Long, flags: Int) {
    val segments = packet.size / 255 + 1
    val page = ByteBuffer.allocate(27 + segments + packet.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("OggS".toByteArray()).put(0).put(flags.toByte()).putLong(granule)
        .putInt(serial).putInt(index).putInt(0).put(segments.toByte())
    repeat(segments - 1) { page.put(255.toByte()) }
    val raw = page.put((packet.size % 255).toByte()).put(packet).array()
    var crc = 0
    for (byte in raw) {
        crc = crc xor ((byte.toInt() and 255) shl 24)
        repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
    }
    page.putInt(22, crc)
    out.write(raw)
}
