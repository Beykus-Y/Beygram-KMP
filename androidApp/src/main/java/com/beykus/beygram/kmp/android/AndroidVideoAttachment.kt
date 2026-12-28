package com.beykus.beygram.kmp.android

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.compose.ui.graphics.asImageBitmap
import com.beykus.beygram.kmp.DocumentError
import com.beykus.beygram.kmp.DocumentSelectionException
import com.beykus.beygram.kmp.LocalVideo
import com.beykus.beygram.kmp.validAttachmentVideo
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val MAX_VIDEO_BYTES = 32L * 1024 * 1024
private const val MAX_INDEX_BYTES = 16L * 1024 * 1024

/**
 * Bound and check top-level box layout and the traversed track data-reference
 * boxes before the platform parser sees the private selected copy; reject fragmented
 * layouts and external data references. An early moov box before mdat is only a
 * streaming hint, as in the original, not validation of every sample table or frame.
 */
private fun mp4FastStart(file: RandomAccessFile): Boolean {
    data class Box(val type: String, val start: Long, val payload: Long, val end: Long)
    var visited = 0
    fun children(start: Long, end: Long, limit: Int = 20_000): List<Box> {
        val result = mutableListOf<Box>()
        var pos = start
        while (pos < end) {
            require(++visited <= 20_000 && result.size < limit && end - pos >= 8)
            file.seek(pos)
            val short = file.readInt().toLong() and 0xFFFF_FFFFL
            val bytes = ByteArray(4)
            file.readFully(bytes)
            val type = String(bytes, Charsets.US_ASCII)
            val header = if (short == 1L) 16L else 8L
            val size = when (short) {
                1L -> { require(end - pos >= 16); file.readLong() }
                0L -> end - pos
                else -> short
            }
            require(size >= header && size <= end - pos)
            result += Box(type, pos, pos + header, pos + size)
            pos += size
        }
        return result
    }
    fun child(parent: Box, type: String): Box =
        children(parent.payload, parent.end).single { it.type == type }
    val top = children(0, file.length(), 512)
    val ftyp = top.single { it.type == "ftyp" }
    require(ftyp.end - ftyp.payload >= 8 && (ftyp.end - ftyp.payload) % 4 == 0L)
    // QuickTime is deliberately not a Telegram video-message container.
    file.seek(ftyp.payload)
    require(file.readInt() != 0x71742020) // "qt  "
    val moov = top.single { it.type == "moov" }
    require(moov.end - moov.payload in 1L..MAX_INDEX_BYTES && top.none { it.type == "moof" })
    val media = top.filter { it.type == "mdat" }
    require(media.isNotEmpty() && media.all { it.end > it.payload })
    val tracks = children(moov.payload, moov.end).filter { it.type == "trak" }
    require(tracks.isNotEmpty() && tracks.size <= 32)
    for (track in tracks) {
        val dinf = child(child(child(track, "mdia"), "minf"), "dinf")
        val dref = child(dinf, "dref")
        require(dref.end - dref.payload >= 8)
        file.seek(dref.payload)
        require(file.readInt() == 0) // FullBox version and flags
        val count = file.readInt()
        require(count in 1..32)
        val references = children(dref.payload + 8, dref.end, 32)
        require(references.size == count)
        for (reference in references) {
            // Self-contained URL entry has only the FullBox flags (=1). An
            // alias, external URL/location or unknown entry is not trusted.
            require(reference.type == "url " && reference.end - reference.payload == 4L)
            file.seek(reference.payload)
            require(file.readInt() == 1)
        }
    }
    return moov.start < media.first().start
}

private fun fingerprint(file: File, expectedSize: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { source ->
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            total += count
            require(total <= expectedSize)
            digest.update(buffer, 0, count)
        }
        require(total == expectedSize)
    }
    return digest.digest()
}

/**
 * Original Android VideoImportPolicy and OutgoingMediaImporter:
 * MPEG4 container with AVC only, actual rotation-aware size, duration rounded
 * up, bounded representative frame. No conversion/re-encoding; unsupported
 * inputs require the user's explicit File choice.
 */
internal fun prepareAndroidVideo(source: File): LocalVideo {
    try {
        val size = source.length()
        val canonical = source.canonicalFile
        val modified = source.lastModified()
        require(canonical == File(checkNotNull(source.parentFile).canonicalFile, source.name) &&
            source.isFile && size in 1L..MAX_VIDEO_BYTES)
        val proof = fingerprint(source, size)
        val result = RandomAccessFile(source, "r").use { local ->
            require(local.length() == size)
            val fastStart = mp4FastStart(local)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(local.fd, 0L, size)
                require(extractor.trackCount in 1..32)
                var videos = 0
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/")) {
                        videos++
                        require(mime == MediaFormat.MIMETYPE_VIDEO_AVC)
                    }
                }
                // Do not guess which of several tracks TDLib will display.
                require(videos == 1)
            } finally { extractor.release() }
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(local.fd, 0L, size)
                require(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "video/mp4")
                var width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: error("No width")
                var height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: error("No height")
                val rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                require(rotation in setOf(0, 90, 180, 270))
                if (rotation == 90 || rotation == 270) { val old = width; width = height; height = old }
                val durationMs = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("No duration")
                require(durationMs in 1L..86_400_000L)
                val seconds = ((durationMs + 999L) / 1000L).toInt()
                require(validAttachmentVideo(width, height, seconds, size))
                val scale = (maxOf(width, height) / 320.0).coerceAtLeast(1.0)
                val tw = (width / scale).roundToInt().coerceAtLeast(1)
                val th = (height / scale).roundToInt().coerceAtLeast(1)
                // Request a bounded scaled output, not a full-resolution fallback.
                // The platform decoder may still need native source-sized buffers;
                // this dimension/byte bound is not a hard native memory/time limit.
                // When unavailable show the real video duration and a generic tile.
                val frame = runCatching {
                    metadata.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                }.getOrNull()
                val preview = frame?.let {
                    if (it.width in 1..320 && it.height in 1..320) it.asImageBitmap()
                    else { it.recycle(); null }
                }
                LocalVideo(width, height, seconds, fastStart, size, preview, source.absolutePath, stillValid = {
                    withContext(Dispatchers.IO) {
                        source.canonicalFile == canonical && source.isFile && source.length() == size &&
                            source.lastModified() == modified && fingerprint(source, size).contentEquals(proof)
                    }
                })
            } finally { metadata.release() }
        }
        require(source.canonicalFile == canonical && source.length() == size && source.lastModified() == modified &&
            fingerprint(source, size).contentEquals(proof))
        return result
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw DocumentSelectionException(DocumentError.UnsupportedVideo)
    }
}
