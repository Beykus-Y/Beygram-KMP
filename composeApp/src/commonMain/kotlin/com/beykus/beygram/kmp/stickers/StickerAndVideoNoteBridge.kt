package com.beykus.beygram.kmp.stickers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.mediaLoader
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.stickers.LocalRawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.RawMediaState
import com.beykus.beygram.kmp.ui.stickers.StickerMessageBubble
import com.beykus.beygram.kmp.ui.stickers.UiStickerData
import com.beykus.beygram.kmp.ui.stickers.UiStickerFormat
import com.beykus.beygram.kmp.ui.stickers.UiStickerLabels
import com.beykus.beygram.kmp.ui.videonotes.UiVideoNoteData
import com.beykus.beygram.kmp.ui.videonotes.UiVideoNoteLabels
import com.beykus.beygram.kmp.ui.videonotes.VideoNoteMessageBubble
import com.beykus.beygram.kmp.workspaceRef
import kotlinx.coroutines.flow.map

private val LocalRichMediaGateway = staticCompositionLocalOf<StickerAndVideoNoteGateway?> { null }

fun ChatStickerSummary.toUiStickerData(): UiStickerData = UiStickerData(
    format = when (format) {
        StickerFormatKind.Webp -> UiStickerFormat.Webp
        StickerFormatKind.Tgs -> UiStickerFormat.Tgs
        StickerFormatKind.Webm -> UiStickerFormat.Webm
    },
    file = file?.workspaceRef(),
    thumbnail = thumbnail?.workspaceRef(),
    emoji = emoji,
    width = width,
    height = height,
    isPremium = isPremium,
)

fun ChatVideoNoteSummary.toUiVideoNoteData(): UiVideoNoteData = UiVideoNoteData(
    file = file?.workspaceRef(),
    thumbnail = thumbnail?.workspaceRef(),
    minithumbnailBytes = minithumbnail,
    durationSeconds = durationSeconds,
    lengthPx = lengthPx,
    isViewed = isViewed,
    isSecret = isSecret,
)

fun rawMediaLoader(gateway: StickerAndVideoNoteGateway): RawMediaLoader = RawMediaLoader { ref ->
    val model = ChatMediaRef(
        chatId = ref.chat,
        fileId = ref.file,
        kind = ChatMediaKind.valueOf(ref.kind.name),
        sizeBytes = ref.bytes,
        width = ref.width,
        height = ref.height,
        canDownload = ref.allowed,
        messageId = ref.message,
        revision = ref.revision,
    )
    gateway.transferRawMedia(model).map { state ->
        when (state) {
            RawMediaTransfer.Unavailable -> RawMediaState.Unavailable
            RawMediaTransfer.TooLarge -> RawMediaState.TooLarge
            RawMediaTransfer.Failed -> RawMediaState.Failed
            is RawMediaTransfer.Downloading -> RawMediaState.Downloading(state.downloaded, state.total)
            is RawMediaTransfer.Ready -> RawMediaState.Ready(state.bytes, state.privatePath)
        }
    }
}

/**
 * Provides both [LocalChatMediaLoader] (thumbnails/images) and [LocalRawMediaLoader] (TGS, WebP, Video Notes)
 * for any chat feed subtree rendering stickers or video notes.
 */
@Composable
fun ProvideStickerAndVideoNoteLoaders(
    gateway: TdGateway,
    content: @Composable () -> Unit,
) {
    val imageLoader = remember(gateway) { mediaLoader(gateway) }
    val rawLoader = remember(gateway) { rawMediaLoader(gateway) }
    CompositionLocalProvider(
        LocalRichMediaGateway provides gateway,
        LocalChatMediaLoader provides imageLoader,
        LocalRawMediaLoader provides rawLoader,
        content = content,
    )
}

/**
 * Ready-to-wire Composable slot for rendering a sticker or video note message inside a chat feed.
 */
@Composable
fun RichChatMediaSlot(
    message: RichMediaMessage,
    modifier: Modifier = Modifier,
    stickerSize: Dp = 160.dp,
    videoNoteSize: Dp = 200.dp,
    stickerLabels: UiStickerLabels = UiStickerLabels.English,
    videoNoteLabels: UiVideoNoteLabels = UiVideoNoteLabels.English,
    onStickerClick: (() -> Unit)? = null,
    onVideoNotePlayed: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
) {
    val gateway = LocalRichMediaGateway.current
    val ref = message.presentationRef?.takeIf { it.chatId == message.chatId && it.messageId == message.id }
    if (gateway == null || ref == null) {
        Text(videoNoteLabels.unavailable, modifier)
        return
    }
    key(gateway, message.chatId, message.id, ref.revision) {
        val permission = remember(gateway, ref) { gateway.observeRichMediaPermission(ref) }
        val allowed by permission.collectAsState(initial = false)
        if (!allowed || !gateway.isRichMediaPermissionCurrent(ref)) {
            Text(videoNoteLabels.unavailable, modifier)
        } else {
            val sticker = message.sticker
            val videoNote = message.videoNote
            when {
                sticker != null -> StickerMessageBubble(
                sticker = sticker.toUiStickerData(),
                modifier = modifier,
                maxSize = stickerSize,
                labels = stickerLabels,
                onClick = onStickerClick,
                onLongPress = onLongPress,
                )
                videoNote != null -> VideoNoteMessageBubble(
                videoNote = videoNote.toUiVideoNoteData(),
                modifier = modifier,
                circleSize = videoNoteSize,
                outgoing = message.outgoing,
                labels = videoNoteLabels,
                onPlayed = { if (gateway.isRichMediaPermissionCurrent(ref)) onVideoNotePlayed() },
                onLongPress = onLongPress,
                )
            }
        }
    }
}
