package com.beykus.beygram.kmp

import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.accounts.GuardSerialAccountWork
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Original Android MediaLimits: bound native photo dimensions, aspect and size.
 * Larger/unsupported input must be explicitly selected as a file, never silently downgraded.
 */
fun validAttachmentPhoto(width: Int, height: Int, size: Long): Boolean =
    width in 1..2560 && height in 1..2560 && size in 1L..(10L * 1024 * 1024) &&
        maxOf(width, height).toLong() <= 20L * minOf(width, height)

/** Prepared local AVC/MP4 video. No arbitrary paths, unsupported codecs or inferred metadata. */
fun validAttachmentVideo(width: Int, height: Int, durationSeconds: Int, size: Long): Boolean =
    width in 1..4096 && height in 1..4096 && width.toLong() * height <= 8_388_608L &&
        durationSeconds in 1..86_400 &&
        size in 1L..(32L * 1024 * 1024)

class LocalVideo(
    val width: Int,
    val height: Int,
    val durationSeconds: Int,
    val supportsStreaming: Boolean,
    val sizeBytes: Long,
    val preview: ImageBitmap?,
    internal val nativePath: String,
    internal val stillValid: suspend () -> Boolean,
)

class LocalPhoto(
    val width: Int,
    val height: Int,
    val preview: ImageBitmap,
    internal val stillValid: suspend () -> Boolean = { true },
    internal val nativePath: String? = null,
    internal val sizeBytes: Long? = null,
)

/** A file the user explicitly selected, not a URI or path copied from a message or clipboard. */
class LocalDocument(
    internal val path: String,
    val displayName: String,
    private val started: () -> Unit = {},
    private val accepted: (Long, Long) -> Unit = { _, _ -> },
    private val rejected: () -> Unit = {},
    private val discardCopy: () -> Unit = {},
    private val acceptedOwner: (Long, Long, Long) -> Unit = { _, _, _ -> },
    val sizeBytes: Long? = null,
    val photo: LocalPhoto? = null,
    val video: LocalVideo? = null,
) {
    init { require(path.isNotBlank() && displayName.isNotBlank() && (photo == null || video == null) && (video == null || video.nativePath == path)) }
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
    val supportsPhotos: Boolean get() = false
    suspend fun choosePhotos(): List<LocalDocument> = emptyList()
    val supportsVideos: Boolean get() = false
    suspend fun chooseVisualMedia(): List<LocalDocument> = choosePhotos()
}
const val MAX_PENDING_DOCUMENTS = 10
enum class DocumentError { Empty, TooLarge, OutboxFull, TooMany, UnsupportedPhoto, UnsupportedVideo }
class DocumentSelectionException(val reason: DocumentError) : Exception("Could not prepare attachment")
internal class DocumentNotQueuedException : Exception("TDLib did not queue the document")

