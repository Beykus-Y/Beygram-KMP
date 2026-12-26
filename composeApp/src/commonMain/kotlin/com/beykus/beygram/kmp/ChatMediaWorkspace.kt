package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map

internal fun ChatMediaRef.workspaceRef() = UiMediaRef(chatId, fileId, UiMediaKind.valueOf(kind.name),
    sizeBytes, width, height, canDownload, messageId, revision,musicProbe)
internal fun ChatMediaSummary.workspaceMedia() = UiChatMedia(UiMediaKind.valueOf(kind.name),
    file?.workspaceRef(), thumbnail?.workspaceRef(), name, durationSeconds, spoiler)
internal fun mediaLoader(gateway: Telegram): UiMediaLoader? {
    val media = gateway as? ChatMediaGateway ?: return null
    return UiMediaLoader { ref ->
        val model = ChatMediaRef(ref.chat, ref.file, ChatMediaKind.valueOf(ref.kind.name),
            ref.bytes, ref.width, ref.height, ref.allowed, ref.message, ref.revision,ref.musicProbe)
        media.transferMedia(model).map { state ->
            when (state) {
                ChatMediaTransfer.Unavailable -> UiMediaState.Unavailable
                ChatMediaTransfer.TooLarge -> UiMediaState.TooLarge
                ChatMediaTransfer.Failed -> UiMediaState.Failed
                is ChatMediaTransfer.Downloading -> UiMediaState.Downloading(state.downloaded,state.total)
                is ChatMediaTransfer.Cached -> {
                    val bytes = state.imageBytes
                    when {
                        bytes != null -> {
                            val bitmap = try { decodeChatMedia(bytes) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                            bitmap?.let { UiMediaState.Cached(it) } ?: UiMediaState.Failed
                        }
                        state.voiceBytes != null -> UiMediaState.Cached()
                        else -> UiMediaState.Failed
                    }
                }
            }
        }
    }
}
