package com.beykus.beygram.kmp.ui.stickers

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

private const val GZIP_MAGIC_0 = 0x1F
private const val GZIP_MAGIC_1 = 0x8B

actual suspend fun decodeWebpSticker(bytes: ByteArray): DecodedSticker? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (!isValidStickerDimensions(bounds.outWidth, bounds.outHeight)) return@withContext null
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
    DecodedSticker.StaticImage(bmp.asImageBitmap())
}

actual suspend fun decompressTgsBytes(bytes: ByteArray): String? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    val isGzip = bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == GZIP_MAGIC_0 &&
        (bytes[1].toInt() and 0xFF) == GZIP_MAGIC_1
    if (!isGzip) {
        if (bytes.size > MAX_TGS_JSON_BYTES) return@withContext null
        return@withContext bytes.decodeToString()
    }
    GZIPInputStream(bytes.inputStream()).use { gzip ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val read = gzip.read(buf)
            if (read < 0) break
            if (out.size() + read > MAX_TGS_JSON_BYTES) return@withContext null
            out.write(buf, 0, read)
        }
        out.toByteArray().decodeToString()
    }
}
