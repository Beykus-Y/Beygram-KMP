package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.skia.Image
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.IIOImage
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The account registry already owns the parent of TDLib. Never stage in the
 * user-picked directory: TDLib may read asynchronously after the picker closes.
 * Only private snapshots and UUID folders belong to this outbox.
 */
internal class DesktopAttachmentOutbox(private val accountHome: Path) {
    private val lock = Mutex()
    private val maxFile = 32L * 1024 * 1024
    private val maxOutbox = 128L * 1024 * 1024
    private val folderPattern = Regex("attachment-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val markerName = ".beygram-staged-v1"
    private val markerBody = "BeyGram KMP attachment snapshot"
    private val ioLock = Any()
    private val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

    private fun directDirectory(path: Path, parent: Path): Boolean =
        Files.isDirectory(path, NOFOLLOW_LINKS) && !Files.isSymbolicLink(path) &&
            path.toRealPath() == parent.toRealPath().resolve(path.fileName)

    private fun privateDirectory(path: Path) {
        if (Files.getFileStore(path.parent).supportsFileAttributeView("posix")) Files.createDirectory(path, permissions)
        else Files.createDirectory(path)
    }

    private fun root(create: Boolean): Path {
        require(Files.isDirectory(accountHome, NOFOLLOW_LINKS) && !Files.isSymbolicLink(accountHome))
        val root = accountHome.resolve("kmp-outbox")
        if (Files.notExists(root, NOFOLLOW_LINKS)) {
            if (!create) return root
            privateDirectory(root)
        }
        require(directDirectory(root, accountHome))
        return root
    }

    private fun ownedFolder(root: Path, folder: Path): Boolean {
        if (!folderPattern.matches(folder.fileName.toString()) || !directDirectory(folder, root)) return false
        val marker = folder.resolve(markerName)
        return ownedFile(folder, marker) && Files.size(marker) == markerBody.length.toLong() &&
            Files.newInputStream(marker, READ, NOFOLLOW_LINKS).use { it.readNBytes(64) }.decodeToString() == markerBody
    }

    private fun ownedFile(parent: Path, file: Path): Boolean =
        Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == parent.toRealPath().resolve(file.fileName)

    /** Refuse unexpected entries instead of deleting a user file placed in this directory.
     * The only writable payload directory is content/ with one selected snapshot.
     */
    private fun checkedTree(folder: Path): List<Path> {
        val all = mutableListOf<Path>()
        Files.walk(folder, 2).use { paths ->
            paths.forEach { path ->
                all.add(path)
                require(all.size <= 16)
                if (path != folder) {
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        require(path.parent == folder && path.fileName.toString() == "content" && directDirectory(path, folder))
                    } else {
                        require(ownedFile(path.parent, path))
                        if (path.parent == folder) {
                            val name = path.fileName.toString()
                            require(name in setOf(markerName, "attempted", "receipt", "photo.png", "photo.jpg") ||
                                name.startsWith(".receipt-") && name.endsWith(".tmp"))
                        } else require(path.parent == folder.resolve("content"))
                    }
                }
            }
        }
        require(all.count { it.parent == folder.resolve("content") } <= 1)
        return all
    }

