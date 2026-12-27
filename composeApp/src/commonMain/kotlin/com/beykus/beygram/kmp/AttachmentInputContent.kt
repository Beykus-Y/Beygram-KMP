package com.beykus.beygram.kmp

import io.xbot.tdlib.api.*
import com.beykus.beygram.kmp.ui.ATTACHMENT_CAPTION_LIMIT
import com.beykus.beygram.kmp.ui.attachmentCaptionLength

/** One local input path, one explicit native content variant, one upload lease. */
internal fun attachmentInputContent(document: LocalDocument, kind: AttachmentKind, caption: String = ""): InputMessageContent {
    if (attachmentCaptionLength(caption) > ATTACHMENT_CAPTION_LIMIT) throw DocumentNotQueuedException()
    val formatted = FormattedText(text = caption)
    val file = InputFileLocal(path = document.path)
    if (kind == AttachmentKind.Document) return InputMessageDocument(
        document = InputDocument(document = file, disableContentTypeDetection = true),
        caption = formatted,
    )
    if (kind == AttachmentKind.Video) {
        val video = document.video ?: throw DocumentNotQueuedException()
        if (!validAttachmentVideo(video.width, video.height, video.durationSeconds, video.sizeBytes) ||
            document.sizeBytes != video.sizeBytes) throw DocumentNotQueuedException()
        return InputMessageVideo(video = InputVideo(video = file, width = video.width, height = video.height,
            duration = video.durationSeconds, supportsStreaming = video.supportsStreaming), caption = formatted)
    }
    val photo = document.photo ?: throw DocumentNotQueuedException()
    require(validAttachmentPhoto(photo.width, photo.height, photo.sizeBytes ?: document.sizeBytes ?: 0L))
    return InputMessagePhoto(photo = InputPhoto(photo = photo.nativePath?.let { InputFileLocal(path = it) } ?: file,
        width = photo.width, height = photo.height), caption = formatted)
}
