package com.beykus.beygram.kmp

internal const val HISTORY_PAGE_SIZE = 50
internal const val HISTORY_WINDOW_LIMIT = 250

/** Chronological, stable keys. Keep a monotonic native cursor independently of visible filtering. */
internal class ChatTimeline {
    private val removed = linkedSetOf<Long>()
    private val pendingEdits = mutableMapOf<Long,Long>()
    private var editRevision = 0L
    private var nativeOlderCursor: Long? = null
    var rows: List<TextRow> = emptyList()
        private set
    var outboxReadThrough: Long? = null
        private set
    var reachedStart = false
        private set

    private fun visible(row: TextRow) = row.id !in removed && row.id !in pendingEdits
    fun remove(ids: List<Long>) {
        removed.addAll(ids)
        while (removed.size > HISTORY_WINDOW_LIMIT * 4) removed.remove(removed.first())
        ids.forEach(pendingEdits::remove)
        rows = rows.filter(::visible)
    }
    fun beginEdit(id: Long): Long? {
        if (id in removed || (id !in pendingEdits && rows.none { it.id == id })) return null
        val revision = ++editRevision
        pendingEdits[id] = revision
        rows = rows.filter(::visible)
        return revision
    }
    fun completeEdit(id:Long,revision: Long,row: TextRow?) {
        if (pendingEdits[id] != revision || id in removed) return
        if (row?.id == id) {
            pendingEdits.remove(id)
            rows = (rows + row).distinctBy { it.id }.sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
        }
        // Unavailable/denied leaves the stale row hidden for this bounded chat window.
    }
    fun refresh(latest: List<TextRow>) {
        outboxReadThrough = latest.mapNotNull { it.outboxReadThrough }.maxOrNull()
        val floor = latest.minOfOrNull { it.id }
        rows = (rows.filter { floor != null && it.id < floor } + latest)
            .filter(::visible).distinctBy { it.id }.sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
    }
    fun olderAnchor(): Long? {
        if (reachedStart || rows.size >= HISTORY_WINDOW_LIMIT) return null
        return listOfNotNull(nativeOlderCursor,rows.firstOrNull()?.id).minOrNull()
    }

    /** Returns false for a non-advancing, nonfinal page; callers show a manual retry. */
    fun prepend(before: Long, raw: List<TextRow>): Boolean {
        if (olderAnchor() != before) return true
        if (raw.isEmpty()) { reachedStart = true; return true }
        val older = raw.filter { it.id < before }
        val next = older.minOfOrNull { it.id } ?: return false
        nativeOlderCursor = next
        // Existing rows own the freshest content; a page is allowed to supply only new IDs.
        rows = (rows + older.filter(::visible)).distinctBy { it.id }.sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
        return true
    }
}
