package com.beykus.beygram.kmp.ghost

import com.beykus.beygram.kmp.TextRow
import com.beykus.beygram.kmp.TextStatus
import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.hasConcealedDisplayText
import io.xbot.tdlib.api.*

internal fun TextStatus.toGhostStatus(): GhostMessageStatus = when (this) {
    TextStatus.Sent -> GhostMessageStatus.Sent
    TextStatus.Pending -> GhostMessageStatus.Pending
    TextStatus.Failed -> GhostMessageStatus.Failed
}

internal fun GhostMessageStatus.toTextStatus(): TextStatus = when (this) {
    GhostMessageStatus.Sent -> TextStatus.Sent
    GhostMessageStatus.Pending -> TextStatus.Pending
    GhostMessageStatus.Failed -> TextStatus.Failed
}

internal fun TextRow.toGhostSnapshot(): GhostMessageSnapshot =
    GhostMessageSnapshot(id = id, body = body, outgoing = outgoing, status = status.toGhostStatus())

/**
 * Match the Android Chat Memory safety boundary. Unknown/service content does not
 * acquire a retained text snapshot merely because the UI has a fallback label.
 */
internal fun Message.canEnterGhostArchive(): Boolean =
    canBeSaved && receiverId == null && selfDestructType == null &&
        ephemeralContent == null && restrictionInfo == null &&
        when (val payload = content) {
            is MessageText, is MessageAudio, is MessageVoiceNote, is MessageDocument -> true
            is MessagePhoto -> !payload.isSecret
            is MessageVideo -> !payload.isSecret
            is MessageAnimation -> !payload.isSecret
            else -> false
        }

/** Retention-only tightening: a concealed edit must never resurrect an earlier
 * raw body. Do not reuse this as a media/music/notification eligibility gate. */
internal fun Message.canRetainGhostBody(): Boolean =
    canEnterGhostArchive() && !content.hasConcealedDisplayText()

internal fun Chat.canEnterGhostArchive(): Boolean =
    type !is ChatTypeSecret && !hasProtectedContent && messageAutoDeleteTime == 0

internal fun Message.toGhostSnapshot(): GhostMessageSnapshot = GhostMessageSnapshot(
    id = id,
    body = chatBody(),
    outgoing = isOutgoing,
    status = when (sendingState) {
        is MessageSendingStatePending -> GhostMessageStatus.Pending
        is MessageSendingStateFailed -> GhostMessageStatus.Failed
        else -> GhostMessageStatus.Sent
    },
)
