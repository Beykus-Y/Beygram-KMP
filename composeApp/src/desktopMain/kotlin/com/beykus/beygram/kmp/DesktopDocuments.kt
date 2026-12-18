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
    override suspend fun choose(): LocalDocument? = suspendCancellableCoroutine { continuation ->
        EventQueue.invokeLater {
            if (!continuation.isActive) return@invokeLater
            val parent = runCatching { owner() }.getOrNull()
            val dialog = FileDialog(parent, "Выберите файл для вложения", FileDialog.LOAD)
            try {
                dialog.isMultipleMode = false
                dialog.isVisible = true
                val file = dialog.files.singleOrNull()?.let { File(it.absolutePath) }
                if (file != null) {
                    require(file.isFile && file.canRead())
                    if (file.length() <= 0) throw DocumentSelectionException(DocumentError.Empty)
                    if (file.length() > 32L * 1024 * 1024) throw DocumentSelectionException(DocumentError.TooLarge)
                }
                continuation.resume(file?.let { LocalDocument(it.absolutePath,it.name) })
            } catch (e: Exception) { continuation.resumeWithException(e) }
            finally { dialog.dispose() }
        }
    }
}
