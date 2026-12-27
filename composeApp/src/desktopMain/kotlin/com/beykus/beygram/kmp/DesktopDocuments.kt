package com.beykus.beygram.kmp

import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import org.jetbrains.skia.Image
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Native file dialog owned by the app window so it never opens behind the main frame. */
internal class DesktopDocuments(private val outbox: DesktopAttachmentOutbox, private val owner: () -> Frame? = { null }) : DocumentChooser {
    suspend fun restore(gateway: TdGateway) = outbox.restore(gateway)
    override suspend fun choose(): LocalDocument? = pick(multiple = false, photos = false).singleOrNull()

    override suspend fun chooseMany(): List<LocalDocument> = pick(multiple = true, photos = false)
    override val supportsPhotos = true
    override suspend fun choosePhotos(): List<LocalDocument> = pick(multiple = true, photos = true)

    private suspend fun pick(multiple: Boolean, photos: Boolean): List<LocalDocument> {
        val selected = suspendCancellableCoroutine<List<File>> { continuation ->
        EventQueue.invokeLater {
            if (!continuation.isActive) return@invokeLater
            val parent = runCatching { owner() }.getOrNull()
            val dialog = FileDialog(parent,
                if (photos) "Выберите фото (JPEG/PNG)" else if (multiple) "Выберите файлы для вложения" else "Выберите файл для вложения", FileDialog.LOAD)
            continuation.invokeOnCancellation { EventQueue.invokeLater { dialog.dispose() } }
            try {
                dialog.isMultipleMode = multiple
                if (photos) dialog.setFilenameFilter { _, name ->
                    name.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg")
                }
                dialog.isVisible = true
                if (!continuation.isActive) return@invokeLater
                continuation.resume(dialog.files.toList())
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(e)
            } finally { dialog.dispose() }
        }
        }
        // Decode the bounded thumbnail off the AWT/Compose event thread.
        return outbox.stage(selected, photos)
    }
}


/** Validate the native selection as one ordered batch; never remove user-owned input files. */
internal fun validateDesktopDocuments(selection: List<File>, photos: Boolean = false): List<LocalDocument> {
    val files = selection.map { File(it.absolutePath) }.distinctBy { it.absolutePath }
    if (files.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
    return files.map { file ->
        require(file.isFile && file.canRead())
        if (file.length() <= 0) throw DocumentSelectionException(DocumentError.Empty)
        if (file.length() > 32L * 1024 * 1024) throw DocumentSelectionException(DocumentError.TooLarge)
        val size = file.length()
        val photo = if (photos) validatedDesktopPhoto(file) ?: throw DocumentSelectionException(DocumentError.UnsupportedPhoto) else null
        LocalDocument(file.absolutePath, file.name, sizeBytes = size, photo = photo)
    }
}

/** ImageIO's actual decoder selects format from bytes, not extension or MIME supplied by the file picker.
 * Bound source dimensions/bytes before decoding a subsampled thumbnail, and recheck identity at send.
 */
internal fun validatedDesktopPhoto(file: File): LocalPhoto? = runCatching {
    val canonical = file.canonicalFile
    require(file.isFile && file.canRead())
    val size = file.length()
    val modified = file.lastModified()
    require(size in 1L..(10L * 1024 * 1024))
    val digest = attachmentPhotoDigest(file, size)
    val stream = checkNotNull(ImageIO.createImageInputStream(file))
    stream.use { input ->
        val readers = ImageIO.getImageReaders(input)
        require(readers.hasNext())
        val reader = readers.next()
        try {
            require(reader.formatName.lowercase() in setOf("png", "jpeg", "jpg"))
            reader.input = input
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            require(validAttachmentPhoto(width, height, size))
            val factor = ((maxOf(width, height) + 319) / 320).coerceAtLeast(1)
            val params = reader.defaultReadParam.apply { setSourceSubsampling(factor, factor, 0, 0) }
            val thumb = reader.read(0, params)
            val bytes = ByteArrayOutputStream().use { out ->
                require(ImageIO.write(thumb, "png", out))
                out.toByteArray()
            }
            val preview = Image.makeFromEncoded(bytes).use { it.toComposeImageBitmap() }
            require(file.canonicalFile == canonical && file.length() == size && file.lastModified() == modified &&
                attachmentPhotoDigest(file, size).contentEquals(digest))
            LocalPhoto(width, height, preview, stillValid = {
                withContext(Dispatchers.IO) {
                    file.isFile && file.canRead() && file.canonicalFile == canonical &&
                        file.length() == size && file.lastModified() == modified &&
                        attachmentPhotoDigest(file, size).contentEquals(digest)
                }
            })
        } finally { reader.dispose() }
    }
}.getOrNull()

/** Bounded proof that preview and selected photo input refer to the same bytes. */
private fun attachmentPhotoDigest(file: File, expectedSize: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= expectedSize)
            digest.update(buffer, 0, n)
        }
        require(total == expectedSize)
    }
    return digest.digest()
}
