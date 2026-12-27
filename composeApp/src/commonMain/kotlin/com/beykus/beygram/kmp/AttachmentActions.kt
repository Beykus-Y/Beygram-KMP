package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.beykus.beygram.kmp.accounts.GuardSerialAccountWork
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** A file the user explicitly selected, not a URI or path copied from a message or clipboard. */
class LocalDocument(
    internal val path: String,
    val displayName: String,
    private val started: () -> Unit = {},
    private val accepted: (Long, Long) -> Unit = { _, _ -> },
    private val rejected: () -> Unit = {},
    private val discardCopy: () -> Unit = {},
    private val acceptedOwner: (Long, Long, Long) -> Unit = { _, _, _ -> },
) {
    init { require(path.isNotBlank() && displayName.isNotBlank()) }
    internal fun markSubmission() = started()
    internal fun recordPending(owner: Long, chat: Long, message: Long) {
        acceptedOwner(owner,chat,message)
        accepted(chat,message)
    }
    internal fun resetSubmission() = rejected()
    fun discardUnsubmittedCopy() = discardCopy()
    override fun toString(): String = "LocalDocument(redacted)"
}

/** Legacy single-file callers remain valid; native pickers override chooseMany for ordered batch selection. */
fun interface DocumentChooser {
    suspend fun choose(): LocalDocument?
    suspend fun chooseMany(): List<LocalDocument> = listOfNotNull(choose())
}
const val MAX_PENDING_DOCUMENTS = 10
enum class DocumentError { Empty, TooLarge, OutboxFull, TooMany }
class DocumentSelectionException(val reason: DocumentError) : Exception("Could not prepare attachment")
internal class DocumentNotQueuedException : Exception("TDLib did not queue the document")

internal enum class AttachmentSubmission { Ready, Submitting, Uncertain }
internal data class PendingDocument(val document: LocalDocument, val submission: AttachmentSubmission = AttachmentSubmission.Ready)

/**
 * The chat/account owner owns the staged list, not the picker or the network callback.
 * Only explicit Send starts an ordered snapshot. A failure stops that snapshot; confirmed
 * files are removed, an ambiguous file is never automatically retried, unsubmitted files
 * remain available for explicit review or removal. All calls are on the composition dispatcher.
 */
