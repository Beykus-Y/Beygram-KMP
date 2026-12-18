package com.beykus.beygram.kmp

internal const val HISTORY_PAGE_SIZE = 50
internal const val HISTORY_WINDOW_LIMIT = 250

/** Rows are chronological. Pages cannot replace a newer snapshot of the same row. */
internal class ChatTimeline {
    private val removed = linkedSetOf<Long>()
    fun remove(ids: List<Long>) {
        removed.addAll(ids)
        while (removed.size > HISTORY_WINDOW_LIMIT * 4) removed.remove(removed.first())
        rows = rows.filter { it.id !in removed }
    }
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
            .filter { it.id !in removed }.distinctBy { it.id }.sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
    }

    /** Returns the current anchor, held until a matching page is committed. */
    fun olderAnchor(): Long? = rows.firstOrNull()?.id?.takeIf { !reachedStart && rows.size < HISTORY_WINDOW_LIMIT }

    fun prepend(before: Long, older: List<TextRow>) {
        if (olderAnchor() != before) return
        val unique = older.filter { it.id < before && it.id !in removed }.distinctBy { it.id }
        if (unique.isEmpty()) reachedStart = true
        rows = (unique + rows).sortedBy { it.id }.takeLast(HISTORY_WINDOW_LIMIT)
    }
}
