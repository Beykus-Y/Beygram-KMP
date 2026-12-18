package com.beykus.beygram.kmp

import io.xbot.tdlib.api.*

internal fun Chat.supportsAppMedia(): Boolean = type !is ChatTypeSecret && !hasProtectedContent
internal fun Message.isChatMedia() = when (content) {
    is MessagePhoto, is MessageVoiceNote, is MessageAudio, is MessageDocument -> true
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
        else -> null
    }
}

internal fun MessageContent.chatBody(): String = when (this) {
    is MessageText -> text.text
    is MessagePhoto -> caption.text
    is MessageAudio -> caption.text
    is MessageVoiceNote -> caption.text
    is MessageDocument -> caption.text
    else -> "[Media]"
}

internal fun Message.chatBody(): String = content.chatBody()