internal enum class AttachmentSubmission { Ready, Submitting, Uncertain }
internal enum class AttachmentKind { Document, Photo, Video }
internal fun LocalDocument.visualKind(): AttachmentKind = when {
    photo != null -> AttachmentKind.Photo
    video != null -> AttachmentKind.Video
    else -> AttachmentKind.Document
}
internal data class PendingDocument(val document: LocalDocument, val submission: AttachmentSubmission = AttachmentSubmission.Ready,
    val kind: AttachmentKind = document.visualKind()) {
    val asPhoto get() = kind == AttachmentKind.Photo
    val asVideo get() = kind == AttachmentKind.Video
    val asVisual get() = kind != AttachmentKind.Document
}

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
    private var blockedCaption: String? = null

    val canChoose get() = !disposed && !pending && entries.size < MAX_PENDING_DOCUMENTS &&
        entries.all { it.submission == AttachmentSubmission.Ready } && canAct()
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
        blockedCaption = null
    }

    fun remove(document: LocalDocument) {
        if (pending || disposed || !current()) return
        val row = entries.firstOrNull { it.document === document } ?: return
        if (row.submission == AttachmentSubmission.Ready) discardQuietly(document)
        // Removing the ambiguous row only clears the draft; never remove a possibly queued upload.
        entries = entries.filterNot { it.document === document }
        if (entries.isEmpty()) blockedCaption = null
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

    fun setVisualMode(document: LocalDocument, asVisual: Boolean) {
        if (!canSend || !current()) return
        val kind = if (asVisual) document.visualKind() else AttachmentKind.Document
        if (asVisual && kind == AttachmentKind.Document) return
        entries = entries.map { if (it.document === document) it.copy(kind = kind) else it }
    }

    fun clear() {
        if (pending || disposed || !current()) return
        entries.toList().forEach { remove(it.document) }
    }

    suspend fun pick(chooser: DocumentChooser, photos: Boolean = false, allowVideo: Boolean = false) {
        if (!canChoose || !current()) return
        pending = true
        error = null
        var picked = emptyList<LocalDocument>()
        try {
            picked = if (photos && allowVideo) chooser.chooseVisualMedia() else if (photos) chooser.choosePhotos() else chooser.chooseMany()
            currentCoroutineContext().ensureActive()
            // A historical navigation hold is temporary, not owner loss.
            // Retain a same-owner picker result; canAct disables its review Send.
            if (!current()) return
            if (picked.size != picked.toSet().size || picked.any { item -> entries.any { it.document === item } })
                throw DocumentSelectionException(DocumentError.TooMany)
            if (entries.size + picked.size > MAX_PENDING_DOCUMENTS) throw DocumentSelectionException(DocumentError.TooMany)
            if (photos && picked.any { it.photo == null && (!allowVideo || it.video == null) })
                throw DocumentSelectionException(if (allowVideo) DocumentError.UnsupportedVideo else DocumentError.UnsupportedPhoto)
            entries = entries + picked.map { PendingDocument(it,
                kind = if (photos) it.visualKind() else AttachmentKind.Document) }
            picked = emptyList() // Ownership transferred to this draft.
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocumentSelectionException) {
            if (current()) error = when (e.reason) {
                DocumentError.Empty -> "Файл пуст."
                DocumentError.TooLarge -> "Эта сборка поддерживает файлы до 32 МБ."
                DocumentError.OutboxFull -> "Очередь вложений переполнена. Дождитесь завершения загрузок."
                DocumentError.TooMany -> "Можно выбрать до $MAX_PENDING_DOCUMENTS файлов."
                DocumentError.UnsupportedPhoto -> "Не удалось подготовить JPEG/PNG в допустимых размерах. Выберите «Файл» для оригинала."
                DocumentError.UnsupportedVideo -> "Поддерживаются JPEG/PNG и видео H.264 в MP4 до 32 МБ. Для другого видео выберите «Файл»."
            }
        } catch (_: Exception) {
            if (current()) error = "Не удалось прочитать выбранные файлы. Выберите их снова."
        } finally {
            picked.distinct().filterNot { item -> entries.any { it.document === item } }.forEach(::discardQuietly)
            pending = false
        }
    }

    suspend fun sendAll(send: suspend (LocalDocument) -> Unit) =
        sendAllTyped { send(it.document) }

    suspend fun sendAllTyped(send: suspend (PendingDocument) -> Unit) =
        sendBatch("", null, { true }, {}, {}, { row, _, _, _ -> send(row) })

    /** One tap freezes the actual typed rows, first caption and reply target.
     * Each accepted row leaves the queue once, and only the first accepted item
     * consumes the matching draft. No uncertain request is retried by this loop.
     */
    suspend fun sendBatch(
        caption: String,
        replyTo: Long?,
        captionCurrent: () -> Boolean,
        onCaptionConsumed: suspend () -> Unit,
        onComplete: () -> Unit,
        send: suspend (PendingDocument, String, Long?, () -> Boolean) -> Unit,
    ) {
        if (!canSend || !captionCurrent()) return
        if (blockedCaption != null && blockedCaption == caption) {
            error = "Подпись уже могла быть доставлена. Проверьте чат и измените или очистите её перед повтором."
            return
        }
        blockedCaption = null
        if (!current()) { discardReady(); return }
        val snapshot = entries.toList()
        pending = true
        error = null
        var accepted = 0
        fun partial(message: String): String =
            if (accepted == 0) message else "Поставлено в очередь: $accepted из ${snapshot.size}. $message"
        try {
            for (row in snapshot) {
                val document = row.document
                currentCoroutineContext().ensureActive()
                if (!current()) { discardReady(); return }
                // The first item also proves the exact caption/reply snapshot;
                // after acceptance the intentional draft clear does not block the tail.
                val mayDispatch = { current() && canAct() && (accepted > 0 || captionCurrent()) }
                if (!mayDispatch()) return
                replace(document, AttachmentSubmission.Submitting)
                try {
                    send(row, if (accepted == 0) caption else "", replyTo, mayDispatch)
                } catch (e: CancellationException) {
                    replace(document, AttachmentSubmission.Uncertain)
                    throw e
                } catch (_: DocumentNotQueuedException) {
                    if (disposed || !current()) {
                        discardQuietly(document)
                        entries = entries.filterNot { it.document === document }
                    } else {
                        replace(document, AttachmentSubmission.Ready)
                        error = partial("Файл не поставлен в очередь. Можно повторить отправку или убрать его.")
                    }
                    break
                } catch (_: Exception) {
                    replace(document, AttachmentSubmission.Uncertain)
                    if (current()) error = partial("Не удалось подтвердить постановку файла в очередь. Проверьте чат и подпись перед повторной отправкой.")
                    break
                }
                // The gateway owns accepted input even when upload is in progress.
                entries = entries.filterNot { it.document === document }
                accepted++
                if (accepted == 1 && caption.isNotEmpty()) {
                    try { onCaptionConsumed() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        // Do not turn a successfully queued photo into an uncertain row
                        // or send a second copy of its caption if local clearing failed.
                        if (current()) {
                            blockedCaption = caption
                            error = partial("Проверьте подпись перед отправкой оставшихся вложений.")
                        }
                        return
                    }
                }
            }
            if (accepted == snapshot.size && current()) onComplete()
        } finally {
            if (!current()) discardReady()
            pending = false
        }
    }

}

