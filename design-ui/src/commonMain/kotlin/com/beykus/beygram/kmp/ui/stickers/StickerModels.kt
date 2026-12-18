package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.beykus.beygram.kmp.ui.UiMediaRef

enum class UiStickerFormat { Webp, Tgs, Webm }

@Immutable
data class UiStickerData(
    val format: UiStickerFormat,
    val file: UiMediaRef?,
    val thumbnail: UiMediaRef? = null,
    val emoji: String? = null,
    val width: Int = 512,
    val height: Int = 512,
    val isPremium: Boolean = false,
)

sealed interface DecodedSticker {
    data class StaticImage(val bitmap: ImageBitmap) : DecodedSticker
    data class AnimatedFrames(val frames: List<ImageBitmap>, val durationsMs: List<Int>) : DecodedSticker
    data class LottieTgs(val animation: TgsLottieAnimation) : DecodedSticker
    data object WebmFallback : DecodedSticker
}

internal const val MAX_STICKER_DIMENSION = 2048
internal const val MAX_STICKER_PIXELS = 4_000_000L
internal const val MAX_TGS_JSON_BYTES = 2 * 1024 * 1024
internal const val MAX_ANIMATED_WEBP_FRAMES = 120

internal fun isValidStickerDimensions(width: Int, height: Int): Boolean =
    width in 1..MAX_STICKER_DIMENSION &&
        height in 1..MAX_STICKER_DIMENSION &&
        width.toLong() * height <= MAX_STICKER_PIXELS

/** Decodes static or animated WebP sticker bytes into Compose [ImageBitmap] frames. */
expect suspend fun decodeWebpSticker(bytes: ByteArray): DecodedSticker?

/** Decompresses gzipped `.tgs` (or plain UTF-8 Lottie JSON) safely up to [MAX_TGS_JSON_BYTES]. */
expect suspend fun decompressTgsBytes(bytes: ByteArray): String?

/** Decodes raw bytes of any supported sticker format without throwing on malformed input. */
suspend fun decodeStickerPayload(format: UiStickerFormat, bytes: ByteArray): DecodedSticker? = when (format) {
    UiStickerFormat.Webp -> runCatching { decodeWebpSticker(bytes) }.getOrNull()
    UiStickerFormat.Tgs -> runCatching {
        val json = decompressTgsBytes(bytes) ?: return@runCatching null
        parseTgsLottie(json)?.let { DecodedSticker.LottieTgs(it) }
    }.getOrNull()
    UiStickerFormat.Webm -> DecodedSticker.WebmFallback
}
