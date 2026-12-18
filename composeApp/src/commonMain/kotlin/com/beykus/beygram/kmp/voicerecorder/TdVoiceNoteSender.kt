package com.beykus.beygram.kmp.voicerecorder

import com.beykus.beygram.kmp.DocumentUploads
import com.beykus.beygram.kmp.LocalDocument
import com.beykus.beygram.kmp.UploadKey
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class TdVoiceNoteSender(
    private val td: TdClient,
    private val accountRoot: String,
    private val uploads: DocumentUploads,
) : VoiceRecorderGateway {
    override suspend fun sendVoiceNote(chatId: Long, voiceNote: RecordedVoiceNote, caption: String): Result<Unit> =
        withContext(NonCancellable) {
            runCatching {
                val route = voiceRouteRoot(accountRoot, chatId)
                require(chatId != 0L && td.authorizationState.value is AuthorizationStateReady)
                require(ownedOpusDraft(route, voiceNote.path) && voiceNote.mimeType == "audio/ogg") { "Invalid or foreign voice draft" }
                require(voiceNote.durationSeconds in 1..MAX_VOICE_SECONDS)
                val message = try {
                    withTimeout(15_000) {
                        td.send(SendMessage(chatId = chatId, inputMessageContent = InputMessageVoiceNote(
                            voiceNote = InputVoiceNote(voiceNote = InputFileLocal(path = voiceNote.path),
                                duration = voiceNote.durationSeconds, waveform = voiceNote.waveform),
                            caption = caption.takeIf { it.isNotBlank() }?.let { FormattedText(text = it) },
                        )))
                    }
                } catch (rejected: TdException) {
                    throw rejected
                } catch (_: Exception) {
                    // TDLib may still be reading it; do not delete/retry on an ambiguous response.
                    throw VoiceSubmissionUnknown()
                }
                val owned = LocalDocument(voiceNote.path, "voice-note.ogg",
                    discardCopy = { discardOwnedDraft(route, voiceNote.path) })
                if (message.sendingState is MessageSendingStatePending) {
                    uploads.bind(UploadKey(chatId, message.id), owned)
                } else {
                    owned.discardUnsubmittedCopy()
                }
                Unit
            }
        }
}