internal class AttachmentBinding(
    val choose: (() -> Unit)?,
    val review: @Composable () -> Unit,
    val hasWork: () -> Boolean,
    val active: Boolean,
    val canSend: Boolean,
    val submit: suspend (String, Long?, () -> Boolean, suspend () -> Unit, () -> Unit) -> Unit,
    val handleBack: () -> Boolean,
    val requestLeave: ((() -> Unit) -> Unit),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberAttachmentActions(
    chatId: Long,
    chooser: DocumentChooser,
    supportsPhotos: Boolean = chooser.supportsPhotos,
    supportsVideos: Boolean = chooser.supportsVideos,
    isCurrent: () -> Boolean = { true },
    enabled: Boolean = true,
    canAct: () -> Boolean = { true },
    send: suspend (PendingDocument, String, Long?, () -> Boolean) -> Unit,
): AttachmentBinding = key(chatId) {
    val current by rememberUpdatedState(isCurrent)
    val currentEnabled by rememberUpdatedState(enabled)
    val actionGuard by rememberUpdatedState(canAct)
    val currentSend by rememberUpdatedState(send)
    val state = remember { AttachmentDraft(canAct = { currentEnabled && actionGuard() }) { current() } }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var actionItem by remember { mutableStateOf<LocalDocument?>(null) }
    LaunchedEffect(state.canSend) { if (!state.canSend) actionItem = null }
    var leave by remember { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(state) { onDispose { state.dispose() } }
    GuardSerialAccountWork(state) { state.pending || state.entries.isNotEmpty() }
    fun pick(photos: Boolean) {
        menu = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) { state.pick(chooser, photos, allowVideo = supportsVideos) }
    }
    fun requestLeave(action: () -> Unit) {
        if (!current()) return
        if (state.pending) return // retain pending picker or native send, never discard in-flight input
        if (state.entries.isEmpty()) action()
        else leave = action
    }
    val trigger: (() -> Unit)? = if (enabled && state.canChoose) {{
        if (supportsPhotos) menu = !menu else pick(false)
    }} else null
    val hasWork = { state.pending || state.entries.isNotEmpty() || menu }
    val review: @Composable () -> Unit = {
        if (current()) {
            if (menu || state.entries.isNotEmpty() || state.error != null || state.pending) {
                // Original CompactVisualAttachmentTray uses palette.surface2, accentInk,
                // textPrimary and textSecondary. The production AppearanceHost supplies
                // BeyGramTheme's workspace tokens + Material3, not Material2 defaults.
                val p = workspaceColors()
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("attachmentReview")) {
                    if (menu) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { pick(true) }, enabled = state.canChoose,
                            modifier = Modifier.testTag("attachmentPickPhoto")) { Text(if (supportsVideos) "Фото и видео" else "Фото") }
                        TextButton(onClick = { pick(false) }, enabled = state.canChoose,
                            modifier = Modifier.testTag("attachmentPickFile")) { Text("Файл") }
                        TextButton(onClick = { menu = false }) { Text("Закрыть") }
                    }
                    if (state.entries.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(state.entries) { index, row ->
                                    val document = row.document
                                    val actionsEnabled = state.canSend
                                    Box(Modifier.size(100.dp, 80.dp).clip(RoundedCornerShape(12.dp))
                                        .background(p.soft).testTag("attachmentActions-$index")
                                        .combinedClickable(enabled = actionsEnabled, role = Role.Button,
                                            onClickLabel = "Действия с вложением",
                                            onLongClickLabel = "Действия с вложением",
                                            onClick = { actionItem = document },
                                            onLongClick = { actionItem = document })
                                        .pointerInput(actionsEnabled, document) {
                                            if (!actionsEnabled) return@pointerInput
                                            awaitPointerEventScope {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                                        event.changes.forEach { it.consume() }
                                                        actionItem = document
                                                    }
                                                }
                                            }
                                        }.semantics {
                                            contentDescription = (when (row.kind) {
                                                AttachmentKind.Photo -> "Фото: "
                                                AttachmentKind.Video -> "Видео: "
                                                AttachmentKind.Document -> "Файл: "
                                            }) + document.displayName
                                            customActions = buildList {
                                                if (state.canMove(document, -1)) add(CustomAccessibilityAction("Переместить файл раньше") {
                                                    state.move(document, -1); true
                                                })
                                                if (state.canMove(document, 1)) add(CustomAccessibilityAction("Переместить файл позже") {
                                                    state.move(document, 1); true
                                                })
                                                if (actionsEnabled && document.visualKind() != AttachmentKind.Document) add(CustomAccessibilityAction(
                                                    if (row.asVisual) "Как файл" else if (document.video != null) "Как видео" else "Как фото") {
                                                    state.setVisualMode(document, !row.asVisual); true
                                                })
                                            }
                                        }) {
                                        val photo = document.photo
                                        if (row.asPhoto && photo != null) {
                                            Image(photo.preview, contentDescription = null,
                                                modifier = Modifier.fillMaxSize().testTag("attachmentPhoto-$index"),
                                                contentScale = ContentScale.Crop)
                                        } else if (row.asVideo && document.video != null) {
                                            val video = document.video
                                            Box(Modifier.fillMaxSize().testTag("attachmentVideo-$index")) {
                                                video.preview?.let { frame ->
                                                    Image(frame, contentDescription = null, modifier = Modifier.fillMaxSize(),
                                                        contentScale = ContentScale.Crop)
                                                }
                                                if (video.preview == null) Column(Modifier.align(Alignment.TopStart).padding(7.dp)) {
                                                    DesktopGlyphIcon(DesktopGlyph.File, p.accentInk, Modifier.size(24.dp))
                                                    Text("Видео", color = p.text, fontSize = 11.sp)
                                                }
                                                val seconds = video.durationSeconds
                                                val clock = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                                                Text(clock, color = Color.White, fontSize = 10.sp,
                                                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                                                        .background(Color.Black.copy(alpha = 0.70f), RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 4.dp, vertical = 2.dp))
                                            }
                                        } else {
                                            Column(Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 7.dp),
                                                verticalArrangement = Arrangement.SpaceBetween) {
                                                DesktopGlyphIcon(DesktopGlyph.File, p.accentInk, Modifier.size(24.dp))
                                                Column {
                                                    Text(document.displayName, color = p.text, fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                    document.sizeBytes?.takeIf { it > 0L }?.let {
                                                        Text(if (it < 1024) "$it Б" else "${it / 1024} КБ",
                                                            color = p.muted, fontSize = 10.sp, maxLines = 1)
                                                    }
                                                }
                                            }
                                        }
                                        if (row.submission == AttachmentSubmission.Uncertain) {
                                            Text("Проверьте чат", color = MaterialTheme.colorScheme.error, fontSize = 10.sp,
                                                modifier = Modifier.align(Alignment.BottomStart).background(p.soft).padding(2.dp))
                                        }
                                        IconButton(onClick = { actionItem = null; state.remove(document) }, enabled = !state.pending,
                                            modifier = Modifier.align(Alignment.TopEnd).size(48.dp)
                                                .testTag("attachmentRemove-$index").semantics {
                                                    contentDescription = "Убрать файл"
                                                }) {
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                                                Box(Modifier.padding(3.dp).size(24.dp)
                                                    .background(Color.Black.copy(alpha = 0.70f), CircleShape),
                                                    contentAlignment = Alignment.Center) {
                                                    DesktopGlyphIcon(DesktopGlyph.Close, Color.White, Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                        DropdownMenu(expanded = actionItem === document && actionsEnabled, onDismissRequest = { actionItem = null }) {
                                            if (document.visualKind() != AttachmentKind.Document) DropdownMenuItem(
                                                text = { Text(if (row.asVisual) "Как файл" else if (document.video != null) "Как видео" else "Как фото") },
                                                modifier = Modifier.testTag("attachmentMode-$index"),
                                                onClick = { actionItem = null; state.setVisualMode(document, !row.asVisual) },
                                            )
                                            if (state.entries.size > 1) {
                                                DropdownMenuItem(
                                                    text = { Text("Переместить раньше") },
                                                    enabled = state.canMove(document, -1),
                                                    modifier = Modifier.testTag("attachmentEarlier-$index"),
                                                    onClick = { actionItem = null; state.move(document, -1) },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("Переместить позже") },
                                                    enabled = state.canMove(document, 1),
                                                    modifier = Modifier.testTag("attachmentLater-$index"),
                                                    onClick = { actionItem = null; state.move(document, 1) },
                                                )
                                            }
                                        }
                                    }
                                }
                                if (state.canChoose) item {
                                    Box(Modifier.size(52.dp, 80.dp).clip(RoundedCornerShape(12.dp)).background(p.soft)
                                        .testTag("attachmentAddMore")
                                        .combinedClickable(role = Role.Button, onClick = { if (supportsPhotos) pick(true) else pick(false) })
                                        .semantics { contentDescription = "Добавить вложение" },
                                        contentAlignment = Alignment.Center) {
                                        Canvas(Modifier.size(32.dp)) {
                                            val stroke = 2.5.dp.toPx()
                                            drawLine(p.accentInk, Offset(size.width / 2f, size.height * 0.22f),
                                                Offset(size.width / 2f, size.height * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)
                                            drawLine(p.accentInk, Offset(size.width * 0.22f, size.height / 2f),
                                                Offset(size.width * 0.78f, size.height / 2f), strokeWidth = stroke, cap = StrokeCap.Round)
                                        }
                                    }
                                }

                            }
                            IconButton(enabled = !state.pending,
                                onClick = { requestLeave {} },
                                modifier = Modifier.size(48.dp).testTag("attachmentClearAll")
                                    .semantics { contentDescription = "Очистить вложения" }) {
                                DesktopGlyphIcon(DesktopGlyph.Close, if (state.pending) p.disabled else p.muted, Modifier.size(24.dp))
                            }
                        }

                    }
                    if (state.pending) Text("Подготовка или отправка вложений…", color = p.muted, fontSize = 12.sp)
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            leave?.let { action ->
                AlertDialog(onDismissRequest = { leave = null },
                    title = { Text("Удалить вложения?") },
                    text = { Text("Непереданные вложения будут удалены из черновика.") },
                    confirmButton = { TextButton(onClick = {
                        leave = null
                        state.clear()
                        action()
                    }) { Text("Удалить") } },
                    dismissButton = { TextButton(onClick = { leave = null }) { Text("Оставить") } })
            }
        }
    }
    AttachmentBinding(trigger, review, hasWork, state.entries.isNotEmpty(), enabled && state.canSend,
        submit = { caption, reply, guard, consumeCaption, complete ->
            state.sendBatch(caption, reply, guard, consumeCaption, complete) { row, body, target, mayDispatch ->
                currentSend(row, body, target, mayDispatch)
            }
        }, handleBack = {
        when {
            menu -> { menu = false; true }
            state.pending -> true
            state.entries.isNotEmpty() -> { requestLeave {}; true }
            else -> false
        }
    }, requestLeave = ::requestLeave)
}
