package com.beykus.beygram.kmp

import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Native file dialog owned by the app window so it never opens behind the main frame. */
internal class DesktopDocuments(private val owner: () -> Frame? = { null }) : DocumentChooser {
    override suspend fun choose(): LocalDocument? = pick(multiple = false).singleOrNull()

    override suspend fun chooseMany(): List<LocalDocument> = pick(multiple = true)

    private suspend fun pick(multiple: Boolean): List<LocalDocument> = suspendCancellableCoroutine { continuation ->
        EventQueue.invokeLater {
            if (!continuation.isActive) return@invokeLater
            val parent = runCatching { owner() }.getOrNull()
            val dialog = FileDialog(parent,
                if (multiple) "Выберите файлы для вложения" else "Выберите файл для вложения", FileDialog.LOAD)
            continuation.invokeOnCancellation { EventQueue.invokeLater { dialog.dispose() } }
            try {
                dialog.isMultipleMode = multiple
                dialog.isVisible = true
                if (!continuation.isActive) return@invokeLater
                val documents = validateDesktopDocuments(dialog.files.toList())
                continuation.resume(documents)
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(e)
            } finally { dialog.dispose() }
        }
    }
}


/** Validate the native selection as one ordered batch; never remove user-owned input files. */
internal fun validateDesktopDocuments(selection: List<File>): List<LocalDocument> {
    val files = selection.map { File(it.absolutePath) }.distinctBy { it.absolutePath }
    if (files.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
    return files.map { file ->
        require(file.isFile && file.canRead())
        if (file.length() <= 0) throw DocumentSelectionException(DocumentError.Empty)
        if (file.length() > 32L * 1024 * 1024) throw DocumentSelectionException(DocumentError.TooLarge)
        LocalDocument(file.absolutePath,file.name)
    }
}
