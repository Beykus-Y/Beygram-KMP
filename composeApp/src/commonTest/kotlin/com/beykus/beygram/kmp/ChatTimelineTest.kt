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
        // While the edit is pending the old row stays visible and a stale snapshot cannot overwrite it.
        timeline.refresh(listOf(row(3,"stale"),row(4),row(5)))
        assertEquals("3", timeline.rows.single { it.id==3L }.body)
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

    @Test fun concealedEditNeverRevealsOldBodyWhileAwaitingAuthority() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4, "formerly visible"), row(5)))
        val token = assertNotNull(timeline.beginEdit(4, 10, concealPrevious = true))
        val placeholder = timeline.rows.single { it.id == 4L }
        assertEquals(CONCEALED_MESSAGE_TEXT, placeholder.body)
        assertTrue(placeholder.hasConcealedText)
        timeline.refresh(listOf(row(4, "formerly visible"), row(5)))
        assertEquals(CONCEALED_MESSAGE_TEXT, timeline.rows.single { it.id == 4L }.body)
        // No available placeholder after an empty authoritative window must not
        // turn the pending edit into permission to reinsert a stale raw row.
        timeline.refresh(emptyList())
        timeline.refresh(listOf(row(4, "stale raw payload"), row(5)))
        assertTrue(timeline.rows.none { it.id == 4L })
        timeline.completeEdit(4, token, row(4, "••••", 10).copy(hasConcealedText = true))
        assertEquals("••••", timeline.rows.single { it.id == 4L }.body)
        timeline.refresh(listOf(row(4, "stale raw payload"), row(5)))
        assertEquals("••••", timeline.rows.single { it.id == 4L }.body)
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

    @Test fun historyCapReopensSafelyBelowLimitWithoutSkippingClippedNativeRows() {
        val timeline = ChatTimeline()
        timeline.refresh((1000L..1239L).map { row(it) })
        assertTrue(timeline.prepend(1000,(950L..999L).map { row(it) }))
        assertEquals(990L,timeline.rows.first().id)
        assertNull(timeline.olderAnchor())
        timeline.remove(listOf(990,1005))
        assertEquals(248,timeline.rows.size)
        // Below the window cap paging reopens from the earliest visible row, so the clipped rows can be fetched.
        assertEquals(991L,timeline.olderAnchor())
        val clipped = HistoryPage((950L..989L).map { row(it) }, (950L..989L).toList())
        assertTrue(timeline.prepend(991,clipped))
        assertEquals(988L,timeline.rows.first().id)
        assertEquals(250,timeline.rows.size)
    }

    @Test fun refreshGapDropsDisjointTailAndExposesGapForPaging() {
        val timeline = ChatTimeline()
        timeline.refresh((1L..10L).map { row(it) })
        assertFalse(timeline.hasGap)
        // Newest snapshot starts at 50 without 11..49: the old tail is dropped instead of silently joined.
        timeline.refresh((50L..60L).map { row(it) })
        assertTrue(timeline.hasGap)
        assertEquals((50L..60L).toList(), timeline.rows.map { it.id })
        assertEquals(50L, timeline.olderAnchor())
        // Paging before the floor fills the gap and clears the marker.
        assertTrue(timeline.prepend(50, (11L..49L).map { row(it) }))
        assertFalse(timeline.hasGap)
        assertEquals((11L..60L).toList(), timeline.rows.map { it.id })
    }

    @Test fun contiguousRefreshKeepsOlderRows() {
        val timeline = ChatTimeline()
        timeline.refresh((1L..10L).map { row(it) })
        timeline.refresh((8L..15L).map { row(it) })
        assertFalse(timeline.hasGap)
        assertEquals((1L..15L).toList(), timeline.rows.map { it.id })
    }

    @Test fun emptyLatestClearsStaleRows() {
        val timeline = ChatTimeline()
        timeline.refresh((1L..10L).map { row(it) })
        timeline.refresh(emptyList())
        assertTrue(timeline.rows.isEmpty())
    }

    @Test fun completeEditWithoutAuthoritativeRowHidesOldPendingRow() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(row(4), row(5)))
        val token = assertNotNull(timeline.beginEdit(4, 9))
        assertEquals(listOf(4L, 5L), timeline.rows.map { it.id })
        timeline.completeEdit(4, token, null)
        assertEquals(listOf(5L), timeline.rows.map { it.id })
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
    @Test fun oldestDayBoundaryIsProvenOnlyByNativeEmptyPageAndLostWhenHistoryClipsOrJumps() {
        val capped = ChatTimeline()
        capped.refresh((1L..HISTORY_WINDOW_LIMIT.toLong()).map { row(it) })
        assertFalse(capped.oldestBoundaryKnown)
        assertTrue(capped.prepend(1, HistoryPage(emptyList())))
        assertTrue(capped.oldestBoundaryKnown)
        capped.applyLiveMessage(row(HISTORY_WINDOW_LIMIT.toLong() + 1L))
        assertFalse(capped.oldestBoundaryKnown)
        capped.remove(listOf(HISTORY_WINDOW_LIMIT.toLong() + 1L))
        assertFalse(capped.oldestBoundaryKnown)
        assertEquals(2L, capped.olderAnchor(), "A clipped beginning is no longer authoritative after deletion")
        val jumped = ChatTimeline()
        jumped.refresh((1L..10L).map { row(it) })
        assertTrue(jumped.prepend(1, HistoryPage(emptyList())))
        assertTrue(jumped.oldestBoundaryKnown)
        jumped.refresh((50L..60L).map { row(it) })
        assertTrue(jumped.hasGap)
        assertFalse(jumped.oldestBoundaryKnown)
        assertEquals(50L, jumped.olderAnchor())
        assertTrue(jumped.replaceWindow(HistoryPage(listOf(row(4), row(5))), 4))
        assertFalse(jumped.oldestBoundaryKnown)
    }

}
