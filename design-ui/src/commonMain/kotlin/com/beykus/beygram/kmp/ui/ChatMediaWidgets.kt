package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlin.math.abs
import kotlin.math.sin

enum class UiMediaKind { Avatar, Thumbnail, Photo, Voice, Audio, Document }
data class UiMediaRef(val chat: Long, val file: Int, val kind: UiMediaKind, val bytes: Long?,
    val width: Int, val height: Int, val allowed: Boolean, val message: Long? = null, val revision: Long = 0, val musicProbe: Long? = null)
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

private val flatAvatarColors = listOf(
    Color(0xFF5B4BC4), Color(0xFF2F7F73), Color(0xFFB1533B),
    Color(0xFF3A69B8), Color(0xFF9A4E86), Color(0xFF8A6A1F),
)

@Composable
fun WorkspaceAvatar(title: String, ref: UiMediaRef?, size: Dp) {
    val bitmap = (mediaState(ref, 1) as? UiMediaState.Cached)?.image
    val seed = (title.fold(0) { acc, ch -> acc * 31 + ch.code } and 0x7fffffff)
    val base = if (workspacePalette.current.background.luminance() < 0.5f) flatAvatarDarkColors[seed % flatAvatarDarkColors.size]
    else flatAvatarColors[seed % flatAvatarColors.size]
    Box(Modifier.size(size).clip(CircleShape).background(base), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                avatarInitials(title),
                color = Color.White,
                fontSize = (size.value * 0.34f).coerceIn(9f, 34f).sp,
                lineHeight = (size.value * 0.38f).coerceIn(10f, 38f).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/** Original Android TdLibTelegramRepository.Long.stableColor / CHAT_COLORS.
 * A title rename never changes the fallback. Floor-mod also handles negative TDLib IDs. */
private val compactStableAvatarColors = listOf(
        Color(0xFFC2593F), Color(0xFF5B4BC4), Color(0xFF2F8A7B),
        Color(0xFFA9731D), Color(0xFF3A78C2), Color(0xFFB0476E),
    )

internal fun compactChatAvatarColor(chatId: Long): Color {
    val colors = compactStableAvatarColors
    val index = (chatId % colors.size).toInt()
    return colors[if (index < 0) index + colors.size else index]
}

@Composable
internal fun CompactChatListAvatar(chat: UiChat, size: Dp) {
    val p = workspacePalette.current
    // Saved messages is already a supported UiChatKind. Use that semantic only,
    // never infer a new kind from an arbitrary filename or avatar.
    val saved = !chat.isSecret && chat.kind == UiChatKind.Saved
    val bitmap = if (saved) null else (mediaState(chat.avatar, 1) as? UiMediaState.Cached)?.image
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(if (saved) p.accent else compactChatAvatarColor(chat.id))
            .testTag("compactListAvatar-${chat.id}"),
        contentAlignment = Alignment.Center,
    ) {
        when {
            saved -> DesktopGlyphIcon(DesktopGlyph.Saved, p.onAccent, Modifier.size(size * .5f))
            bitmap != null -> Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> Text(
                avatarInitials(chat.title), color = Color.White,
                fontSize = (size.value * .36f / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val flatAvatarDarkColors = listOf(
    Color(0xFF4A3E9E), Color(0xFF25655B), Color(0xFF8A4130),
    Color(0xFF2E548F), Color(0xFF793C69), Color(0xFF6D5218),
)

/** Telegram-style static waveform used by audio and voice message bubbles. */
@Composable
internal fun AudioWaveformStrip(
    progress: Float,
    activeColor: Color,
    restColor: Color,
    modifier: Modifier = Modifier,
    seed: Int = 0,
    barCount: Int = 28,
) {
    Canvas(modifier.semantics { contentDescription = "Аудиодорожка" }) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        // At narrow widths (split panes, accessibility text) fit fewer bars
        // rather than drawing overlapping or negative gaps.
        val count = minOf(barCount.coerceAtLeast(1), (size.width / 3.dp.toPx()).toInt().coerceAtLeast(1))
        val barWidth = size.width / (count * 1.55f)
        val gap = if (count > 1) (size.width - count * barWidth) / (count - 1) else 0f
        val midY = size.height / 2f
        val played = progress.coerceIn(0f, 1f)
        for (i in 0 until count) {
            val pattern = 0.26f + 0.74f * abs(sin((i + seed) * 0.63f + seed * 0.17f)).toFloat()
            val h = (size.height * pattern.coerceIn(0.18f, 1f)).coerceAtLeast(2.dp.toPx()).coerceAtMost(size.height)
            val x = i * (barWidth + gap)
            val fraction = (i + 0.5f) / count
            drawRoundRect(
                color = if (fraction <= played) activeColor else restColor,
                topLeft = Offset(x, midY - h / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
internal fun WorkspaceMediaBubble(media: UiChatMedia) {
    var viewer by remember(media) { mutableStateOf(false) }
    if (media.kind == UiMediaKind.Voice && VoiceNoteActions(media.file, media.durationSeconds)) return
    when (media.kind) {
        UiMediaKind.Photo, UiMediaKind.Thumbnail, UiMediaKind.Avatar -> PhotoBubble(media) { viewer = true }
        UiMediaKind.Voice, UiMediaKind.Audio -> AudioBubble(media)
        UiMediaKind.Document -> DocumentBubble(media)
    }
    if (viewer) PhotoViewer(media.file, onClose = { viewer = false })
}

@Composable
private fun PhotoBubble(media: UiChatMedia, onOpenViewer: () -> Unit) {
    val p = workspacePalette.current
    val hasLoader = LocalChatMediaLoader.current != null
    val allowed = media.file?.allowed == true && hasLoader
    val geometry = workspaceGeometry()
    val thumbnailShape = RoundedCornerShape((geometry.bubbleRadius - 6.dp).coerceIn(4.dp,16.dp))
    val thumbState = mediaState(media.thumbnail, 1)
    // Without a thumbnail preview the full photo is fetched automatically so the bubble never
    // stays a bare "Photo / View photo" text placeholder.
    val autoLoadFull = media.thumbnail == null && allowed
    val fullState = mediaState(media.file, if (autoLoadFull) 1 else 0)
    val image = (thumbState as? UiMediaState.Cached)?.image ?: (fullState as? UiMediaState.Cached)?.image
    var revealed by remember(media) { mutableStateOf(!media.spoiler) }
    val openOrReveal = {
        if (!revealed) revealed = true else onOpenViewer()
    }
    val ratio = run {
        val w = media.file?.width ?: 0
        val h = media.file?.height ?: 0
        if (w > 0 && h > 0) (w.toFloat() / h.toFloat()).coerceIn(0.7f, 1.85f) else 4f / 3f
    }
    val interactive = Modifier.then(
        if (allowed) Modifier.clickable(role = Role.Button, onClickLabel = "Открыть фото") { openOrReveal() } else Modifier,
    )
    // Loading/error and decoded photo use exactly the same geometry. The
    // timeline does not jump when a thumbnail arrives or is reloaded.
    val frame = Modifier.widthIn(max = 260.dp).aspectRatio(ratio).clip(thumbnailShape)
    if (image != null) {
        Box(
            modifier = frame,
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = image,
                contentDescription = "Фото",
                modifier = Modifier.fillMaxSize().then(interactive).testTag("photoPreviewImage"),
                contentScale = ContentScale.Crop,
            )
            if (!revealed) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.58f)), contentAlignment = Alignment.Center) {
                    Text("Спойлер · показать", color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    } else {
        val downloading = (thumbState as? UiMediaState.Downloading) ?: (fullState as? UiMediaState.Downloading)
        // Cached(null) carries no bitmap: show a failure placeholder, never an endless spinner.
        fun isFailure(state: UiMediaState?): Boolean = when (state) {
            UiMediaState.Failed, UiMediaState.Unavailable, UiMediaState.TooLarge -> true
            is UiMediaState.Cached -> state.image == null
            else -> false
        }
        val failed = isFailure(thumbState) || isFailure(fullState)
        Box(
            modifier = frame
                .background(p.soft)
                .testTag("photoPreviewPlaceholder")
                .then(if (allowed && revealed) interactive else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!allowed) {
                    DesktopGlyphIcon(DesktopGlyph.Image, p.muted, Modifier.size(28.dp), strokeScale = 1f)
                    Text("Фото недоступно", color = p.outgoingMuted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                } else if (failed) {
                    DesktopGlyphIcon(DesktopGlyph.Image, p.muted, Modifier.size(28.dp), strokeScale = 1f)
                    Text("Не удалось загрузить фото", color = p.outgoingMuted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                } else {
                    CircularProgressIndicator(Modifier.size(22.dp), color = p.accent, strokeWidth = 2.dp)
                    val total = downloading?.total
                    if (downloading != null && total != null && total > 0) {
                        Text(
                            "Загрузка фото: ${(100 * downloading.downloaded.toDouble() / total).toInt().coerceIn(0, 100)}%",
                            color = p.outgoingMuted,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        Text("Загрузка фото…", color = p.outgoingMuted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
    if (!media.title.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = media.title,
            color = p.text,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Installed by the verified music workspace; no generic media path or download action is exposed. */
val LocalTelegramMusicAction = staticCompositionLocalOf<((UiMediaRef) -> Unit)?> { null }

@Composable
private fun AudioBubble(media: UiChatMedia) {
    val p = workspacePalette.current
    var request by remember(media) { mutableStateOf(0) }
    var version by remember(media) { mutableStateOf(0) }
    val state = mediaState(media.file, request)
    val available = media.file?.allowed == true && LocalChatMediaLoader.current != null
    val duration = media.durationSeconds?.takeIf { it > 0 }
    val progress = when (val s = state) {
        is UiMediaState.Downloading -> if (s.total != null && s.total > 0) (s.downloaded.toFloat() / s.total).coerceIn(0f, 1f) else 0f
        is UiMediaState.Cached -> 1f
        else -> 0f
    }
    val status = if (!available) "Недоступно здесь" else state?.let(::transferLabel)
    Column(
        modifier = Modifier.widthIn(max = 300.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (available) p.accent else p.soft),
                contentAlignment = Alignment.Center,
            ) {
                DesktopGlyphIcon(
                    glyph = if (media.kind == UiMediaKind.Voice) DesktopGlyph.Mic else DesktopGlyph.Music,
                    tint = if (available) p.onAccent else p.outgoingMuted,
                    modifier = Modifier.size(18.dp),
                    strokeScale = 1f,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (media.kind == UiMediaKind.Audio && !media.title.isNullOrBlank()) {
                    Text(
                        text = media.title,
                        color = p.text,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AudioWaveformStrip(
                    progress = progress,
                    activeColor = p.accent,
                    restColor = p.outgoingMuted.copy(alpha = 0.60f),
                    seed = media.file?.file ?: 0,
                    modifier = Modifier.fillMaxWidth().height(18.dp),
                )
                if (duration != null) {
                    Text(
                        text = durationLabel(duration),
                        color = p.outgoingMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                status?.let { Text(it, color = p.outgoingMuted, style = MaterialTheme.typography.bodySmall) }
            }
        }
        val play = LocalTelegramMusicAction.current
        val audio = media.file
        if (media.kind == UiMediaKind.Audio && audio?.allowed == true && audio.message != null && audio.musicProbe != null && play != null) {
            TextButton(onClick = { play(audio) }, modifier = Modifier.testTag("telegramAudioPlay-${audio.message}")) {
                Text("Играть")
            }
        }
        if (available) {
            when (state) {
                null, UiMediaState.Failed -> TextButton(onClick = { version++; request = version }) {
                    Text(if (request == 0) "Скачать" else "Повторить загрузку")
                }
                is UiMediaState.Downloading -> TextButton(onClick = { request = 0 }) { Text("Отменить загрузку") }
                else -> Unit
            }
        }
    }
}

@Composable
private fun DocumentBubble(media: UiChatMedia) {
    val p = workspacePalette.current
    var request by remember(media) { mutableStateOf(0) }
    var version by remember(media) { mutableStateOf(0) }
    val state = mediaState(media.file, request)
    val available = media.file?.allowed == true && LocalChatMediaLoader.current != null
    val status = if (!available) "Недоступно здесь" else state?.let(::transferLabel)
    val iconShape = RoundedCornerShape(workspaceGeometry().cardRadius.coerceIn(6.dp,12.dp))
    Column(
        modifier = Modifier.widthIn(max = 300.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier.size(36.dp).clip(iconShape).background(if (available) p.selection else p.soft),
                contentAlignment = Alignment.Center,
            ) {
                DesktopGlyphIcon(DesktopGlyph.File, tint = if (available) p.accentInk else p.outgoingMuted,
                    modifier = Modifier.size(19.dp), strokeScale = 1f)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = media.title?.takeIf { it.isNotBlank() } ?: "Документ",
                    color = p.text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val bytes = media.file?.bytes
                if (bytes != null && bytes > 0) {
                    Text(formatFileSize(bytes), color = p.outgoingMuted, style = MaterialTheme.typography.labelSmall)
                }
                status?.let { Text(it, color = p.outgoingMuted, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (available) {
            when (state) {
                null, UiMediaState.Failed -> TextButton(onClick = { version++; request = version }) {
                    Text(if (request == 0) "Скачать" else "Повторить загрузку")
                }
                is UiMediaState.Downloading -> TextButton(onClick = { request = 0 }) { Text("Отменить загрузку") }
                else -> Unit
            }
        }
    }
}

@Composable
private fun PhotoViewer(ref: UiMediaRef?, onClose: () -> Unit) {
    var attempts by remember(ref) { mutableStateOf(1) }
    val state = mediaState(ref, attempts)
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Column(Modifier.fillMaxSize().background(Color(0xFF19191D)).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text("Закрыть фото", color = Color.White) }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(12.dp), contentAlignment = Alignment.Center) {
                val image = (state as? UiMediaState.Cached)?.image
                val failure = state == UiMediaState.Failed || state == UiMediaState.Unavailable ||
                    state == UiMediaState.TooLarge || (state is UiMediaState.Cached && state.image == null)
                when {
                    image != null -> key(ref, attempts, LocalChatMediaLoader.current, image) {
                        ZoomablePhoto(image)
                    }
                    failure -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.testTag("photoViewerError"),
                    ) {
                        Text(state?.let(::transferLabel) ?: "Не удалось загрузить фото", color = Color.White)
                        Spacer(Modifier.height(10.dp))
                        if (state == UiMediaState.Failed || state is UiMediaState.Cached) {
                            TextButton(onClick = { attempts++ }) { Text("Повторить загрузку фото", color = Color.White) }
                        }
                    }
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(state?.let(::transferLabel) ?: "Загрузка фото…", color = Color.White)
                    }
                }
            }
        }
    }
}

private fun durationLabel(seconds: Int): String = "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')
private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> {
        val tenths = (bytes * 10L) / (1024L * 1024L)
        "${tenths / 10}.${tenths % 10} МБ"
    }
    bytes >= 1024L -> "${bytes / 1024L} КБ"
    else -> "$bytes Б"
}
private fun transferLabel(state: UiMediaState) = when (state) {
    UiMediaState.Unavailable -> "Медиа недоступно здесь."
    UiMediaState.TooLarge -> "Файл слишком большой для этой сборки."
    UiMediaState.Failed -> "Не удалось загрузить медиа."
    is UiMediaState.Cached -> if (state.image != null) "Фото готово" else "Загружено в кэш приложения"
    is UiMediaState.Downloading -> if (state.total != null && state.total > 0)
        "Загрузка: " + (100 * (state.downloaded.toDouble() / state.total).coerceIn(0.0, 1.0)).toInt() + "%"
        else "Загрузка…"
}
