package com.beykus.beygram.kmp.ui

import kotlin.test.*

class WorkspaceHistoryDateTest {
    private val before = UiMessageDay("2026-12-26", "Вчера")
    private val today = UiMessageDay("2026-12-27", "Сегодня")
    private val earlier = UiMessageDay("2026-12-25", "25 дек.")
    private fun row(id: Long, day: UiMessageDay?, deleted: Boolean = false) =
        UiMessage(id, "fixture", false, day = day, deleted = deleted)

    @Test fun chapterKeysBelongToFirstMessageOfKnownDayAndFollowPaging() {
        val latest = listOf(row(5,before),row(6,before),row(7,today),row(8,today))
        assertEquals(mapOf(7L to today), timelineDaySeparators(latest, false))
        assertEquals(mapOf(5L to before, 7L to today), timelineDaySeparators(latest, true))
        val older = listOf(row(3,earlier),row(4,before)) + latest
        assertEquals(mapOf(4L to before,7L to today), timelineDaySeparators(older,false))
        assertEquals(mapOf(3L to earlier,4L to before,7L to today), timelineDaySeparators(older,true))
        assertEquals(listOf(3L,4L,5L,6L,7L,8L), older.map { it.id })
    }

    @Test fun unknownAndMemoryRowsBreakEvidenceRatherThanInventingAChapter() {
        val rows = listOf(row(1,null), row(2,before), row(3,today,deleted = true),
            row(4,today), row(5,earlier), row(6,earlier))
        assertEquals(mapOf(5L to earlier), timelineDaySeparators(rows,true))
        assertEquals(emptyMap(),timelineDaySeparators(listOf(row(1,null),row(2,before)),true))
        assertEquals(emptyMap(),timelineDaySeparators(emptyList(),true))
    }
}
