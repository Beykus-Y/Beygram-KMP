package com.beykus.beygram.kmp.stickers

import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.canReadChatMediaFiles
import io.xbot.tdlib.api.File
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.MessageSticker
import io.xbot.tdlib.api.MessageVideoNote
import io.xbot.tdlib.api.StickerFormatTgs
import io.xbot.tdlib.api.StickerFormatWebm
import io.xbot.tdlib.api.StickerFormatWebp

internal fun Message.isStickerOrVideoNote(): Boolean =
    content is MessageSticker || content is MessageVideoNote

private fun File.sizeOrNull(): Long? = maxOf(size, expectedSize).takeIf { it > 0L }

private fun File.scopedRef(
    chatId: Long,
    kind: ChatMediaKind,
    allowed: Boolean,
    width: Int = 0,
    height: Int = 0,
    messageId: Long? = null,
    revision: Long = 0L,
): ChatMediaRef? {
    if (id <= 0) return null
    val permitted = allowed && canReadChatMediaFiles &&
        (local.canBeDownloaded || local.isDownloadingCompleted)
    return ChatMediaRef(
        chatId = chatId,
        fileId = id,
        kind = kind,
        sizeBytes = sizeOrNull(),
        width = width,
        height = height,
        canDownload = permitted,
        messageId = messageId,
        revision = revision,
    )
}

internal fun Message.extractStickerSummary(allowed: Boolean, revision: Long): ChatStickerSummary? {
    val native = content as? MessageSticker ?: return null
    val verified = allowed && canBeSaved && selfDestructType == null &&
        ephemeralContent == null && restrictionInfo == null
    val sticker = native.sticker
    val format = when (sticker.format) {
        is StickerFormatTgs -> StickerFormatKind.Tgs
        is StickerFormatWebm -> StickerFormatKind.Webm
        is StickerFormatWebp -> StickerFormatKind.Webp
    }
    return ChatStickerSummary(
        format = format,
        file = sticker.sticker.scopedRef(
            chatId = chatId,
            kind = ChatMediaKind.Document,
            allowed = verified && format != StickerFormatKind.Webm,
            width = sticker.width,
            height = sticker.height,
            messageId = id,
            revision = revision,
        ),
        thumbnail = sticker.thumbnail?.let { thumb ->
            thumb.file.scopedRef(
                chatId = chatId,
                kind = ChatMediaKind.Thumbnail,
                allowed = verified,
                width = thumb.width,
                height = thumb.height,
                messageId = id,
                revision = revision,
            )
        },
        emoji = if (verified) sticker.emoji else "",
        width = sticker.width,
        height = sticker.height,
        isPremium = native.isPremium,
    )
}

internal fun Message.extractVideoNoteSummary(allowed: Boolean, revision: Long): ChatVideoNoteSummary? {
    val native = content as? MessageVideoNote ?: return null
    val verified = allowed && canBeSaved && !native.isSecret && selfDestructType == null &&
        ephemeralContent == null && restrictionInfo == null
    val vn = native.videoNote
    return ChatVideoNoteSummary(
        file = vn.video.scopedRef(
            chatId = chatId,
            kind = ChatMediaKind.Document,
            allowed = verified,
            width = vn.length,
            height = vn.length,
            messageId = id,
            revision = revision,
        ),
        thumbnail = if (verified) {
            vn.thumbnail?.let { thumb ->
                thumb.file.scopedRef(
                    chatId = chatId,
                    kind = ChatMediaKind.Thumbnail,
                    allowed = verified,
                    width = thumb.width,
                    height = thumb.height,
                    messageId = id,
                    revision = revision,
                )
            }
        } else null,
        minithumbnail = if (verified) vn.minithumbnail?.data?.takeIf { it.size <= 16 * 1024 } else null,
        durationSeconds = vn.duration,
        lengthPx = vn.length,
        isViewed = native.isViewed,
        isSecret = native.isSecret,
    )
}
