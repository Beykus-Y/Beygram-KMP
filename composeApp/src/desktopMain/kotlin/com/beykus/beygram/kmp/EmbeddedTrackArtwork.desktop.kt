package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.toComposeImageBitmap
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Paths
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.skia.Image

internal actual fun telegramEmbeddedArtworkSource(
    root: String, preparedRef: String, byteLimit: Int, allowed: () -> Boolean,
): LocalTrackArtworkSource? = desktopFileArtworkSource(root, preparedRef, byteLimit.toLong(), allowed)

/** Only the actual system picker may opt a local file into this path. */
internal fun desktopPickedArtworkSource(file: File): LocalTrackArtworkSource =
    desktopFileArtworkSource(null, file.absolutePath, Long.MAX_VALUE) { true }

private fun desktopFileArtworkSource(
    root: String?, path: String, byteLimit: Long, allowed: () -> Boolean,
): LocalTrackArtworkSource = LocalTrackArtworkSource {
    try {
        val ctx = currentCoroutineContext()
        fun current(): Boolean { ctx.ensureActive(); return allowed() }
        if (!current()) return@LocalTrackArtworkSource null
        val target = Paths.get(path).toAbsolutePath().normalize()
        val account = root?.let { Paths.get(it).toRealPath() }
        fun checked(): BasicFileAttributes {
            require(current() && (account == null || (target != account && target.startsWith(account))))
            // Revalidate the canonical prepared name before opening, not an arbitrary message path.
            require(target.toRealPath() == target)
            if (account != null) require(Paths.get(root!!).toRealPath() == account)
            return Files.readAttributes(target, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                require(it.isRegularFile && it.size() in 1..byteLimit)
            }
        }
        fun same(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
            before.size() == after.size() && before.lastModifiedTime() == after.lastModifiedTime() &&
                before.fileKey() == after.fileKey()
        val before = checked()
        val picture = FileChannel.open(target, READ, NOFOLLOW_LINKS).use { channel ->
            require(same(before, checked()) && channel.size() == before.size())
            val extracted = readEmbeddedId3Picture(before.size()) { offset, dest ->
                if (!current() || offset < 0 || dest.size.toLong() > before.size() - offset) false
                else {
                    val buffer = ByteBuffer.wrap(dest)
                    var position = offset
                    var ok = true
                    while (buffer.hasRemaining()) {
                        if (!current()) { ok = false; break }
                        val n = channel.read(buffer, position)
                        if (n <= 0) { ok = false; break }
                        position += n
                    }
                    ok && current()
                }
            }
            require(channel.size() == before.size() && same(before, checked()))
            extracted
        } ?: return@LocalTrackArtworkSource null
        if (!current()) return@LocalTrackArtworkSource null
        // Query actual format/dimensions without a raster decode; reject oversized
        // payloads before Skia. No temp files, network or external picture URLs.
        val dimensions = MemoryCacheImageInputStream(ByteArrayInputStream(picture.bytes)).use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) return@LocalTrackArtworkSource null
            val reader = readers.next()
            try {
                val format = reader.formatName.lowercase()
                require(if (picture.mime == "image/png") format == "png" else format in setOf("jpeg", "jpg"))
                reader.setInput(input, true, true)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                require(validEmbeddedArtworkSize(width, height))
                width to height
            } finally { reader.dispose() }
        }
        if (!current() || !same(before, checked())) return@LocalTrackArtworkSource null
        Image.makeFromEncoded(picture.bytes).use { decoded ->
            if (decoded.width != dimensions.first || decoded.height != dimensions.second || !current() ||
                !same(before, checked())) null
            else decoded.toComposeImageBitmap().takeIf { current() }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
