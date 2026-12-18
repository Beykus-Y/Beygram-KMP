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
class LocalDocument(internal val path: String, val displayName: String, private val discardCopy: () -> Unit = {}) {
    init { require(path.isNotBlank() && displayName.isNotBlank()) }
    internal fun discard() = discardCopy()
    override fun toString(): String = "LocalDocument(redacted)"
}
fun interface DocumentChooser { suspend fun choose(): LocalDocument? }
enum class DocumentError { Empty, TooLarge, OutboxFull }
class DocumentSelectionException(val reason: DocumentError) : Exception("Could not prepare attachment")

@Composable
internal fun AttachmentActions(
    chooser: DocumentChooser,
    send: suspend (LocalDocument) -> Unit,
) {
    var document by remember { mutableStateOf<LocalDocument?>(null) }
    var pending by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose {
            // Once a send has started, its result may race disposal. Never delete the input of
            // a possibly queued upload. The Android app uses a bounded private cache.
            if (!attempted) document?.discard()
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
                                DocumentError.OutboxFull -> "Android’s attachment cache is full. Check pending uploads before clearing it."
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
                    if (!attempted) selected.discard()
                    document = null; attempted = false; error = null
                }) { Text("Remove file") }
                TextButton(enabled = !pending, onClick = {
                    if (!pending) {
                        pending = true
                        attempted = true
                        error = null
                        scope.launch {
                            try { send(selected); document = null; attempted = false }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "Could not queue the file. Check the file and your connection." }
                            finally { pending = false }
                        }
                    }
                }) { Text("Send file") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colors.error) }
    }
}
