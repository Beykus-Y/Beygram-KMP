package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A file the user explicitly selected, not a URI or path copied from a message or clipboard. */
class LocalDocument(
    internal val path: String,
    val displayName: String,
    private val started: () -> Unit = {},
    private val accepted: (Long, Long) -> Unit = { _, _ -> },
    private val rejected: () -> Unit = {},
    private val discardCopy: () -> Unit = {},
) {
    init { require(path.isNotBlank() && displayName.isNotBlank()) }
    internal fun markSubmission() = started()
    internal fun recordPending(chat: Long, message: Long) = accepted(chat, message)
    internal fun resetSubmission() = rejected()
    fun discardUnsubmittedCopy() = discardCopy()
    override fun toString(): String = "LocalDocument(redacted)"
}
fun interface DocumentChooser { suspend fun choose(): LocalDocument? }
enum class DocumentError { Empty, TooLarge, OutboxFull }
class DocumentSelectionException(val reason: DocumentError) : Exception("Could not prepare attachment")
internal class DocumentNotQueuedException : Exception("TDLib did not queue the document")

@Composable
internal fun AttachmentActions(
    chooser: DocumentChooser,
    send: suspend (LocalDocument) -> Unit,
) {
    var document by remember { mutableStateOf<LocalDocument?>(null) }
    var pending by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var uncertain by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose {
            // Once a send has started, its result may race disposal. Never delete the input of
            // a possibly queued upload. The Android app uses a bounded private outbox.
            if (!attempted) document?.discardUnsubmittedCopy()
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        val selected = document
        if (selected == null) {
            TextButton(enabled = !pending, onClick = {
                if (!pending) {
                    pending = true
                    error = null
                    scope.launch {
                        try { document = chooser.choose(); attempted = false }
                        catch (e: CancellationException) { throw e }
                        catch (e: DocumentSelectionException) {
                            error = when (e.reason) {
                                DocumentError.Empty -> "The file is empty."
                                DocumentError.TooLarge -> "This test build supports files up to 32 MB."
                                DocumentError.OutboxFull -> "Android’s attachment outbox is full. Wait for pending uploads to finish."
                            }
                        }
                        catch (_: Exception) { error = "Could not read the selected file. Choose it again." }
                        finally { pending = false }
                    }
                }
            }) { Text("Attach file") }
        } else {
            Text(selected.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                TextButton(enabled = !pending, onClick = {
                    if (!attempted) selected.discardUnsubmittedCopy()
                    document = null; attempted = false; uncertain = false; error = null
                }) { Text("Remove file") }
                TextButton(enabled = !pending && !uncertain, onClick = {
                    if (!pending && !uncertain) {
                        pending = true
                        attempted = true
                        error = null
                        scope.launch {
                            try { send(selected); document = null; attempted = false }
                            catch (e: CancellationException) { throw e }
                            catch (_: DocumentNotQueuedException) {
                                attempted = false
                                error = "The file was not queued. You can retry or remove it."
                            }
                            catch (_: Exception) {
                                uncertain = true
                                error = "Could not confirm whether the file was queued. Check the chat before sending again."
                            }
                            finally { pending = false }
                        }
                    }
                }) { Text("Send file") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colors.error) }
    }
}
