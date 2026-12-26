package com.beykus.beygram.kmp

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

internal actual val canReadChatMediaFiles = true

internal actual suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray? =
    withContext(Dispatchers.IO) {
        val target = checkedChatMediaFile(accountRoot,path,limit)
        if (!read) return@withContext null
        target.inputStream().use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= limit)
                out.write(buffer, 0, n)
            }
            out.toByteArray().also { require(it.isNotEmpty()) }
        }
    }

private fun checkedChatMediaFile(accountRoot: String,path: String,limit: Int): File {
    require(path.isNotBlank() && limit > 0)
    val root = File(accountRoot).canonicalFile
    val target = File(path).canonicalFile
    require(root.isAbsolute && target.path.startsWith(root.path+File.separator) && target.isFile)
    require(target.length() in 1..limit.toLong())
    return target
}

internal actual val supportsTelegramMusicFiles = true
internal actual suspend fun checkedTelegramMusicPath(root: String,path: String,limit: Int): String? =
    withContext(Dispatchers.IO) { runCatching { android.net.Uri.fromFile(checkedChatMediaFile(root,path,limit)).toString() }.getOrNull() }

internal actual suspend fun decodeChatMedia(image: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
    if (!validChatImageSize(bounds.outWidth, bounds.outHeight)) return@withContext null
    BitmapFactory.decodeByteArray(image, 0, image.size)?.asImageBitmap()
}
