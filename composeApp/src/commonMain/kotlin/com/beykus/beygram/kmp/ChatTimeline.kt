package com.beykus.beygram.kmp

internal const val HISTORY_PAGE_SIZE = 50
internal const val HISTORY_WINDOW_LIMIT = 250

/** Chronological stable keys; native paging is independent of visible filtering. */
internal class ChatTimeline {
    private val removed = linkedSetOf<Long>()
    private val edited = linkedMapOf<Long,Long>()
    private val pendingEdits = mutableSetOf<Long>()
    private val pendingConcealments = mutableSetOf<Long>()
    private var nativeOlderCursor: Long? = null
    private var windowCapped = false
    /** True when a refresh snapshot jumped over unloaded ids and the old tail had to be dropped. */
    var hasGap = false
        private set
    var rows: List<TextRow> = emptyList()
        private set
    var outboxReadThrough: Long? = null
        private set
    var reachedStart = false
        private set
    /** A clipped or disjoint window is not the proven beginning of the conversation. */
    val oldestBoundaryKnown get() = reachedStart && !windowCapped && !hasGap

    private fun visible(row: TextRow): Boolean =
        row.id !in removed && ((row.id in pendingEdits && row.id !in pendingConcealments) ||
            row.contentRevision >= (edited[row.id] ?: 0L))

    private fun assign(next: List<TextRow>) {
        val existingById = rows.associateBy { it.id }
        val merged = next.groupBy(TextRow::id).values.mapNotNull { versions ->
            val id = versions.first().id
            val kept = if (id in pendingEdits) {
                // Keep the row currently on screen until completeEdit delivers the authoritative revision.
                existingById[id]?.takeIf { it.id !in removed }
            } else null
            kept ?: versions.filter(::visible).maxByOrNull(TextRow::contentRevision)
        }.sortedBy(TextRow::id)
        if (merged.size > HISTORY_WINDOW_LIMIT) {
            windowCapped = true
            // A previously proven beginning was clipped; paging can resume
            // after the window drops below the cap.
            reachedStart = false
        }
        rows = merged.takeLast(HISTORY_WINDOW_LIMIT)
    }

    fun remove(ids: List<Long>) {
        removed.addAll(ids)
        while (removed.size > HISTORY_WINDOW_LIMIT * 4) removed.remove(removed.first())
        ids.forEach { pendingEdits.remove(it); pendingConcealments.remove(it); edited.remove(it) }
        rows = rows.filter(::visible)
        if (windowCapped && rows.size < HISTORY_WINDOW_LIMIT) {
            // The clipped window is below the cap again: reopen paging from the earliest visible row so the
            // previously clipped rows can be fetched instead of silently skipping them.
            windowCapped = false
            nativeOlderCursor = rows.firstOrNull()?.id
        }
    }

    /**
     * Retires a temporary local message ID when TDLib confirms it with a server ID
     * (`UpdateMessageSendSucceeded`), preventing duplicate pending + sent bubbles.
     */
    fun replaceMessageId(oldId: Long, replacement: TextRow) {
        if (oldId != replacement.id) {
            removed.add(oldId)
            while (removed.size > HISTORY_WINDOW_LIMIT * 4) removed.remove(removed.first())
            pendingEdits.remove(oldId)
            pendingConcealments.remove(oldId)
            edited.remove(oldId)
        }
        applyLiveMessage(replacement)
    }

    /**
     * Splices a single live message arrival (e.g. `UpdateNewMessage`) into the timeline
     * while preserving older loaded history, deduplicating by ID, and respecting edits/deletions.
     */
    fun applyLiveMessage(row: TextRow) {
        row.outboxReadThrough?.let { read ->
            val prev = outboxReadThrough
            if (prev == null || read > prev) outboxReadThrough = read
        }
        if (!visible(row)) return
        val existing = rows.firstOrNull { it.id == row.id }
        if (existing != null && existing.contentRevision > row.contentRevision) return
        assign(rows + row)
    }

