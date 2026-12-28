package com.beykus.beygram.kmp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An account-local receipt fence for already loaded message previews.
 * Contains only native IDs/revisions, never text or media capabilities. */
class PreviewConcealmentSnapshot internal constructor(
    val version: Long = 0L,
    private val receipts: Map<Pair<Long, Long>, Receipt> = emptyMap(),
    private val forgottenThrough: Long = -1L,
) {
    internal data class Receipt(val version: Long, val concealed: Boolean)
    internal fun masks(chatId: Long, messageId: Long, requestedAt: Long): Boolean {
        if (requestedAt <= forgottenThrough) return true
        val receipt = receipts[chatId to messageId] ?: return false
        return receipt.concealed || requestedAt < receipt.version
    }

    /** Exact positive concealment is narrower than a stale/overflow mask; it grants no content. */
    internal fun hasActiveConcealment(chatId: Long, messageId: Long): Boolean = receipts[chatId to messageId]?.concealed == true

    /** Old pages are masked after overflow; no unbounded per-message storage. */
    internal fun record(chatId: Long, messageId: Long, concealed: Boolean): PreviewConcealmentSnapshot {
        if (chatId == 0L || messageId <= 0L) return this
        val key = chatId to messageId
        if (!concealed) {
            val previous = receipts[key]?.takeIf { it.concealed } ?: return this
            return PreviewConcealmentSnapshot(version, receipts + (key to previous.copy(concealed = false)), forgottenThrough)
        }
        val next = version + 1
        val updated = receipts + (key to Receipt(next, true))
        if (updated.size <= 512) return PreviewConcealmentSnapshot(next, updated, forgottenThrough)
        val victim = updated.minBy { it.value.version }
        return PreviewConcealmentSnapshot(next, updated - victim.key, maxOf(forgottenThrough, victim.value.version))
    }

    internal fun reset(): PreviewConcealmentSnapshot =
        PreviewConcealmentSnapshot(version + 1, emptyMap(), version)
}

internal val emptyPreviewConcealment = PreviewConcealmentSnapshot()
internal val emptyPreviewConcealmentFlow: StateFlow<PreviewConcealmentSnapshot> =
    MutableStateFlow(emptyPreviewConcealment).asStateFlow()

/** Optional preview-only capability; fake gateways need not simulate receipts. */
interface PreviewConcealmentSource {
    val previewConcealment: StateFlow<PreviewConcealmentSnapshot>
}

internal class SearchPreviewChanged : IllegalStateException("Данные скрытого сообщения изменились")

/** Clears text-derived display data without changing media leases, paging or native IDs. */
internal fun TextRow.maskedByPreview(chatId: Long, snapshot: PreviewConcealmentSnapshot): TextRow =
    if (!snapshot.masks(chatId, id, previewVersion)) this else copy(
        body = CONCEALED_MESSAGE_TEXT, originalBody = null, textStyles = emptyList(), hasConcealedText = true,
        linkPreview = null,
    )
