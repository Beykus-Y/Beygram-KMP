package com.beykus.beygram.kmp.android

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Canvas
import android.graphics.Color
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.asImageBitmap
import com.beykus.beygram.kmp.LocalPhoto
import com.beykus.beygram.kmp.LocalVideo
import com.beykus.beygram.kmp.validAttachmentPhoto
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.DocumentChooser
import com.beykus.beygram.kmp.DocumentError
import com.beykus.beygram.kmp.DocumentSelectionException
import com.beykus.beygram.kmp.LocalDocument
import com.beykus.beygram.kmp.MAX_PENDING_DOCUMENTS
import com.beykus.beygram.kmp.TdGateway
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private class Choice { var current: CompletableDeferred<List<Uri>>? = null }

@Composable
internal fun rememberDocuments(context: Context, accountHome: File = context.noBackupFilesDir): DocumentChooser {
    val appContext = remember(context) { context.applicationContext }
    val choice = remember { Choice() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val request = choice.current
        choice.current = null
        request?.complete(uris)
    }
    val visual = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PENDING_DOCUMENTS)) { uris ->
        val request = choice.current
        choice.current = null
        request?.complete(uris)
    }
    return remember(launcher, visual, appContext,accountHome) {
        object : DocumentChooser {
            override suspend fun choose(): LocalDocument? = chooseMany().let { selected ->
                if (selected.size > 1) {
                    selected.forEach { it.discardUnsubmittedCopy() }
                    throw DocumentSelectionException(DocumentError.TooMany)
                }
                selected.singleOrNull()
            }

            override val supportsPhotos = true
            override val supportsVideos = true
            override suspend fun chooseMany(): List<LocalDocument> = choose(photos = false)
            override suspend fun choosePhotos(): List<LocalDocument> = choose(photos = true)
            override suspend fun chooseVisualMedia(): List<LocalDocument> = choose(photos = true, allowVideo = true)

            private suspend fun choose(photos: Boolean, allowVideo: Boolean = false): List<LocalDocument> {
                check(choice.current == null) { "Выбор документа уже открыт" }
                val request = CompletableDeferred<List<Uri>>()
                choice.current = request
                try {
                    if (photos) visual.launch(PickVisualMediaRequest(
                        if (allowVideo) ActivityResultContracts.PickVisualMedia.ImageAndVideo
                        else ActivityResultContracts.PickVisualMedia.ImageOnly
                    ))
                    else launcher.launch(arrayOf("*/*"))
                }
                catch (e: Exception) { choice.current = null; throw e }
                // A cancelled owner leaves this request reserved until Android delivers its
                // result; it can never be mistaken for the next chat's chooser result.
                val uris = request.await().distinct()
                if (uris.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
                val staged = mutableListOf<LocalDocument>()
                try {
                    // Preserve Android's returned URI order, and transfer ownership only after
                    // the entire batch has been safely staged. The callback also covers prompt
                    // cancellation at the IO→UI dispatcher boundary.
                    for (uri in uris) {
                        currentCoroutineContext().ensureActive()
                        stageDocument(appContext, accountHome, uri, photos, allowVideo) { staged += it }
                    }
                    currentCoroutineContext().ensureActive()
                    return staged.toList()
                } catch (e: Exception) {
                    staged.forEach { runCatching { it.discardUnsubmittedCopy() } }
                    throw e
                }
            }
        }
    }
}

private val copyMutex = Mutex()
private const val MAX_DOCUMENT = 32L * 1024 * 1024
private const val MAX_OUTBOX = 128L * 1024 * 1024

/** Slot homes are verified by the registry. Never scan/delete an aliased outbox
 * or follow a foreign account's staged document. Primary path is unchanged. */
private fun directOwnedChild(parent: File, child: File): Boolean =
    child.canonicalFile == File(parent.canonicalFile,child.name)

private fun accountOutbox(accountHome: File, create: Boolean): File {
    require(accountHome.isDirectory)
    val root = File(accountHome,"kmp-outbox")
    require(directOwnedChild(accountHome,root))
    if (create && !root.isDirectory && !root.mkdir()) throw IOException("Не удалось создать исходящий каталог")
    if (root.exists()) require(root.isDirectory)
    return root
}

