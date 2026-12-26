package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image

// Skiko's Managed resources expose close() on both JVM and Kotlin/Native, but are
// not AutoCloseable on Native. Keep decoder/data lifetimes explicit.
actual suspend fun decodeWebpSticker(bytes: ByteArray): DecodedSticker? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    val data = Data.makeFromBytes(bytes)
    try {
        val codec = Codec.makeFromData(data)
        try {
            if (!isValidStickerDimensions(codec.width, codec.height)) return@withContext null
            val count = codec.frameCount
            val bitmap = Bitmap()
            try {
                if (!bitmap.allocN32Pixels(codec.width, codec.height)) return@withContext null
                if (count <= 1) {
                    codec.readPixels(bitmap, 0)
                    DecodedSticker.StaticImage(stickerFrame(bitmap))
                } else {
                    val capped = count.coerceAtMost(MAX_ANIMATED_WEBP_FRAMES)
                    val frames = ArrayList<ImageBitmap>(capped)
                    val durations = ArrayList<Int>(capped)
                    for (i in 0 until capped) {
                        codec.readPixels(bitmap, i)
                        frames.add(stickerFrame(bitmap))
                        val dur = codec.getFrameInfo(i).duration.let { if (it <= 0) 40 else it }
                        durations.add(dur)
                    }
                    if (frames.isEmpty()) null
                    else if (frames.size == 1) DecodedSticker.StaticImage(frames.first())
                    else DecodedSticker.AnimatedFrames(frames, durations)
                }
            } finally {
                bitmap.close()
            }
        } finally {
            codec.close()
        }
    } finally {
        data.close()
    }
}

private fun stickerFrame(bitmap: Bitmap): ImageBitmap {
    val image = Image.makeFromBitmap(bitmap)
    return try {
        image.toComposeImageBitmap()
    } catch (e: Throwable) {
        image.close()
        throw e
    }
}
