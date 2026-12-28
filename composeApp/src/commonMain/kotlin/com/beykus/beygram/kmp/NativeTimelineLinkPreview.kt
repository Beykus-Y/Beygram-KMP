package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import com.beykus.beygram.kmp.ui.UiTimelineLinkPreview
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.MessageText

/** Receipt from the existing history request, never a capability to open a URL or file. */
internal data class TimelineLinkPreviewScope(
    val gatewayToken: Any,
    val chat: Long,
    val owner: Long,
    val epoch: Long,
    val probe: Long,
    val generation: Long,
    val chatPrivacyStamp: Any,
)

class TimelineLinkPreview internal constructor(
    internal val scope: TimelineLinkPreviewScope,
    internal val message: Long,
    internal val revision: Long,
    internal val display: UiTimelineLinkPreview,
) {
    override fun equals(other: Any?): Boolean = other is TimelineLinkPreview &&
        scope == other.scope && message == other.message && revision == other.revision && display == other.display
    override fun hashCode(): Int = 31 * (31 * (31 * scope.hashCode() + message.hashCode()) +
        revision.hashCode()) + display.hashCode()
    override fun toString(): String = "TimelineLinkPreview(redacted)"
}

private const val MAX_PREVIEW_URL = 4096
private const val MAX_METADATA_INPUT = 16_384
private val previewAuthority = Regex("""https?://([A-Za-z0-9.\-]+)(?::([0-9]{1,5}))?(?:[/?#].*)?""", RegexOption.IGNORE_CASE)

/** The address is not retained or made navigable. A DNS/IPv4 web host is an
 * optional display fallback, not proof of the identity of the linked site. */
internal fun timelinePreviewHost(value: String): String? {
    if (value.isEmpty() || value.length > MAX_PREVIEW_URL ||
        value.any { it <= ' ' || it.isWhitespace() || it == '\\' || it.code == 0x7f }) return null
    val match = previewAuthority.matchEntire(value) ?: return null
    val host = match.groupValues[1].lowercase().removeSuffix(".")
    if (host.length !in 1..253 || host.split('.').any {
            it.length !in 1..63 || it.first() == '-' || it.last() == '-'
        }) return null
    val port = match.groupValues[2]
    if (port.isNotEmpty() && (port.toIntOrNull() ?: 0) !in 1..65535) return null
    return host.removePrefix("www.")
}

private fun previewMetadata(raw: String, cap: Int): String {
    if (raw.length > MAX_METADATA_INPUT) return ""
    val result = buildString(minOf(raw.length, cap)) {
        for (char in raw) {
            if (length >= cap) break
            // No layout escapes or untrusted direction overrides. Visible text
            // is never treated as HTML, rich entities, or a destination.
            if (char.code in 0x202a..0x202e || char.code in 0x2066..0x2069 ||
                char.code in 0x200e..0x200f || char.code == 0x061c) continue
            if (char.isWhitespace() || char.isISOControl()) {
                if (isNotEmpty() && last() != ' ') append(' ')
            } else append(char)
        }
    }.trimEnd()
    return if (result.lastOrNull()?.isHighSurrogate() == true) result.dropLast(1) else result
}

/** A complete native response can disclose a privacy revocation without an Update.
 * Ordinary non-link messages do not consume the bounded denial ledger. */
internal fun Message.hasTimelineLinkPrivacyDenial(): Boolean {
    if (!canBeSaved || receiverId != null || selfDestructType != null || ephemeralContent != null ||
        restrictionInfo != null || autoDeleteIn != 0.0 || selfDestructIn != 0.0) return true
    val textMessage = content as? MessageText ?: return false
    return textMessage.linkPreviewOptions?.isDisabled == true || textMessage.text.hasConcealedDisplayText() ||
        textMessage.linkPreview?.description?.hasConcealedDisplayText() == true
}

/** Existing TDLib message only. No thumbnail registration or fallback parser
 * for message entities, no URL fetch, no extra native prepare call. */
internal fun Message.timelineLinkMetadata(): UiTimelineLinkPreview? {
    if (id <= 0L || chatId == 0L || !canEnterGhostArchive() || autoDeleteIn != 0.0 ||
        selfDestructIn != 0.0 || schedulingState != null || sendingState != null) return null
    val textMessage = content as? MessageText ?: return null
    if (textMessage.linkPreviewOptions?.isDisabled == true || textMessage.text.hasConcealedDisplayText()) return null
    val link = textMessage.linkPreview ?: return null
    val host = timelinePreviewHost(link.url) ?: return null
    val description = link.description
    if (description.hasConcealedDisplayText()) return null
    val site = previewMetadata(link.siteName, 96)
    val title = previewMetadata(link.title, 200)
    val detail = previewMetadata(description.text, 480)
    // An address alone is not a rich preview and adds nothing to the bubble.
    if (site.isBlank() && title.isBlank() && detail.isBlank()) return null
    return UiTimelineLinkPreview(site = site.ifBlank { host }, title = title, description = detail)
}
