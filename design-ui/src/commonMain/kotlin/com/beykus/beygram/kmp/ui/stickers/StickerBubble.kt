package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.workspacePalette
import kotlinx.coroutines.delay

@Immutable
data class UiStickerLabels(
    val stickerDescription: String,
    val webmBadge: String,
    val fallbackText: String,
) {
    companion object {
        val English = UiStickerLabels(
            stickerDescription = "Sticker",
            webmBadge = "WEBM",
            fallbackText = "Sticker",
        )
        val Russian = UiStickerLabels(
            stickerDescription = "Стикер",
            webmBadge = "WEBM",
            fallbackText = "Стикер",
        )
    }
}

/** False while the chat is hidden under the Music screen: stickers pause instead of animating off-screen. */
val LocalChatPlaybackActiveUi = staticCompositionLocalOf { true }

/**
 * Isolated Composable for rendering sticker messages without a bubble background:
 * - `.webp`: static or animated WebP
 * - `.tgs`: gzipped Lottie vector animation
 * - `.webm`: graceful thumbnail / emoji fallback without crashing
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerMessageBubble(
    sticker: UiStickerData,
    modifier: Modifier = Modifier,
    maxSize: Dp = 160.dp,
    playing: Boolean = true,
    predecoded: DecodedSticker? = null,
    labels: UiStickerLabels = UiStickerLabels.Russian,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
) {
    val p = workspacePalette.current
    val chatPlaybackActive = LocalChatPlaybackActiveUi.current
    val chatMediaLoader = LocalChatMediaLoader.current
    val rawMediaLoader = LocalRawMediaLoader.current
    val boxSize = remember(sticker.width, sticker.height, maxSize) {
        fittedStickerSize(sticker.width, sticker.height, maxSize)
    }

    val thumbnailState by key(sticker.thumbnail, chatMediaLoader) {
        produceState<UiMediaState?>(null) {
            val thumb = sticker.thumbnail
            if (thumb != null && thumb.allowed && chatMediaLoader != null) {
                chatMediaLoader.load(thumb).collect { value = it }
            }
        }
    }

    val isWebm = sticker.format == UiStickerFormat.Webm
    val rawState by key(sticker.file, sticker.format, rawMediaLoader) {
        produceState<RawMediaState?>(null) {
            val file = sticker.file
            if (!isWebm && file != null && file.allowed && rawMediaLoader != null) {
                rawMediaLoader.loadRaw(file).collect { value = it }
            }
        }
    }

    // Fallback to LocalChatMediaLoader for static WebP when RawMediaLoader is not supplied
    val imageFallbackState by key(sticker.file, sticker.format, rawMediaLoader, chatMediaLoader) {
        produceState<UiMediaState?>(null) {
            val file = sticker.file
            if (sticker.format == UiStickerFormat.Webp && rawMediaLoader == null &&
                file != null && file.allowed && chatMediaLoader != null
            ) {
                chatMediaLoader.load(file).collect { value = it }
            }
        }
    }

    val rawBytes = (rawState as? RawMediaState.Ready)?.bytes
    val decoded by produceState<DecodedSticker?>(predecoded, predecoded, rawBytes, sticker.format) {
        value = when {
            predecoded != null -> predecoded
            isWebm || rawBytes == null -> null
            else -> decodeStickerPayload(sticker.format, rawBytes)
        }
    }
    val resolvedDecoded = if (predecoded == null && (isWebm || rawBytes == null)) null else decoded

    val clickModifier = if (onClick != null || onLongPress != null) {
        Modifier.combinedClickable(
            role = Role.Button,
            onClick = { onClick?.invoke() },
            onLongClick = onLongPress,
        )
    } else {
        Modifier
    }

    val accessibilityLabel = buildString {
        append(labels.stickerDescription)
        sticker.emoji?.takeIf { it.isNotBlank() }?.let { append(' ').append(it) }
    }

    Box(
        modifier = modifier
            .size(boxSize)
            .then(clickModifier)
            .semantics { contentDescription = accessibilityLabel },
        contentAlignment = Alignment.Center,
    ) {
        val thumbBitmap = (thumbnailState as? UiMediaState.Cached)?.image
        val fallbackWebpBitmap = (imageFallbackState as? UiMediaState.Cached)?.image

        when (val resolved = resolvedDecoded) {
            is DecodedSticker.LottieTgs -> TgsLottieCanvas(
                animation = resolved.animation,
                playing = playing && chatPlaybackActive,
                modifier = Modifier.fillMaxSize(),
            )
            is DecodedSticker.AnimatedFrames -> AnimatedWebpFrames(
                frames = resolved.frames,
                durationsMs = resolved.durationsMs,
                playing = playing && chatPlaybackActive,
                modifier = Modifier.fillMaxSize(),
            )
            is DecodedSticker.StaticImage -> Image(
                bitmap = resolved.bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
            DecodedSticker.WebmFallback, null -> when {
                fallbackWebpBitmap != null -> Image(
                    bitmap = fallbackWebpBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
                thumbBitmap != null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                        Image(
                            bitmap = thumbBitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                        if (isWebm) {
                            Text(
                                text = labels.webmBadge,
                                color = p.onAccent,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(p.accent.copy(alpha = 0.85f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                rawState is RawMediaState.Downloading || thumbnailState is UiMediaState.Downloading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = p.accent,
                        strokeWidth = 2.dp,
                    )
                }
                else -> {
                    val text = sticker.emoji?.takeIf { it.isNotBlank() } ?: labels.fallbackText
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(p.soft)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (isWebm && sticker.emoji.isNullOrBlank()) labels.webmBadge else text,
                            color = p.muted,
                            style = if (sticker.emoji?.isNotBlank() == true) {
                                MaterialTheme.typography.headlineLarge
                            } else {
                                MaterialTheme.typography.labelLarge
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TgsLottieCanvas(
    animation: TgsLottieAnimation,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    var currentFrame by remember(animation) { mutableStateOf(animation.inPoint) }

    LaunchedEffect(animation, playing) {
        if (!playing) {
            currentFrame = animation.inPoint
            return@LaunchedEffect
        }
        var startNanos = -1L
        val total = animation.totalFrames
        val durationNanos = (animation.durationMs * 1_000_000L).coerceAtLeast(16_000_000L)
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) startNanos = frameNanos
                val elapsed = (frameNanos - startNanos) % durationNanos
                val progress = elapsed.toFloat() / durationNanos.toFloat()
                currentFrame = animation.inPoint + progress * total
            }
        }
    }

    Canvas(modifier = modifier) {
        drawTgsFrame(animation, currentFrame)
    }
}

@Composable
private fun AnimatedWebpFrames(
    frames: List<androidx.compose.ui.graphics.ImageBitmap>,
    durationsMs: List<Int>,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    if (frames.isEmpty()) return
    var index by remember(frames) { mutableIntStateOf(0) }
    LaunchedEffect(frames, playing) {
        if (!playing || frames.size <= 1) {
            index = 0
            return@LaunchedEffect
        }
        while (true) {
            val wait = durationsMs.getOrElse(index) { 40 }.coerceIn(16, 1000).toLong()
            delay(wait)
            index = (index + 1) % frames.size
        }
    }
    Image(
        bitmap = frames[index.coerceIn(0, frames.lastIndex)],
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Fit,
    )
}

internal fun fittedStickerSize(width: Int, height: Int, maxSize: Dp): DpSize {
    if (width <= 0 || height <= 0) return DpSize(maxSize, maxSize)
    return if (width >= height) {
        val ratio = (height.toFloat() / width.toFloat()).coerceIn(0.25f, 1f)
        DpSize(maxSize, maxSize * ratio)
    } else {
        val ratio = (width.toFloat() / height.toFloat()).coerceIn(0.25f, 1f)
        DpSize(maxSize * ratio, maxSize)
    }
}
