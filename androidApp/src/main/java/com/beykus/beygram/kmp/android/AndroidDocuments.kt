package com.beykus.beygram.kmp.android

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.DocumentChooser
import com.beykus.beygram.kmp.DocumentError
import com.beykus.beygram.kmp.DocumentSelectionException
import com.beykus.beygram.kmp.LocalDocument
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

private class Choice { var current: CompletableDeferred<Uri?>? = null }

@Composable
internal fun rememberDocuments(context: Context): DocumentChooser {
    val choice = remember { Choice() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = choice.current
        choice.current = null
        request?.complete(uri)
    }
    return remember(launcher,context) {
        DocumentChooser {
            check(choice.current == null) { "A document picker is already open" }
            val request = CompletableDeferred<Uri?>()
            choice.current = request
            try { launcher.launch(arrayOf("*/*")) }
            catch (e: Exception) { choice.current = null; throw e }
            val uri = request.await() ?: return@DocumentChooser null
            stageDocument(context,uri)
        }
    }
}

private val copyMutex = Mutex()
private const val MAX_DOCUMENT = 32L * 1024 * 1024
private const val MAX_OUTBOX = 128L * 1024 * 1024

/** Grant is from the user's pick only. Copy into our private, bounded cache for TDLib's asynchronous read. */
private suspend fun stageDocument(context: Context, uri: Uri): LocalDocument = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    copyMutex.withLock {
        val source = context.contentResolver
        val providerName = source.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val name = providerName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }.trim().take(120)
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Document"
        val root = File(context.cacheDir,"kmp-outbox")
        if (!root.isDirectory && !root.mkdir()) throw IOException("Could not create outbox")
        val allowed = (MAX_OUTBOX - root.walkTopDown().filter(File::isFile).sumOf(File::length)).coerceAtMost(MAX_DOCUMENT)
        if (allowed < 1) throw DocumentSelectionException(DocumentError.OutboxFull)
        val folder = File(root,UUID.randomUUID().toString())
        if (!folder.mkdir()) throw IOException("Could not open staging directory")
        try {
            val target = File(folder,name)
            val input = source.openInputStream(uri) ?: throw IOException("Document is not readable")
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
            LocalDocument(target.absolutePath,name) { folder.deleteRecursively() }
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }
}
