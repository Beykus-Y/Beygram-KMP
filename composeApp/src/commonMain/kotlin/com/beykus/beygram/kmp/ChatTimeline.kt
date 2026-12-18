package com.beykus.beygram.kmp

internal const val HISTORY_PAGE_SIZE = 50
internal const val HISTORY_WINDOW_LIMIT = 250

/** Rows are chronological. Pages cannot replace a newer snapshot of the same row. */
internal class ChatTimeline {
    var rows: List<TextRow> = emptyList()
        private set
    var outboxReadThrough: Long? = null
        private set
    var reachedStart = false
        private set

    fun refresh(latest: List<TextRow>) {
        outboxReadThrough = latest.mapNotNull { it.outboxReadThrough }.maxOrNull()
        val floor = latest.minOfOrNull { it.id }
        rows = (rows.filter { floor != null && it.id < floor } + latest)
            .distinctBy { it.id }.sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
    }

    /** Returns the current anchor, held until a matching page is committed. */
    fun olderAnchor(): Long? = rows.firstOrNull()?.id?.takeIf { !reachedStart && rows.size < HISTORY_WINDOW_LIMIT }

    fun prepend(before: Long, older: List<TextRow>) {
        if (olderAnchor() != before) return
        val unique = older.filter { it.id < before }.distinctBy { it.id }
        if (unique.isEmpty()) reachedStart = true
        rows = (unique + rows).sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
    }
}
