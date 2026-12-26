package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.beykus.beygram.kmp.ui.UiMediaRef

@Immutable
data class UiVideoNoteData(
    val file: UiMediaRef?,
    val thumbnail: UiMediaRef? = null,
    val minithumbnailBytes: ByteArray? = null,
    val durationSeconds: Int = 0,
    val lengthPx: Int = 360,
    val isViewed: Boolean = true,
    val isSecret: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UiVideoNoteData) return false
        return file == other.file &&
            thumbnail == other.thumbnail &&
            (minithumbnailBytes contentEquals other.minithumbnailBytes) &&
            durationSeconds == other.durationSeconds &&
            lengthPx == other.lengthPx &&
            isViewed == other.isViewed &&
            isSecret == other.isSecret
    }

    override fun hashCode(): Int {
        var result = file?.hashCode() ?: 0
        result = 31 * result + (thumbnail?.hashCode() ?: 0)
        result = 31 * result + (minithumbnailBytes?.contentHashCode() ?: 0)
        result = 31 * result + durationSeconds
        result = 31 * result + lengthPx
        result = 31 * result + isViewed.hashCode()
        result = 31 * result + isSecret.hashCode()
        return result
    }
}

@Immutable
data class UiVideoNoteLabels(
    val videoNoteDescription: String,
    val playAction: String,
    val pauseAction: String,
    val downloadFailed: String,
    val unavailable: String,
    val playingState: String,
    val pausedState: String,
    val loadingState: String,
    val playbackFailed: String = "Не удалось воспроизвести",
    val durationLimit: String = "Максимальная длительность",
) {
    companion object {
        val English = UiVideoNoteLabels(
            videoNoteDescription = "Video message",
            playAction = "Play video message",
            pauseAction = "Pause video message",
            downloadFailed = "Download failed",
            unavailable = "Unavailable",
            playingState = "Playing",
            pausedState = "Paused",
            loadingState = "Downloading",
            playbackFailed = "Playback failed",
            durationLimit = "Maximum duration",
        )
        val Russian = UiVideoNoteLabels(
            videoNoteDescription = "Видеосообщение",
            playAction = "Воспроизвести кружочек",
            pauseAction = "Пауза",
            downloadFailed = "Ошибка загрузки",
            unavailable = "Недоступно",
            playingState = "Воспроизводится",
            pausedState = "На паузе",
            loadingState = "Загрузка",
        )
    }
}

/** Decodes TDLib's tiny JPEG minithumbnail bytes safely. */
expect suspend fun decodeVideoNoteMinithumbnail(bytes: ByteArray): ImageBitmap?

/** True only where a real video decoder surface exists (Android MediaPlayer or supported desktop FFmpeg build). */
expect fun videoNotePlaybackSupported(): Boolean

/** A platform-specific safe decoder limit; null means there is no additional SDK cap. */
expect fun videoNotePlaybackLimitSeconds(): Int?

/**
 * Platform-specific circular video playback surface.
 * - Android: `TextureView` with oval outline clip + `MediaPlayer`.
 * - Desktop: bounded native FFmpeg frames with Java Sound PCM; iOS: explicitly unavailable.
 */
@Composable
expect fun VideoNotePlatformSurface(
    privatePath: String?,
    videoBytes: ByteArray?,
    playing: Boolean,
    durationSeconds: Int,
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
)
