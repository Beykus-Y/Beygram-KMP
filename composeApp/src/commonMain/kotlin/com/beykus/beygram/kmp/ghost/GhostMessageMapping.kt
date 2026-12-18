package com.beykus.beygram.kmp.ghost

import com.beykus.beygram.kmp.TextRow
import com.beykus.beygram.kmp.TextStatus
import com.beykus.beygram.kmp.chatBody
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.MessageSendingStateFailed
import io.xbot.tdlib.api.MessageSendingStatePending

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
