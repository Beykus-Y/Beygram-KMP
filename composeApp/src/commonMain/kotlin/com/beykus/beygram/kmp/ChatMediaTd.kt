package com.beykus.beygram.kmp

import io.xbot.tdlib.api.*

internal fun Chat.supportsAppMedia(): Boolean = type !is ChatTypeSecret && !hasProtectedContent
internal fun Message.isChatMedia() = when (content) {
    is MessagePhoto, is MessageVoiceNote, is MessageAudio, is MessageDocument,
    is MessageVideo, is MessageAnimation, is MessageSticker, is MessageVideoNote,
    -> true
    else -> false
}
internal fun File.mediaEvent() = ChatMediaFile(id, mediaSize(), local.downloadedPrefixSize,
    local.isDownloadingActive, local.isDownloadingCompleted, local.path)
private fun File.mediaSize(): Long? = maxOf(size, expectedSize).takeIf { it > 0 }

private fun File.mediaRef(chatId: Long, kind: ChatMediaKind, allowed: Boolean, width: Int = 0, height: Int = 0): ChatMediaRef? {
    if (id <= 0) return null
    val permitted = allowed && canReadChatMediaFiles && (local.canBeDownloaded || local.isDownloadingCompleted)
    return ChatMediaRef(chatId, id, kind, mediaSize(), width, height, permitted)
}

internal fun Chat.avatarRef(): ChatMediaRef? =
    photo?.small?.mediaRef(id, ChatMediaKind.Avatar, supportsAppMedia())

internal fun Message.mediaSummary(allowed: Boolean): ChatMediaSummary? {
    val verified = allowed && canBeSaved && selfDestructType == null &&
        ephemeralContent == null && restrictionInfo == null
    return when (val native = content) {
        is MessagePhoto -> {
            val candidates = native.photo.sizes.filter { validChatImageSize(it.width, it.height) }
                .sortedBy { it.width.toLong() * it.height }
            val full = candidates.lastOrNull { (it.photo.mediaSize() ?: 0L) <= 8 * 1024 * 1024 }
                ?: candidates.lastOrNull()
            val small = candidates.lastOrNull {
                it.width <= 480 && it.height <= 480 && (it.photo.mediaSize() ?: 0L) <= 2 * 1024 * 1024
            }
            ChatMediaSummary(ChatMediaKind.Photo,
                full?.photo?.mediaRef(chatId, ChatMediaKind.Photo, verified && !native.isSecret, full.width, full.height),
                small?.takeUnless { native.hasSpoiler || native.isSecret }
                    ?.let { it.photo.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
                spoiler = native.hasSpoiler,
            )
        }
        is MessageVoiceNote -> ChatMediaSummary(ChatMediaKind.Voice,
            native.voiceNote.voice.mediaRef(chatId, ChatMediaKind.Voice, verified),
            durationSeconds = native.voiceNote.duration)
        is MessageAudio -> ChatMediaSummary(ChatMediaKind.Audio,
            native.audio.audio.mediaRef(chatId, ChatMediaKind.Audio, verified),
            native.audio.albumCoverThumbnail?.let { it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
            native.audio.title.ifBlank { native.audio.fileName }, native.audio.duration)
        is MessageDocument -> ChatMediaSummary(ChatMediaKind.Document,
            native.document.document.mediaRef(chatId, ChatMediaKind.Document, verified),
            native.document.thumbnail?.let { it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
            native.document.fileName)
        is MessageVideo -> {
            val video = native.video
            ChatMediaSummary(ChatMediaKind.Document,
                video.video.mediaRef(chatId, ChatMediaKind.Document, verified && !native.isSecret, video.width, video.height),
                video.thumbnail?.let { it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
                video.fileName.ifBlank { null }, video.duration, native.hasSpoiler)
        }
        is MessageAnimation -> {
            val animation = native.animation
            ChatMediaSummary(ChatMediaKind.Document,
                animation.animation.mediaRef(chatId, ChatMediaKind.Document, verified && !native.isSecret, animation.width, animation.height),
                animation.thumbnail?.let { it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
                animation.fileName.ifBlank { null }, animation.duration, native.hasSpoiler)
        }
        is MessageSticker -> {
            val sticker = native.sticker
            val webm = sticker.format is StickerFormatWebm
            ChatMediaSummary(ChatMediaKind.Document,
                sticker.sticker.mediaRef(chatId, ChatMediaKind.Document, verified && !webm, sticker.width, sticker.height),
                sticker.thumbnail?.let { it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height) },
                name = null)
        }
        is MessageVideoNote -> {
            val videoNote = native.videoNote
            ChatMediaSummary(ChatMediaKind.Document,
                videoNote.video.mediaRef(chatId, ChatMediaKind.Document, verified && !native.isSecret, videoNote.length, videoNote.length),
                if (!native.isSecret) videoNote.thumbnail?.let {
                    it.file.mediaRef(chatId, ChatMediaKind.Thumbnail, verified, it.width, it.height)
                } else null,
                durationSeconds = videoNote.duration)
        }
        else -> null
    }
}

internal fun MessageContent.chatBody(): String = when (this) {
    is MessageText -> text.text
    is MessagePhoto -> caption.text
    is MessageVideo -> caption.text
    is MessageAnimation -> caption.text
    is MessageAudio -> caption.text
    is MessageVoiceNote -> caption.text
    is MessageDocument -> caption.text
    else -> "[Media]"
}

internal fun Message.chatBody(): String = content.chatBody()

/**
 * Human-readable chat-list preview. Captions win when present; otherwise the preview names
 * the content kind instead of showing the unhelpful "[Media]" placeholder.
 */
internal fun MessageContent.previewText(): String = when (this) {
    is MessageText -> text.text
    is MessagePhoto -> caption.text.ifBlank { "Фото" }
    is MessageVideo -> caption.text.ifBlank { "Видео" }
    is MessageAnimation -> caption.text.ifBlank { "GIF" }
    is MessageVideoNote -> "Кружочек"
    is MessageVoiceNote -> caption.text.ifBlank { "Голосовое" }
    is MessageSticker -> "Стикер"
    is MessageDocument -> caption.text.ifBlank { "Файл" }
    is MessageAudio -> caption.text.ifBlank { "Аудио" }
    is MessageLocation -> "Геопозиция"
    is MessageContact -> "Контакт"
    is MessagePoll -> "Опрос"
    is MessageDice -> "Кубик"
    is MessageCall -> "Звонок"
    is MessageGame -> "Игра"
    is MessageInvoice -> "Счёт"
    is MessageStory -> "История"
    else -> chatBody().takeUnless { it == "[Media]" } ?: "Сообщение"
}

internal fun Message.previewText(): String = content.previewText()
