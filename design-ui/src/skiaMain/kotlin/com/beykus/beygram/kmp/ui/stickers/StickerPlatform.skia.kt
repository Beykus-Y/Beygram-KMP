package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image

actual suspend fun decodeWebpSticker(bytes: ByteArray): DecodedSticker? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            if (!isValidStickerDimensions(codec.width, codec.height)) return@withContext null
            val count = codec.frameCount
            if (count <= 1) {
                val bitmap = Bitmap()
                try {
                    if (!bitmap.allocN32Pixels(codec.width, codec.height)) return@withContext null
                    codec.readPixels(bitmap, 0)
                    Image.makeFromBitmap(bitmap).use { img ->
                        DecodedSticker.StaticImage(img.toComposeImageBitmap())
                    }
                } finally {
                    bitmap.close()
                }
            } else {
                val capped = count.coerceAtMost(MAX_ANIMATED_WEBP_FRAMES)
                val frames = ArrayList<ImageBitmap>(capped)
                val durations = ArrayList<Int>(capped)
                val bitmap = Bitmap()
                try {
                    if (!bitmap.allocN32Pixels(codec.width, codec.height)) return@withContext null
                    for (i in 0 until capped) {
                        codec.readPixels(bitmap, i)
                        val frameBitmap = Image.makeFromBitmap(bitmap).use { it.toComposeImageBitmap() }
                        frames.add(frameBitmap)
                        val dur = codec.getFrameInfo(i).duration.let { if (it <= 0) 40 else it }
                        durations.add(dur)
                    }
                } finally {
                    bitmap.close()
                }
                if (frames.isEmpty()) null
                else if (frames.size == 1) DecodedSticker.StaticImage(frames.first())
                else DecodedSticker.AnimatedFrames(frames, durations)
            }
        }
    }
}