private fun unaliasedTree(root: File): Boolean {
    var directoriesValid = true
    val filesValid = root.walkTopDown().onEnter { folder ->
        val allowed = folder == root || directOwnedChild(checkNotNull(folder.parentFile),folder)
        if (!allowed) directoriesValid = false
        allowed
    }.all { file -> file == root || directOwnedChild(checkNotNull(file.parentFile),file) }
    return directoriesValid && filesValid
}

/** Grant is from the user's pick only. Copy into our private, bounded cache for TDLib's asynchronous read. */
private suspend fun stageDocument(
    context: Context, accountHome: File, uri: Uri, photos: Boolean, allowVideo: Boolean, staged: (LocalDocument) -> Unit,
): LocalDocument = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    copyMutex.withLock {
        val source = context.contentResolver
        val providerName = source.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val name = providerName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }.trim().take(120)
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Документ"
        val root = accountOutbox(accountHome,create = true)
        require(unaliasedTree(root)) { "Исходящий каталог содержит недопустимый путь" }
        if (root.listFiles().orEmpty().size >= 64) throw DocumentSelectionException(DocumentError.OutboxFull)
        val allowed = (MAX_OUTBOX - root.walkTopDown().filter(File::isFile).sumOf(File::length)).coerceAtMost(MAX_DOCUMENT)
        if (allowed < 1) throw DocumentSelectionException(DocumentError.OutboxFull)
        val folder = File(root,UUID.randomUUID().toString())
        if (!folder.mkdir()) throw IOException("Не удалось открыть каталог подготовки документа")
        try {
            val content = File(folder,"content")
            if (!content.mkdir()) throw IOException("Не удалось открыть каталог подготовки документа")
            val target = File(content,name)
            val input = source.openInputStream(uri) ?: throw IOException("Документ недоступен для чтения")
            var total = 0L
            input.use { read ->
                target.outputStream().use { write ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = read.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > allowed) throw DocumentSelectionException(
                            if (allowed == MAX_DOCUMENT) DocumentError.TooLarge else DocumentError.OutboxFull)
                        write.write(buffer,0,n)
                    }
                }
            }
            if (total == 0L) throw DocumentSelectionException(DocumentError.Empty)
            val remaining = MAX_OUTBOX - root.walkTopDown().filter(File::isFile).sumOf(File::length) - 512L
            prepareAndroidAttachment(folder, target, remaining, photos, allowVideo).also(staged)
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }
}

/**
 * The picker has already copied this file into its private folder. Keeping the
 * actual visual/file preparation in one entry point lets the Android fixture
 * exercise the same photo-only and combined visual imports without a live picker.
 */
internal fun prepareAndroidAttachment(
    folder: File, target: File, remaining: Long, photos: Boolean, allowVideo: Boolean,
): LocalDocument {
    val isPhoto = photos && (!allowVideo || hasSupportedPhotoFormat(target))
    val photo = if (isPhoto) prepareAndroidPhoto(target, folder, remaining) else null
    // A visual pick must never be silently downgraded to a document.
    val video = if (photos && allowVideo && !isPhoto) prepareAndroidVideo(target) else null
    return ownedDocument(folder, target, photo, video)
}

private fun ownedDocument(folder: File, content: File, photo: LocalPhoto? = null, video: LocalVideo? = null): LocalDocument {
    val attempted = File(folder,"attempted")
    val receipt = File(folder,"receipt")
    return LocalDocument(content.absolutePath, content.name,
        started = { attempted.writeText("submitted") },
        acceptedOwner = { owner, chat, message ->
            val temp = File(folder,"receipt.tmp")
            temp.writeText("v2 $owner $chat $message")
            if (!temp.renameTo(receipt)) throw IOException("Не удалось сохранить отметку отправленного документа")
        },
        rejected = { attempted.delete() },
        discardCopy = { folder.deleteRecursively() },
        sizeBytes = content.length(),
        photo = photo,
        video = video,
    )
}

private data class OwnedReceipt(val owner: Long,val chat: Long,val message: Long,val document: LocalDocument)

