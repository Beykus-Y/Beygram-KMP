package com.beykus.beygram.kmp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Visibility must be verified by TDLib. Unknown is not eligible for an automatic transfer. */
enum class ChatMediaKind { Avatar, Thumbnail, Photo, Voice, Audio, Document }

data class ChatMediaRef(
    val chatId: Long,
    val fileId: Int,
    val kind: ChatMediaKind,
    val sizeBytes: Long?,
    val width: Int = 0,
    val height: Int = 0,
    val canDownload: Boolean = false,
    val messageId: Long? = null,
    val revision: Long = 0,
    val musicProbe: Long? = null,
) {
    internal val byteLimit: Int get() = when (kind) {
        ChatMediaKind.Avatar, ChatMediaKind.Thumbnail -> 2 * 1024 * 1024
        ChatMediaKind.Photo -> 8 * 1024 * 1024
        ChatMediaKind.Voice -> VOICE_LIMIT
        ChatMediaKind.Audio, ChatMediaKind.Document -> 32 * 1024 * 1024
    }
    internal val isVoice: Boolean get() = kind == ChatMediaKind.Voice
    internal val isImage: Boolean get() = when (kind) {
        ChatMediaKind.Avatar, ChatMediaKind.Thumbnail, ChatMediaKind.Photo -> true
        else -> false
    }
}

data class ChatMediaSummary(
    val kind: ChatMediaKind,
    val file: ChatMediaRef?,
    val thumbnail: ChatMediaRef? = null,
    val name: String? = null,
    val durationSeconds: Int? = null,
    val spoiler: Boolean = false,
)

sealed interface ChatMediaTransfer {
    data object Unavailable : ChatMediaTransfer
    data object TooLarge : ChatMediaTransfer
    data class Downloading(val downloaded: Long, val total: Long?) : ChatMediaTransfer
    data class Cached(val imageBytes: ByteArray?, val voiceBytes: ByteArray? = null) : ChatMediaTransfer {
        override fun toString() = "Cached(redacted)"
    }
    data object Failed : ChatMediaTransfer
}

/** File paths and original TD objects remain private to the adapter. */
interface ChatMediaGateway {
    /** Reject stale grants immediately before a prepared decoder can produce audio. */
    fun voiceStillAllowed(ref: ChatMediaRef): Boolean = false
    suspend fun validateVoice(ref: ChatMediaRef): Boolean = false
    suspend fun reportVoiceStarted(ref: ChatMediaRef) {}
    fun transferMedia(ref: ChatMediaRef): Flow<ChatMediaTransfer> = flowOf(ChatMediaTransfer.Unavailable)
}

internal expect suspend fun decodeChatMedia(image: ByteArray): androidx.compose.ui.graphics.ImageBitmap?
internal fun validChatImageSize(width: Int, height: Int): Boolean =
    width in 1..2048 && height in 1..2048 && width.toLong() * height <= 4_000_000L
