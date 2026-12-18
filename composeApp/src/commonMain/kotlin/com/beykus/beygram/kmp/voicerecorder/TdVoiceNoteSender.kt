package com.beykus.beygram.kmp.voicerecorder

import io.xbot.tdlib.api.FormattedText
import io.xbot.tdlib.api.InputFileLocal
import io.xbot.tdlib.api.InputMessageVoiceNote
import io.xbot.tdlib.api.InputVoiceNote
import io.xbot.tdlib.api.SendMessage
import io.xbot.tdlib.client.TdClient

internal class TdVoiceNoteSender(
    private val td: TdClient,
    private val accountRoot: String,
) : VoiceRecorderGateway {

    override suspend fun sendVoiceNote(
        chatId: Long,
        voiceNote: RecordedVoiceNote,
        caption: String,
    ): Result<Unit> = runCatching {
        require(chatId != 0L) { "Invalid chat id" }
        require(ownedOpusDraft(accountRoot, voiceNote.path) && voiceNote.mimeType == "audio/ogg") { "Invalid or foreign voice draft" }
        require(voiceNote.durationSeconds in 1..MAX_VOICE_SECONDS) { "Voice note duration must be positive" }
        td.send(
            SendMessage(
                chatId = chatId,
                inputMessageContent = InputMessageVoiceNote(
                    voiceNote = InputVoiceNote(
                        voiceNote = InputFileLocal(path = voiceNote.path),
                        duration = voiceNote.durationSeconds,
                        waveform = voiceNote.waveform,
                    ),
                    caption = caption.takeIf { it.isNotBlank() }?.let { FormattedText(text = it) },
                ),
            )
        )
        Unit
    }
}