/** Restore only app-owned staged files. Never prune any attempted/unknown/pending upload by age. */
internal suspend fun restoreOwnedDocuments(context: Context, gateway: TdGateway, accountHome: File = context.noBackupFilesDir) = withContext(Dispatchers.IO) {
    val retention = 24L * 60 * 60 * 1000
    val now = System.currentTimeMillis()
    val root = accountOutbox(accountHome,create = false)
    val pending = copyMutex.withLock {
        root.listFiles().orEmpty().mapNotNull { folder ->
            if (!folder.isDirectory || !directOwnedChild(root,folder) || !unaliasedTree(folder)) return@mapNotNull null
            val receipt = File(folder,"receipt")
            val attempted = File(folder,"attempted")
            if (!attempted.exists() && !receipt.exists() && now - folder.lastModified() > retention) {
                folder.deleteRecursively()
                return@mapNotNull null
            }
            if (!receipt.isFile || receipt.length() !in 1L..96L) return@mapNotNull null
            val parts = runCatching { receipt.readText().trim().split(' ') }.getOrNull() ?: return@mapNotNull null
            // Legacy receipts have no verified user identity. Retain them without restoring/deleting.
            if (parts.size != 4 || parts[0] != "v2") return@mapNotNull null
            val owner = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val chat = parts[2].toLongOrNull() ?: return@mapNotNull null
            val message = parts[3].toLongOrNull() ?: return@mapNotNull null
            val content = File(folder,"content").listFiles()?.singleOrNull()?.takeIf { it.isFile }
                ?: return@mapNotNull null
            OwnedReceipt(owner,chat,message,ownedDocument(folder,content))
        }
    }
    for ((owner,chat,message,document) in pending) gateway.restoreDocument(owner,chat,message,document)
}

private fun hasSupportedPhotoFormat(file: File): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    return bounds.outMimeType in setOf("image/jpeg", "image/png")
}

/** Source-confirmed Android OutgoingMediaImporter normalization: exact bounded
 * target size, software decode, 20:1 padding, preserve alpha PNG otherwise JPEG88.
 * Original selected bytes stay in content/ for the explicit File choice.
 */
private fun prepareAndroidPhoto(file: File, folder: File, available: Long): LocalPhoto {
    val limit = available.coerceAtMost(10L * 1024 * 1024)
    if (limit <= 0L) throw DocumentSelectionException(DocumentError.OutboxFull)
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outMimeType in setOf("image/jpeg", "image/png"))
        require(bounds.outWidth in 1..16_384 && bounds.outHeight in 1..16_384 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 64_000_000L)
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = (maxOf(info.size.width, info.size.height) / 2560.0).coerceAtLeast(1.0)
            decoder.setTargetSize((info.size.width / scale).roundToInt().coerceAtLeast(1),
                (info.size.height / scale).roundToInt().coerceAtLeast(1))
        }
        try {
            val alpha = decoded.hasAlpha() && bounds.outMimeType == "image/png"
            val width = maxOf(decoded.width, ceil(decoded.height / 20.0).toInt())
            val height = maxOf(decoded.height, ceil(decoded.width / 20.0).toInt())
            val normalized = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                Canvas(normalized).apply {
                    drawColor(if (alpha) Color.TRANSPARENT else Color.WHITE)
                    drawBitmap(decoded, (width - decoded.width) / 2f, (height - decoded.height) / 2f, null)
                }
                val output = File(folder, if (alpha) "photo.png" else "photo.jpg")
                output.outputStream().use { fileOut ->
                    val bounded = object : OutputStream() {
                        var count = 0L
                        override fun write(b: Int) { require(++count <= limit); fileOut.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            count += len
                            require(count <= limit)
                            fileOut.write(b, off, len)
                        }
                    }
                    check(normalized.compress(if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, bounded))
                }
                val size = output.length()
                val modified = output.lastModified()
                require(validAttachmentPhoto(width, height, size))
                val scale = (maxOf(width, height) / 320.0).coerceAtLeast(1.0)
                val thumb = Bitmap.createScaledBitmap(normalized, (width / scale).roundToInt().coerceAtLeast(1),
                    (height / scale).roundToInt().coerceAtLeast(1), true)
                // createScaledBitmap may return the same Bitmap when input already
                // fits 320 px; the preview must retain its own pixels after cleanup.
                val preview = if (thumb === normalized) checkNotNull(thumb.copy(Bitmap.Config.ARGB_8888, false)) else thumb
                return LocalPhoto(width, height, preview.asImageBitmap(), stillValid = {
                    withContext(Dispatchers.IO) {
                        directOwnedChild(folder, output) && output.isFile && output.length() == size && output.lastModified() == modified
                    }
                }, nativePath = output.absolutePath, sizeBytes = size)
            } finally { normalized.recycle() }
        } finally { decoded.recycle() }
    } catch (e: DocumentSelectionException) { throw e }
    catch (_: Exception) { throw DocumentSelectionException(DocumentError.UnsupportedPhoto) }
}
