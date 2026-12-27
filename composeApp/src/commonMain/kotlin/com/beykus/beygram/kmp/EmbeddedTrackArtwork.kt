package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.ImageBitmap

/** An opaque, already-authorized local source, never a path inferred from a catalog row. */
internal fun interface LocalTrackArtworkSource {
    suspend fun load(): ImageBitmap?
}

/** Created only when TDLib's existing explicit playback preparation checked the file/grant. */
internal expect fun telegramEmbeddedArtworkSource(
    root: String, preparedRef: String, byteLimit: Int, allowed: () -> Boolean,
): LocalTrackArtworkSource?

internal data class EmbeddedPicture(val mime: String, val bytes: ByteArray)

internal const val MAX_ID3_ARTWORK_TAG_BYTES = 32 * 1024 * 1024
internal const val MAX_ID3_ARTWORK_FRAME_BYTES = 8 * 1024 * 1024
internal const val MAX_ID3_ARTWORK_FRAMES = 4096

/** Original TrackArtwork's ID3v2.3/v2.4 APIC fallback, with explicit work/size limits.
 * Only header reads and the first APIC body; other frames are skipped by absolute offset.
 * Reject unsupported tag/frame transformations rather than reading a wrong payload.
 * The caller owns a single already-authorized open file and each read is guarded.
 */
internal fun readEmbeddedId3Picture(
    fileSize: Long,
    readAt: (offset: Long, target: ByteArray) -> Boolean,
): EmbeddedPicture? {
    if (fileSize < 20) return null
    val tag = ByteArray(10)
    if (!readAt(0, tag) || tag[0] != 73.toByte() || tag[1] != 68.toByte() || tag[2] != 51.toByte()) return null
    val version = tag[3].toInt() and 255
    if (version !in 3..4 || tag[5] != 0.toByte()) return null // unsync, extended header, footer etc.
    fun int32(bytes: ByteArray, offset: Int, syncsafe: Boolean): Long {
        var result = 0L
        repeat(4) { i ->
            val part = bytes[offset + i].toInt() and 255
            if (syncsafe && part > 127) return -1
            result = (result shl (if (syncsafe) 7 else 8)) or part.toLong()
        }
        return result
    }
    val total = int32(tag, 6, true)
    if (total !in 10L..MAX_ID3_ARTWORK_TAG_BYTES.toLong() || total + 10L > fileSize) return null
    val end = total + 10L
    val frame = ByteArray(10)
    var pos = 10L
    repeat(MAX_ID3_ARTWORK_FRAMES) {
        if (end - pos < 10 || !readAt(pos, frame)) return null
        if ((0..3).any { (frame[it].toInt() and 255) !in 65..90 && (frame[it].toInt() and 255) !in 48..57 }) return null
        val size = int32(frame, 4, version == 4)
        pos += 10L
        if (size <= 0L || size > end - pos) return null
        if (frame[0] == 65.toByte() && frame[1] == 80.toByte() && frame[2] == 73.toByte() && frame[3] == 67.toByte()) {
            if (frame[8] != 0.toByte() || frame[9] != 0.toByte() || size !in 8L..MAX_ID3_ARTWORK_FRAME_BYTES.toLong()) return null
            val body = ByteArray(size.toInt())
            if (!readAt(pos, body)) return null
            return embeddedPicture(body)
        }
        pos += size
    }
    return null
}

private fun embeddedPicture(frame: ByteArray): EmbeddedPicture? {
    val encoding = frame[0].toInt() and 255
    if (encoding !in 0..3) return null
    var pos = 1
    // APIC external URL ("-->") is never an image here; only actual PNG/JPEG bytes.
    while (pos < frame.size && pos <= 32 && frame[pos] != 0.toByte()) pos++
    if (pos > 32 || pos + 2 >= frame.size) return null
    val mime = frame.copyOfRange(1, pos).decodeToString().lowercase()
    if (mime != "image/jpeg" && mime != "image/png") return null
    if ((frame[pos + 1].toInt() and 255) !in 0..20) return null
    pos += 2
    val unit = if (encoding == 1 || encoding == 2) 2 else 1
    var terminated = false
    while (pos + unit <= frame.size) {
        val zero = frame[pos] == 0.toByte() && (unit == 1 || frame[pos + 1] == 0.toByte())
        pos += unit
        if (zero) { terminated = true; break }
    }
    if (!terminated || pos >= frame.size) return null
    val picture = frame.copyOfRange(pos, frame.size)
    val signatureMatches = when (mime) {
        "image/png" -> picture.size >= 24 && picture.take(8) == listOf(-119,80,78,71,13,10,26,10).map(Int::toByte)
        else -> picture.size >= 4 && picture[0] == 255.toByte() && picture[1] == 216.toByte()
    }
    return if (signatureMatches) EmbeddedPicture(mime, picture) else null
}

/** Cap advertised source pixels before the platform decoder allocates a raster.
 * This is not a hard memory/time limit of the native decoder itself.
 */
internal fun validEmbeddedArtworkSize(width: Int, height: Int): Boolean =
    width in 1..2048 && height in 1..2048 && width.toLong() * height <= 4_194_304L
