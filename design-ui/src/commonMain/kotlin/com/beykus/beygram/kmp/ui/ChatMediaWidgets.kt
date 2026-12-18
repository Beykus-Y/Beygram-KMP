package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect

enum class UiMediaKind { Avatar, Thumbnail, Photo, Voice, Audio, Document }
data class UiMediaRef(val chat: Long, val file: Int, val kind: UiMediaKind, val bytes: Long?,
    val width: Int, val height: Int, val allowed: Boolean, val message: Long? = null, val revision: Long = 0)
data class UiChatMedia(val kind: UiMediaKind, val file: UiMediaRef?, val thumbnail: UiMediaRef?,
    val title: String?, val durationSeconds: Int?, val spoiler: Boolean = false)
sealed interface UiMediaState {
    data object Unavailable : UiMediaState
    data object TooLarge : UiMediaState
    data object Failed : UiMediaState
    data class Downloading(val downloaded: Long, val total: Long?) : UiMediaState
    data class Cached(val image: ImageBitmap? = null) : UiMediaState
}
fun interface UiMediaLoader { fun load(ref: UiMediaRef): Flow<UiMediaState> }
val LocalChatMediaLoader = staticCompositionLocalOf<UiMediaLoader?> { null }

@Composable private fun mediaState(ref: UiMediaRef?, request: Int): UiMediaState? {
    val loader = LocalChatMediaLoader.current
    return key(ref, request, loader) {
        produceState<UiMediaState?>(null) {
            if (request > 0 && ref?.allowed == true && loader != null) {
                loader.load(ref).collect { value = it }
            }
        }.value
    }
}

@Composable internal fun WorkspaceAvatar(title: String, ref: UiMediaRef?, size: Dp) {
    val p = workspacePalette.current
    val bitmap = (mediaState(ref, 1) as? UiMediaState.Cached)?.image
    Box(Modifier.size(size).clip(CircleShape).background(p.selection), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            val initials = title.trim().split(Regex("\\s+")).take(2)
                .joinToString("") { it.firstOrNull()?.uppercase().orEmpty() }.ifBlank { "?" }
            Text(initials, color = p.accentInk, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable internal fun WorkspaceMediaBubble(media: UiChatMedia) {
    var request by remember(media) { mutableStateOf(0) }
    var version by remember(media) { mutableStateOf(0) }
    var viewer by remember(media) { mutableStateOf(false) }
    val isPhoto = media.kind == UiMediaKind.Photo
    val state = mediaState(media.file, if (isPhoto) 0 else request)
    val preview = if (isPhoto) (mediaState(media.thumbnail,1) as? UiMediaState.Cached)?.image else null
    val available = media.file?.allowed == true && LocalChatMediaLoader.current != null
    if (preview != null) {
        val click = if (available) Modifier.clickable(role = Role.Button, onClickLabel = "View photo") { viewer = true }
            else Modifier
        Image(preview, "Photo preview", Modifier.widthIn(max = 240.dp).heightIn(max = 150.dp)
            .clip(RoundedCornerShape(12.dp)).then(click), contentScale = ContentScale.Fit)
    }
    if (!isPhoto || preview == null) {
        val name = when (media.kind) {
            UiMediaKind.Photo -> if (media.spoiler) "Spoiler photo" else "Photo"
            UiMediaKind.Voice -> "Voice message"
            UiMediaKind.Audio -> "Audio"
            UiMediaKind.Document -> "Document"
            else -> "Media"
        }
        Text(name, style = MaterialTheme.typography.labelLarge)
    }
    media.title?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    media.durationSeconds?.takeIf { it > 0 }?.let { Text(durationLabel(it), style = MaterialTheme.typography.bodySmall) }
    if (!available) Text("Not available here", style = MaterialTheme.typography.bodySmall)
    else if (isPhoto) {
        if (preview == null) TextButton(onClick = { viewer = true }) {
            Text(if (media.spoiler) "Reveal spoiler photo" else "View photo")
        }
    } else {
        state?.let { Text(transferLabel(it), style = MaterialTheme.typography.bodySmall) }
        when (state) {
            null, UiMediaState.Failed -> TextButton(onClick = { version++; request = version }) { Text(if (request == 0) "Download" else "Retry download") }
            is UiMediaState.Downloading -> TextButton(onClick = { request = 0 }) { Text("Cancel download") }
            else -> Unit
        }
    }
    if (viewer) PhotoViewer(media.file, onClose = { viewer = false })
}

@Composable private fun PhotoViewer(ref: UiMediaRef?, onClose: () -> Unit) {
    var attempts by remember(ref) { mutableStateOf(1) }
    val state = mediaState(ref,attempts)
    Dialog(onDismissRequest=onClose,
        properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF19191D)).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text("Close photo", color = Color.White) }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(12.dp), contentAlignment = Alignment.Center) {
                val image = (state as? UiMediaState.Cached)?.image
                if (image != null) Image(image, "Full photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state?.let(::transferLabel) ?: "Loading photo…", color = Color.White)
                    if (state == UiMediaState.Failed) TextButton(onClick = { attempts++ }) { Text("Retry photo load", color = Color.White) }
                }
            }
        }
    }
}
private fun durationLabel(seconds: Int): String = "${seconds / 60}:" + (seconds % 60).toString().padStart(2,'0')
private fun transferLabel(state: UiMediaState) = when (state) {
    UiMediaState.Unavailable -> "Media not available here."
    UiMediaState.TooLarge -> "File is too large for this test build."
    UiMediaState.Failed -> "Could not load the media."
    is UiMediaState.Cached -> if (state.image != null) "Photo ready" else "Downloaded to the app cache"
    is UiMediaState.Downloading -> if (state.total != null && state.total > 0)
        "Downloading: " + (100 * (state.downloaded.toDouble() / state.total).coerceIn(0.0,1.0)).toInt() + "%"
        else "Downloading…"
}