    /** Remember edits even for not-yet-loaded rows before any in-flight snapshot can supply them. */
    fun beginEdit(id: Long, revision: Long, concealPrevious: Boolean = false): Long? {
        if (id in removed || (edited[id] ?: 0L) >= revision) return null
        val known = id in pendingEdits || rows.any { it.id == id }
        edited.remove(id)
        edited[id] = revision
        while (edited.size > HISTORY_WINDOW_LIMIT * 4) {
            val evicted = edited.keys.firstOrNull { candidate -> candidate !in pendingEdits && rows.none { it.id == candidate } }
                ?: break
            edited.remove(evicted)
        }
        if (known) {
            pendingEdits.add(id)
            if (concealPrevious) {
                pendingConcealments.add(id)
                // Keep the key/geometry while the authoritative read resolves,
                // but an old plain-text snapshot cannot expose a newly hidden word.
                rows = rows.map { row -> if (row.id != id) row else row.copy(
                    body = CONCEALED_MESSAGE_TEXT, textStyles = emptyList(), hasConcealedText = true,
                    originalBody = null, replyTargetId = null, media = null, linkPreview = null,
                ) }
            }
        }
        return revision.takeIf { known }
    }

    fun completeEdit(id: Long,revision: Long,row: TextRow?) {
        if (edited[id] != revision || id in removed || id !in pendingEdits) return
        pendingEdits.remove(id)
        pendingConcealments.remove(id)
        if (row?.id == id && visible(row)) assign(rows + row)
        else assign(rows)
        // Unavailable/denied leaves stale snapshots below this content revision hidden.
    }

    /** Discard a disjoint window without forgetting delete/edit tombstones for this chat. */
    fun resetWindow() {
        // An authoritative-edit RPC for the previous window cannot insert
        // a disjoint row into this window. Keep its revision tombstone.
        pendingEdits.clear()
        pendingConcealments.clear()
        rows = emptyList()
        nativeOlderCursor = null
        windowCapped = false
        reachedStart = false
        hasGap = false
    }

    /** Replace rather than concatenate a distant history context with the latest page. */
    fun replaceWindow(page: HistoryPage, targetId: Long): Boolean {
        // A pending edit from the old window is not permission for an older
        // snapshot in this replacement. Reject before modifying visible rows.
        val accepted = page.rows.filter { it.id !in removed && it.contentRevision >= (edited[it.id] ?: 0L) }
        if (accepted.none { it.id == targetId }) return false
        resetWindow()
        nativeOlderCursor = page.nativeIds.minOrNull()
        page.rows.mapNotNull { it.outboxReadThrough }.maxOrNull()?.let { read ->
            if (outboxReadThrough == null || read > outboxReadThrough!!) outboxReadThrough = read
        }
        assign(accepted)
        return rows.any { it.id == targetId }
    }

    fun refresh(latest: List<TextRow>) {
        latest.mapNotNull { it.outboxReadThrough }.maxOrNull()?.let { read ->
            val prev = outboxReadThrough
            if (prev == null || read > prev) outboxReadThrough = read
        }
        if (latest.isEmpty()) {
            // The latest page is authoritative: never keep stale rows for an empty history.
            hasGap = false
            assign(emptyList())
            return
        }
        val floor = latest.minOf(TextRow::id)
        val snapshot = latest.associateBy(TextRow::id)
        val older = rows.filter { it.id < floor }
        val olderMax = older.maxOfOrNull { it.id }
        val missingBetween = if (olderMax == null) 0L else floor - olderMax - 1L
        // Deleted/removed ids explain holes; only unknown missing ids are a real gap.
        val gap = missingBetween > 0L && (
            missingBetween > removed.size ||
                (olderMax!! + 1 until floor).any { it !in removed }
            )
        if (gap) {
            // A refresh jumped past unloaded ids: drop the disjoint tail and expose the gap for paging.
            hasGap = true
            reachedStart = false
            nativeOlderCursor = null
            assign(latest)
            return
        }
        val retained = rows.filter {
            it.id < floor || (it.contentRevision > 0 &&
                (snapshot[it.id]?.contentRevision ?: -1L) < it.contentRevision)
        }
        assign(latest + retained)
    }

    fun olderAnchor(): Long? {
        if (reachedStart || windowCapped) return null
        return listOfNotNull(nativeOlderCursor,rows.firstOrNull()?.id).minOrNull()
    }

    /** False means the native page did not advance; never interpret a filtered page as end. */
    fun prepend(before: Long, page: HistoryPage): Boolean {
        if (olderAnchor() != before) return true
        if (page.nativeRowCount == 0) { reachedStart = true; return true }
        val next = page.nativeIds.filter { it < before }.minOrNull() ?: return false
        nativeOlderCursor = next
        hasGap = false
        // Existing content wins ties over a page response of the same revision.
        assign(rows + page.rows.filter { it.id < before })
        return true
    }
    fun prepend(before: Long, raw: List<TextRow>): Boolean = prepend(before,HistoryPage(raw))
}
