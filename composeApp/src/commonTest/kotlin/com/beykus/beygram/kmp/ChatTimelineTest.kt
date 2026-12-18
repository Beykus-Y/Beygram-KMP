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

    @Test fun inaccessibleRowsDoNotReviveInAStalePage() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4),row(5)))
        timeline.prepend(4,listOf(row(2),row(3)))
        timeline.remove(listOf(3,5))
        timeline.refresh(listOf(row(4),row(5),row(6)))
        timeline.prepend(2,listOf(row(1)))
        assertEquals(listOf(1L,2L,4L,6L),timeline.rows.map { it.id })
    }

    @Test fun anchorOnlyPageRetriesAndFilteredRowsAdvanceWithoutClaimingEnd() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4),row(5)))
        timeline.remove(listOf(3))
        assertFalse(timeline.prepend(4,listOf(row(4))))
        assertFalse(timeline.reachedStart)
        assertEquals(4L,timeline.olderAnchor())
        assertTrue(timeline.prepend(4,listOf(row(3),row(4))))
        assertFalse(timeline.reachedStart)
        assertEquals(3L,timeline.olderAnchor())
        assertEquals(listOf(4L,5L),timeline.rows.map { it.id })
        assertTrue(timeline.prepend(3,listOf(row(2))))
        assertEquals(listOf(2L,4L,5L),timeline.rows.map { it.id })
    }

    @Test fun editedHistoricalRowNeverReappearsFromStalePageAndAuthoritativeEditReusesKey() {
        val timeline=ChatTimeline()
        timeline.refresh(listOf(row(4),row(5)))
        timeline.prepend(4,listOf(row(2),row(3)))
        val token=assertNotNull(timeline.beginEdit(3))
        timeline.refresh(listOf(row(3,"stale"),row(4),row(5)))
        assertNull(timeline.rows.firstOrNull { it.id==3L })
        timeline.completeEdit(3,token,row(3,"authoritative edit"))
        assertEquals("authoritative edit", timeline.rows.single { it.id==3L }.body)
        val token2=assertNotNull(timeline.beginEdit(3))
        timeline.remove(listOf(3))
        timeline.completeEdit(3,token2,row(3,"late edit"))
        assertNull(timeline.rows.firstOrNull { it.id==3L })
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