    private fun sizeAndCount(root: Path): Pair<Long, Int> = synchronized(ioLock) {
        var size = 0L
        var count = 0
        Files.newDirectoryStream(root).use { dirs ->
            for (folder in dirs) {
                require(ownedFolder(root, folder)) { "Unowned attachment folder" }
                count++
                require(count <= 64)
                for (path in checkedTree(folder)) if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    size += Files.size(path)
                    require(size <= maxOutbox)
                }
            }
        }
        size to count
    }

    private fun erase(root: Path, folder: Path): Unit = synchronized(ioLock) {
        if (ownedFolder(root, folder)) {
            checkedTree(folder).sortedWith(compareByDescending<Path> { it.nameCount }).forEach { Files.deleteIfExists(it) }
        }
        Unit
    }

    private fun localDocument(root: Path, folder: Path, content: Path, photo: LocalPhoto? = null): LocalDocument {
        val attempted = folder.resolve("attempted")
        val receipt = folder.resolve("receipt")
        return LocalDocument(content.toString(), content.fileName.toString(),
            started = { synchronized(ioLock) {
                require(ownedFolder(root, folder) && ownedFile(content.parent, content))
                Files.writeString(attempted, "submitted", CREATE_NEW, WRITE, NOFOLLOW_LINKS)
                Unit
            } },
            acceptedOwner = { owner, chat, message -> synchronized(ioLock) {
                require(owner > 0 && chat != 0L && message > 0 && ownedFolder(root, folder))
                val temp = Files.createTempFile(folder, ".receipt-", ".tmp")
                try {
                    Files.writeString(temp, "v2 $owner $chat $message", WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
                    try { Files.move(temp, receipt, ATOMIC_MOVE, REPLACE_EXISTING) }
                    catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temp, receipt, REPLACE_EXISTING) }
                } finally { Files.deleteIfExists(temp) }
                Unit
            } },
            rejected = { synchronized(ioLock) {
                require(ownedFolder(root, folder))
                Files.deleteIfExists(attempted)
                Unit
            } },
            discardCopy = { erase(root, folder) },
            sizeBytes = Files.size(content),
            photo = photo,
        )
    }

    suspend fun stage(selection: List<java.io.File>, photos: Boolean): List<LocalDocument> {
        val sources = selection.map { it.absoluteFile }.distinctBy { it.path }
        if (sources.isEmpty()) return emptyList()
        if (sources.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
        val staged = mutableListOf<LocalDocument>()
        try {
            withContext(Dispatchers.IO) {
                lock.withLock {
                    val root = root(create = true)
                    for (file in sources) {
                        currentCoroutineContext().ensureActive()
                        val (used, count) = sizeAndCount(root)
                        if (count >= 64 || used >= maxOutbox) throw DocumentSelectionException(DocumentError.OutboxFull)
                        val selected = file.toPath().toRealPath()
                        require(Files.isRegularFile(selected, NOFOLLOW_LINKS))
                        val sourceSize = Files.size(selected)
                        if (sourceSize <= 0L) throw DocumentSelectionException(DocumentError.Empty)
                        val allowed = (maxOutbox - used - 512L).coerceAtMost(maxFile)
                        if (allowed <= 0L) throw DocumentSelectionException(DocumentError.OutboxFull)
                        if (sourceSize > allowed) throw DocumentSelectionException(
                            if (sourceSize > maxFile) DocumentError.TooLarge else DocumentError.OutboxFull)
                        val folder = root.resolve("attachment-" + UUID.randomUUID())
                        privateDirectory(folder)
                        try { Files.writeString(folder.resolve(markerName), markerBody, CREATE_NEW, WRITE, NOFOLLOW_LINKS) }
                        catch (e: Exception) { Files.deleteIfExists(folder.resolve(markerName)); Files.deleteIfExists(folder); throw e }
                        try {
                            val contentRoot = folder.resolve("content")
                            privateDirectory(contentRoot)
                            val name = file.name.filterNot { it.isISOControl() || it == '/' || it == '\\' }.trim()
                                .take(120).takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Документ"
                            val target = contentRoot.resolve(name)
                            var total = 0L
                            Files.newInputStream(selected, READ, NOFOLLOW_LINKS).use { input ->
                                Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                                    val buffer = ByteArray(32 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        total += n
                                        if (total > allowed) throw DocumentSelectionException(
                                            if (allowed == maxFile) DocumentError.TooLarge else DocumentError.OutboxFull)
                                        output.write(buffer, 0, n)
                                    }
                                }
                            }
                            if (total == 0L) throw DocumentSelectionException(DocumentError.Empty)
                            val photo = if (photos) prepareDesktopPhoto(target, folder, maxOutbox - used - total - 512L) else null
                            staged += localDocument(root, folder, target, photo)
                        } catch (e: Exception) {
                            erase(root, folder)
                            throw e
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            return staged.toList()
        } catch (e: Exception) {
            // Covers cancellation at the IO/UI return boundary as well as a bad
            // later selection. No caller receives a half-owned picker batch.
            withContext(NonCancellable + Dispatchers.IO) { staged.forEach { runCatching { it.discardUnsubmittedCopy() } } }
            throw e
        }
    }

    private data class Receipt(val owner: Long, val chat: Long, val message: Long, val document: LocalDocument)

    /** Restore exact owner-bound pending native leases; unknown/attempted files are
     * never pruned by age. Only abandoned, unattempted private snapshots expire.
     */
    suspend fun restore(gateway: TdGateway) {
        val pending = withContext(Dispatchers.IO) {
            lock.withLock {
                val root = root(create = false)
                if (Files.notExists(root, NOFOLLOW_LINKS)) return@withLock emptyList<Receipt>()
                val now = System.currentTimeMillis()
                Files.newDirectoryStream(root).use { dirs ->
                    dirs.mapNotNull { folder ->
                        if (!ownedFolder(root, folder)) return@mapNotNull null
                        // Do not touch a private folder if unexpected files were placed inside.
                        if (runCatching { checkedTree(folder) }.isFailure) return@mapNotNull null
                        val receipt = folder.resolve("receipt")
                        val attempted = folder.resolve("attempted")
                        if (Files.notExists(receipt, NOFOLLOW_LINKS) && Files.notExists(attempted, NOFOLLOW_LINKS) &&
                            now - Files.getLastModifiedTime(folder, NOFOLLOW_LINKS).toMillis() > 24L * 60 * 60 * 1000) {
                            erase(root, folder)
                            return@mapNotNull null
                        }
                        if (!ownedFile(folder, receipt) || Files.size(receipt) !in 1L..96L) return@mapNotNull null
                        val parts = Files.newInputStream(receipt, READ, NOFOLLOW_LINKS).use { it.readNBytes(97) }
                            .decodeToString().trim().split(' ')
                        if (parts.size != 4 || parts[0] != "v2") return@mapNotNull null
                        val owner = parts[1].toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
                        val chat = parts[2].toLongOrNull()?.takeIf { it != 0L } ?: return@mapNotNull null
                        val message = parts[3].toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
                        val content = folder.resolve("content")
                        if (!directDirectory(content, folder)) return@mapNotNull null
                        val file = Files.newDirectoryStream(content).use { files -> files.singleOrNull() }
                            ?.takeIf { ownedFile(content, it) } ?: return@mapNotNull null
                        Receipt(owner, chat, message, localDocument(root, folder, file))
                    }
                }
            }
        }
        for (r in pending) gateway.restoreDocument(r.owner, r.chat, r.message, r.document)
    }
}

private fun drawPhoto(image: BufferedImage, width: Int, height: Int, imageWidth: Int, imageHeight: Int,
    alpha: Boolean): BufferedImage = BufferedImage(width, height,
    if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB).also { target ->
    target.createGraphics().let { g ->
        try {
            if (!alpha) { g.color = Color.WHITE; g.fillRect(0, 0, width, height) }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(image, (width - imageWidth) / 2, (height - imageHeight) / 2, imageWidth, imageHeight, null)
        } finally { g.dispose() }
    }
}

/** Original Android MediaLimits: aspect 20:1, side 2560, alpha PNG otherwise JPEG88.
 * Extra source bound prevents decompression bombs; subsampling limits temporary decoded pixels.
 * The selected original snapshot is retained independently for the explicit File choice.
 */
private fun prepareDesktopPhoto(source: Path, folder: Path, available: Long): LocalPhoto {
    val limit = available.coerceAtMost(10L * 1024 * 1024)
    if (limit <= 0L) throw DocumentSelectionException(DocumentError.OutboxFull)
    try {
        val stream = checkNotNull(ImageIO.createImageInputStream(source.toFile()))
        val normalized = stream.use { input ->
            val readers = ImageIO.getImageReaders(input)
            require(readers.hasNext())
            val reader = readers.next()
            try {
                require(reader.formatName.lowercase() in setOf("png", "jpeg", "jpg"))
                reader.input = input
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                require(width in 1..16_384 && height in 1..16_384 && width.toLong() * height <= 64_000_000L)
                val scale = (maxOf(width, height) / 2560.0).coerceAtLeast(1.0)
                val w = (width / scale).roundToInt().coerceAtLeast(1)
                val h = (height / scale).roundToInt().coerceAtLeast(1)
                val paddedW = maxOf(w, ceil(h / 20.0).toInt())
                val paddedH = maxOf(h, ceil(w / 20.0).toInt())
                val factor = (maxOf(width, height) / 2560).coerceAtLeast(1)
                val params = reader.defaultReadParam.apply { setSourceSubsampling(factor, factor, 0, 0) }
                val sampled = reader.read(0, params)
                try { drawPhoto(sampled, paddedW, paddedH, w, h, sampled.colorModel.hasAlpha()) }
                finally { sampled.flush() }
            } finally { reader.dispose() }
        }
        try {
            val alpha = normalized.colorModel.hasAlpha()
            val format = if (alpha) "png" else "jpeg"
            val target = folder.resolve(if (alpha) "photo.png" else "photo.jpg")
            val writer = ImageIO.getImageWritersByFormatName(format).next()
            try {
                Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { file ->
                    val bounded = object : OutputStream() {
                        var count = 0L
                        override fun write(b: Int) { require(++count <= limit); file.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            count += len
                            require(count <= limit)
                            file.write(b, off, len)
                        }
                    }
                    MemoryCacheImageOutputStream(bounded).use { imageOut ->
                        writer.output = imageOut
                        val params = writer.defaultWriteParam
                        if (!alpha) {
                            params.compressionMode = ImageWriteParam.MODE_EXPLICIT
                            params.compressionQuality = 0.88f
                        }
                        writer.write(null, IIOImage(normalized, null, null), params)
                    }
                }
            } finally { writer.dispose() }
            val size = Files.size(target)
            require(validAttachmentPhoto(normalized.width, normalized.height, size))
            val thumbScale = (maxOf(normalized.width, normalized.height) / 320.0).coerceAtLeast(1.0)
            val tw = (normalized.width / thumbScale).roundToInt().coerceAtLeast(1)
            val th = (normalized.height / thumbScale).roundToInt().coerceAtLeast(1)
            val thumb = drawPhoto(normalized, tw, th, tw, th, alpha)
            val bytes = try { ByteArrayOutputStream().use { out -> require(ImageIO.write(thumb, "png", out)); out.toByteArray() } }
                finally { thumb.flush() }
            val preview = Image.makeFromEncoded(bytes).use { it.toComposeImageBitmap() }
            val digest = Files.newInputStream(target, READ, NOFOLLOW_LINKS).use { input ->
                MessageDigest.getInstance("SHA-256").digest(input.readNBytes((10 * 1024 * 1024) + 1))
            }
            return LocalPhoto(normalized.width, normalized.height, preview, stillValid = {
                withContext(Dispatchers.IO) {
                    Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.size(target) == size &&
                        target.toRealPath() == folder.toRealPath().resolve(target.fileName) &&
                        Files.newInputStream(target, READ, NOFOLLOW_LINKS).use { input ->
                            MessageDigest.getInstance("SHA-256").digest(input.readNBytes((10 * 1024 * 1024) + 1)).contentEquals(digest)
                        }
                }
            }, nativePath = target.toString(), sizeBytes = size)
        } finally { normalized.flush() }
    } catch (e: DocumentSelectionException) { throw e }
    catch (_: Exception) { throw DocumentSelectionException(DocumentError.UnsupportedPhoto) }
}
