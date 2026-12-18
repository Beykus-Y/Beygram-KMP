package com.beykus.beygram.kmp

import kotlin.test.*

class ChatTimelineTest {
    private fun row(id: Long, text: String = id.toString(), revision:Long = 0) = TextRow(id,text,false,contentRevision=revision)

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
        assertFalse(timeline.prepend(4,HistoryPage(emptyList(),emptyList(),nativeRowCount=1)))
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
        val token=assertNotNull(timeline.beginEdit(3,10))
        timeline.refresh(listOf(row(3,"stale"),row(4),row(5)))
        assertNull(timeline.rows.firstOrNull { it.id==3L })
        timeline.completeEdit(3,token,row(3,"authoritative edit",10))
        assertEquals("authoritative edit", timeline.rows.single { it.id==3L }.body)
        // A history snapshot started before the authoritative edit cannot overwrite it.
        timeline.refresh(listOf(row(3,"older in-flight snapshot"),row(4),row(5)))
        assertEquals("authoritative edit", timeline.rows.single { it.id==3L }.body)
        val token2=assertNotNull(timeline.beginEdit(3,11))
        timeline.remove(listOf(3))
        timeline.completeEdit(3,token2,row(3,"late edit",11))
        assertNull(timeline.rows.firstOrNull { it.id==3L })
    }

    @Test fun anEditOfARowNotYetLoadedInvalidatesInFlightOlderPayloadButKeepsCursor() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4),row(5)))
        assertNull(timeline.beginEdit(2,7))
        assertTrue(timeline.prepend(4,HistoryPage(listOf(row(2,"obsolete")),listOf(4,2))))
        assertTrue(timeline.rows.none { it.id==2L })
        assertEquals(2L,timeline.olderAnchor())
        timeline.refresh(listOf(row(2,"verified",7),row(4),row(5)))
        assertEquals("verified",timeline.rows.single { it.id==2L }.body)
    }

    @Test fun historyCapCannotReopenAndSkipClippedNativeRowsAfterDeletion() {
        val timeline = ChatTimeline()
        timeline.refresh((1000L..1239L).map { row(it) })
        assertTrue(timeline.prepend(1000,(950L..999L).map { row(it) }))
        assertEquals(990L,timeline.rows.first().id)
        assertNull(timeline.olderAnchor())
        timeline.remove(listOf(990,1005))
        assertEquals(248,timeline.rows.size)
        assertNull(timeline.olderAnchor(), "Do not jump over the clipped 950–989 rows")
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
