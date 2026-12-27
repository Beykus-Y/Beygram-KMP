package com.beykus.beygram.kmp

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.*
import kotlin.time.Instant

class WorkspaceMessageDayTest {
    private fun epoch(value: String) = Instant.parse(value).epochSeconds

    @Test fun labelsFollowLocalMidnightAndIncludeYearForOlderDates() {
        val context = WorkspaceDayContext(TimeZone.of("Asia/Barnaul"), LocalDate(2026, 12, 27))
        val before = assertNotNull(context.messageDay(epoch("2026-12-26T16:59:59Z")))
        val after = assertNotNull(context.messageDay(epoch("2026-12-26T17:00:00Z")))
        assertEquals("2026-12-26", before.key)
        assertEquals("Вчера", before.label)
        assertEquals("2026-12-27", after.key)
        assertEquals("Сегодня", after.label)
        assertEquals("25 дек.", context.messageDay(epoch("2026-12-25T12:00:00Z"))?.label)
        assertEquals("14 нояб. 2023", context.messageDay(epoch("2023-11-14T12:00:00Z"))?.label)
        val newYear = WorkspaceDayContext(TimeZone.UTC, LocalDate(2026, 1, 1))
        assertEquals("Вчера", newYear.messageDay(epoch("2025-12-31T23:59:59Z"))?.label)
        assertEquals("30 дек. 2025", newYear.messageDay(epoch("2025-12-30T12:00:00Z"))?.label)
    }

    @Test fun projectionKeepsNativeIdsAndRejectsUnknownOrDeletedDatesRatherThanGuessing() {
        val context = WorkspaceDayContext(TimeZone.UTC, LocalDate(2026, 12, 27))
        val native = epoch("2026-12-27T00:00:00Z")
        val rows = listOf(
            TextRow(1, "actual", false, sentAtEpochSeconds = native),
            TextRow(2, "unknown", false),
            TextRow(3, "memory fixture", false, sentAtEpochSeconds = native, deleted = true),
            TextRow(4, "invalid", false, sentAtEpochSeconds = Long.MAX_VALUE),
        )
        val projected = projectWorkspaceMessages(rows, null, emptyMap(), { "00:00" }, context)
        assertEquals(rows.map(TextRow::id), projected.map { it.id })
        assertEquals("Сегодня", projected.first().day?.label)
        assertTrue(projected.drop(1).all { it.day == null })
        assertNull(context.messageDay(-1))
        assertNull(context.messageDay(0))
    }
}
