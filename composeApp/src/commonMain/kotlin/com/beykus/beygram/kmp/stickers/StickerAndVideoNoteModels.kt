package com.beykus.beygram.kmp.stickers

import com.beykus.beygram.kmp.ChatMediaRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

enum class StickerFormatKind { Webp, Tgs, Webm }

data class ChatStickerSummary(
    val format: StickerFormatKind,
    val file: ChatMediaRef?,
    val thumbnail: ChatMediaRef? = null,
    val emoji: String = "",
    val width: Int = 512,
    val height: Int = 512,
    val isPremium: Boolean = false,
)

data class ChatVideoNoteSummary(
    val file: ChatMediaRef?,
    val thumbnail: ChatMediaRef? = null,
    val minithumbnail: ByteArray? = null,
    val durationSeconds: Int = 0,
    val lengthPx: Int = 360,
    val isViewed: Boolean = true,
    val isSecret: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChatVideoNoteSummary) return false
        return file == other.file &&
            thumbnail == other.thumbnail &&
            (minithumbnail contentEquals other.minithumbnail) &&
            durationSeconds == other.durationSeconds &&
            lengthPx == other.lengthPx &&
            isViewed == other.isViewed &&
            isSecret == other.isSecret
    }

    override fun hashCode(): Int {
        var result = file?.hashCode() ?: 0
        result = 31 * result + (thumbnail?.hashCode() ?: 0)
        result = 31 * result + (minithumbnail?.contentHashCode() ?: 0)
        result = 31 * result + durationSeconds
        result = 31 * result + lengthPx
        result = 31 * result + isViewed.hashCode()
        result = 31 * result + isSecret.hashCode()
        return result
    }
}

data class RichMediaMessage(
    val id: Long,
    val chatId: Long,
    val outgoing: Boolean,
    val text: String,
    val sticker: ChatStickerSummary? = null,
    val videoNote: ChatVideoNoteSummary? = null,
    val presentationRef: ChatMediaRef? = null,
)

sealed interface RawMediaTransfer {
    data object Unavailable : RawMediaTransfer
    data object TooLarge : RawMediaTransfer
    data class Downloading(val downloaded: Long, val total: Long?) : RawMediaTransfer
    data class Ready(val bytes: ByteArray?, val privatePath: String? = null) : RawMediaTransfer
    data object Failed : RawMediaTransfer
}

/**
 * Isolated gateway contract for TDLib sticker and video note messages and raw media transfers.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface StickerAndVideoNoteGateway {
    suspend fun richMediaHistory(chatId: Long, limit: Int = 50, fromMessageId: Long = 0): List<RichMediaMessage> = emptyList()
    fun observeRichMediaPermission(ref: ChatMediaRef): Flow<Boolean> = flowOf(false)
    fun isRichMediaPermissionCurrent(ref: ChatMediaRef): Boolean = false
    fun transferRawMedia(ref: ChatMediaRef): Flow<RawMediaTransfer> = flowOf(RawMediaTransfer.Unavailable)
}

internal expect suspend fun validatedAccountMediaPath(
    accountRoot: String,
    path: String,
    limit: Int,
): String?
