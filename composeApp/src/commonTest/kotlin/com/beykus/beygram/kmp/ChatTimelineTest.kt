package com.beykus.beygram.kmp

import kotlin.test.*

class ChatTimelineTest {
    private fun row(id: Long, text: String = "$"+"id") = TextRow(id,text,false)

    @Test fun refreshDedupRetainsOlderRowsAndKeepsCurrentMessageRevision() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4),row(5)))
        timeline.prepend(4,listOf(row(2),row(3),row(3,"duplicate"),row(4,"old revision")))
        timeline.refresh(listOf(row(4,"revised"),row(6)))
        assertEquals(listOf(2L,3L,4L,6L),timeline.rows.map { it.id })
        assertEquals("revised",timeline.rows.first { it.id == 4L }.body)
    }

    @Test fun stalePageCannotMoveAChangedAnchorAndStorageIsBounded() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(500)))
        timeline.prepend(500, (1L..499L).map { row(it) })
        assertEquals(HISTORY_WINDOW_LIMIT,timeline.rows.size)
        assertEquals(500L,timeline.rows.last().id)
        assertNull(timeline.olderAnchor())
        timeline.prepend(1,listOf(row(0)))
        assertEquals(HISTORY_WINDOW_LIMIT,timeline.rows.size)
    }
}
