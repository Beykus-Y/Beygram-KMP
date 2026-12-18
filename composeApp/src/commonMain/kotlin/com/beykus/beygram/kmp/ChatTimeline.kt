package com.beykus.beygram.kmp

internal const val HISTORY_PAGE_SIZE = 50
internal const val HISTORY_WINDOW_LIMIT = 250

/** Chronological stable keys; native paging is independent of visible filtering. */
internal class ChatTimeline {
    private val removed = linkedSetOf<Long>()
    private val edited = linkedMapOf<Long,Long>()
    private val pendingEdits = mutableSetOf<Long>()
    private var nativeOlderCursor: Long? = null
    private var windowCapped = false
    var rows: List<TextRow> = emptyList()
        private set
    var outboxReadThrough: Long? = null
        private set
    var reachedStart = false
        private set

    private fun visible(row: TextRow): Boolean =
        row.id !in removed && row.contentRevision >= (edited[row.id] ?: 0L)

    private fun assign(next: List<TextRow>) {
        val merged = next.groupBy(TextRow::id).values.mapNotNull { versions ->
            versions.filter(::visible).maxByOrNull(TextRow::contentRevision)
        }.sortedBy(TextRow::id)
        if (merged.size >= HISTORY_WINDOW_LIMIT) windowCapped = true
        rows = merged.takeLast(HISTORY_WINDOW_LIMIT)
    }
    fun remove(ids: List<Long>) {
        removed.addAll(ids)
        while (removed.size > HISTORY_WINDOW_LIMIT * 4) removed.remove(removed.first())
        ids.forEach { pendingEdits.remove(it); edited.remove(it) }
        rows = rows.filter(::visible)
    }
    /** Remember edits even for not-yet-loaded rows before any in-flight snapshot can supply them. */
    fun beginEdit(id: Long, revision: Long): Long? {
        if (id in removed || (edited[id] ?: 0L) >= revision) return null
        val known = id in pendingEdits || rows.any { it.id == id }
        edited.remove(id)
        edited[id] = revision
        while (edited.size > HISTORY_WINDOW_LIMIT * 4) {
            val evicted = edited.keys.firstOrNull { candidate -> candidate !in pendingEdits && rows.none { it.id == candidate } }
                ?: break
            edited.remove(evicted)
        }
        rows = rows.filter(::visible)
        if (known) pendingEdits.add(id)
        return revision.takeIf { known }
    }
    fun completeEdit(id: Long,revision: Long,row: TextRow?) {
        if (edited[id] != revision || id in removed) return
        pendingEdits.remove(id)
        if (row?.id == id && visible(row)) assign(rows + row)
        // Unavailable/denied leaves stale snapshots below this content revision hidden.
    }
    fun refresh(latest: List<TextRow>) {
        latest.mapNotNull { it.outboxReadThrough }.maxOrNull()?.let { outboxReadThrough = it }
        val floor = latest.minOfOrNull(TextRow::id)
        val snapshot = latest.associateBy(TextRow::id)
        val retained = rows.filter {
            floor == null || it.id < floor || (it.contentRevision > 0 &&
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
        if (page.nativeIds.isEmpty()) { reachedStart = true; return true }
        val next = page.nativeIds.filter { it < before }.minOrNull() ?: return false
        nativeOlderCursor = next
        // Existing content wins ties over a page response of the same revision.
        assign(rows + page.rows.filter { it.id < before })
        return true
    }
    fun prepend(before: Long, raw: List<TextRow>): Boolean = prepend(before,HistoryPage(raw))
}