internal class AttachmentDraft(
    private val canAct: () -> Boolean = { true },
    private val isCurrent: () -> Boolean,
) {
    var entries by mutableStateOf<List<PendingDocument>>(emptyList())
        private set
    var pending by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var disposed = false

    val canChoose get() = !disposed && !pending && entries.isEmpty() && canAct()
    val canSend get() = !disposed && !pending && entries.isNotEmpty() &&
        entries.all { it.submission == AttachmentSubmission.Ready } && canAct()

    private fun current() = !disposed && isCurrent()
    private fun discardQuietly(document: LocalDocument) {
        try { document.discardUnsubmittedCopy() } catch (_: Exception) {}
    }

    private fun discardReady() {
        entries.filter { it.submission == AttachmentSubmission.Ready }.forEach { discardQuietly(it.document) }
        entries = entries.filterNot { it.submission == AttachmentSubmission.Ready }
    }

    private fun replace(document: LocalDocument, submission: AttachmentSubmission) {
        entries = entries.map { if (it.document === document) it.copy(submission = submission) else it }
    }

    fun dispose() {
        disposed = true
        // A send may already have reached TDLib: its input stays owned by the upload registry.
        discardReady()
        entries = emptyList()
    }

    fun remove(document: LocalDocument) {
        if (pending || disposed) return
        val row = entries.firstOrNull { it.document === document } ?: return
        if (row.submission == AttachmentSubmission.Ready) discardQuietly(document)
        // Removing the ambiguous row only clears the draft; never remove a possibly queued upload.
        entries = entries.filterNot { it.document === document }
        error = null
    }

    /** Reorder the same staged objects used by sendAll, never a visual-only list.
     * canSend includes the live-window action gate; a retained callback cannot reorder in history.
     * An ambiguous submission must be explicitly resolved/removed before reordering.
     */
    fun canMove(document: LocalDocument, offset: Int): Boolean {
        if (!canSend || !current() || (offset != -1 && offset != 1)) return false
        val index = entries.indexOfFirst { it.document === document }
        return index >= 0 && index + offset in entries.indices
    }

    fun move(document: LocalDocument, offset: Int) {
        if (!canMove(document, offset)) return
        val index = entries.indexOfFirst { it.document === document }
        // Keep the entire row/identity and its upload ownership, including identical filenames.
        entries = entries.toMutableList().apply { add(index + offset, removeAt(index)) }
    }

    suspend fun pick(chooser: DocumentChooser) {
        if (!canChoose || !current()) return
        pending = true
        error = null
        var picked = emptyList<LocalDocument>()
        try {
            picked = chooser.chooseMany()
            currentCoroutineContext().ensureActive()
            // A historical navigation hold is temporary, not owner loss.
            // Retain a same-owner picker result; canAct disables its review Send.
            if (!current()) return
            if (picked.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
            entries = picked.map { PendingDocument(it) }
            picked = emptyList() // Ownership transferred to this draft.
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocumentSelectionException) {
            if (current()) error = when (e.reason) {
                DocumentError.Empty -> "Файл пуст."
                DocumentError.TooLarge -> "Эта сборка поддерживает файлы до 32 МБ."
                DocumentError.OutboxFull -> "Очередь вложений переполнена. Дождитесь завершения загрузок."
                DocumentError.TooMany -> "Можно выбрать до $MAX_PENDING_DOCUMENTS файлов."
            }
        } catch (_: Exception) {
            if (current()) error = "Не удалось прочитать выбранные файлы. Выберите их снова."
        } finally {
            picked.forEach(::discardQuietly)
            pending = false
        }
    }

    suspend fun sendAll(send: suspend (LocalDocument) -> Unit) {
        if (!canSend) return
        if (!current()) { discardReady(); return }
        val snapshot = entries.map { it.document }
        pending = true
        error = null
        var accepted = 0
        fun partial(message: String): String =
            if (accepted == 0) message else "Поставлено в очередь: $accepted из ${snapshot.size}. $message"
        try {
            for (document in snapshot) {
                currentCoroutineContext().ensureActive()
                if (!current()) {
                    discardReady()
                    return
                }
                // Do not start another item from a snapshot when the user has
                // navigated into read-only historical context. Already accepted
                // inputs remain with their owner, unsubmitted tail is kept Ready.
                if (!canAct()) return
                replace(document, AttachmentSubmission.Submitting)
                try {
                    send(document)
                    // The gateway owns the accepted input even if it is still uploading.
                    entries = entries.filterNot { it.document === document }
                    accepted++
                } catch (e: CancellationException) {
                    replace(document, AttachmentSubmission.Uncertain)
                    throw e
                } catch (_: DocumentNotQueuedException) {
                    // TDLib definitely did not queue this item; a retry is safe after explicit Send.
                    if (disposed || !current()) {
                        discardQuietly(document)
                        entries = entries.filterNot { it.document === document }
                    }
                    else {
                        replace(document, AttachmentSubmission.Ready)
                        error = partial("Файл не поставлен в очередь. Можно повторить отправку или убрать его.")
                    }
                    break
                } catch (_: Exception) {
                    replace(document, AttachmentSubmission.Uncertain)
                    if (current()) error = partial("Не удалось подтвердить постановку файла в очередь. Проверьте чат перед повторной отправкой.")
                    break
                }
            }
        } finally {
            if (!current()) discardReady()
            pending = false
        }
    }
}

@Composable
internal fun rememberAttachmentActions(
    chatId: Long,
    chooser: DocumentChooser,
    isCurrent: () -> Boolean = { true },
    enabled: Boolean = true,
    canAct: () -> Boolean = { true },
    send: suspend (LocalDocument) -> Unit,
): (() -> Unit)? = key(chatId) {
    val current by rememberUpdatedState(isCurrent)
    val currentEnabled by rememberUpdatedState(enabled)
    val actionGuard by rememberUpdatedState(canAct)
    val state = remember { AttachmentDraft(canAct = { currentEnabled && actionGuard() }) { current() } }
    val scope = rememberCoroutineScope()
    DisposableEffect(state) { onDispose { state.dispose() } }
    GuardSerialAccountWork(state) { state.pending || state.entries.isNotEmpty() }

    val trigger: (() -> Unit)? = if (enabled && state.canChoose) {{
        scope.launch(start = CoroutineStart.UNDISPATCHED) { state.pick(chooser) }
    }} else null

    if (state.entries.isNotEmpty() || state.error != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (state.entries.isNotEmpty()) {
                Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    state.entries.forEachIndexed { index, row ->
                        val document = row.document
                        key(document) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(document.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (row.submission == AttachmentSubmission.Uncertain) {
                                        Text("Проверьте чат", color = MaterialTheme.colors.error)
                                    }
                                }
                                if (state.entries.size > 1) {
                                    IconButton(
                                        enabled = state.canMove(document, -1),
                                        modifier = Modifier.testTag("attachmentEarlier-$index").semantics {
                                            contentDescription = "Переместить файл ${index + 1} раньше"
                                        },
                                        onClick = { state.move(document, -1) },
                                    ) { Text("↑") }
                                    IconButton(
                                        enabled = state.canMove(document, 1),
                                        modifier = Modifier.testTag("attachmentLater-$index").semantics {
                                            contentDescription = "Переместить файл ${index + 1} позже"
                                        },
                                        onClick = { state.move(document, 1) },
                                    ) { Text("↓") }
                                }
                                TextButton(
                                    enabled = !state.pending,
                                    modifier = Modifier.testTag("attachmentRemove-$index"),
                                    onClick = { state.remove(document) },
                                ) { Text("Убрать файл") }
                            }
                        }
                    }
                }
                TextButton(
                    enabled = enabled && state.canSend,
                    modifier = Modifier.testTag("attachmentSendBatch"),
                    onClick = { scope.launch(start = CoroutineStart.UNDISPATCHED) { state.sendAll(send) } },
                ) {
                    Text(if (state.entries.size == 1) "Отправить файл" else "Отправить файлы (${state.entries.size})")
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colors.error) }
        }
    }
    trigger
}
