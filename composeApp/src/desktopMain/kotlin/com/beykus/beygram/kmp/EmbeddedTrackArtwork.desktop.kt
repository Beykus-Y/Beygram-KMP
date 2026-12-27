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
): LocalTrackArtworkSource? = desktopFileArtworkSource(root, preparedRef, byteLimit.toLong(), allowed = allowed)

private fun sameArtworkFile(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    before.isRegularFile && after.isRegularFile && before.size() == after.size() &&
        before.lastModifiedTime() == after.lastModifiedTime() && before.fileKey() == after.fileKey()

/** Only the actual system picker may opt a local file into this path.
 * The selected ordinary file can legitimately have a Windows short-name or
 * parent alias. Resolve it once here, using that same canonical name for
 * playback and artwork, never allowing a symlink leaf. A lookup failure keeps
 * the existing playback behavior with no artwork capability.
 */
internal fun desktopPickedMusicMedia(file: File): MusicMedia.Local {
    val selected = file.absoluteFile
    val fallback = MusicMedia.Local(selected.path)
    return try {
        val raw = selected.toPath().toAbsolutePath()
        val before = Files.readAttributes(raw, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!before.isRegularFile || before.size() <= 0L) return fallback
        val target = raw.toRealPath()
        val canonical = Files.readAttributes(target, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val after = Files.readAttributes(raw, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!sameArtworkFile(before, canonical) || !sameArtworkFile(before, after) ||
            raw.toRealPath() != target || !Files.isSameFile(raw, target)) return fallback
        MusicMedia.Local(target.toString(), desktopFileArtworkSource(
            root = null, path = target.toString(), byteLimit = before.size(), selectedAttributes = canonical,
            allowed = { true },
        ))
    } catch (_: Exception) { fallback }
}

private fun desktopFileArtworkSource(
    root: String?, path: String, byteLimit: Long, selectedAttributes: BasicFileAttributes? = null,
    allowed: () -> Boolean,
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
        val before = checked()
        if (selectedAttributes != null && !sameArtworkFile(selectedAttributes, before))
            return@LocalTrackArtworkSource null
        val picture = FileChannel.open(target, READ, NOFOLLOW_LINKS).use { channel ->
            require(sameArtworkFile(before, checked()) && channel.size() == before.size())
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
            require(channel.size() == before.size() && sameArtworkFile(before, checked()))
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
        if (!current() || !sameArtworkFile(before, checked())) return@LocalTrackArtworkSource null
        Image.makeFromEncoded(picture.bytes).use { decoded ->
            if (decoded.width != dimensions.first || decoded.height != dimensions.second || !current() ||
                !sameArtworkFile(before, checked())) null
            else decoded.toComposeImageBitmap().takeIf { current() }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
