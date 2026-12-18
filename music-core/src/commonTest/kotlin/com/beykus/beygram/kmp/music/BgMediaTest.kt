package com.beykus.beygram.kmp.music

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BgMediaTest {
    private fun queueItem(id: Long, state: String) = BgMixQueueItem(
        id = id, name = "file$id.mp3", state = state, progress = 1f, bpm = 120.0, durationSeconds = 180.0, error = "",
    )

    private fun status(
        active: Boolean,
        progress: Double = 0.0,
        paused: Boolean = false,
        preparing: Boolean = false,
        queue: List<BgMixQueueItem>,
    ) = BgMixStatus(
        paused = paused,
        master = 0,
        transitionActive = active,
        transitionAvailable = true,
        transitionType = "blend",
        transitionProgress = progress,
        preparingNext = preparing,
        preparingName = "",
        preparingProgress = 0f,
        lastError = "",
        status = "",
        decks = emptyList(),
        queue = queue,
    )

    @Test fun parsesQueueDecksAndTransitionState() {
        val json = """
            {"paused":false,"master":1,"transitionActive":true,"transitionAvailable":true,
             "transitionType":"xfade","transitionProgress":0.25,"preparingNext":false,
             "preparedPcmBytes":67108864,"retiredPcmBytes":1024,"preparationReservedBytes":285212672,"pcmBudgetBytes":419430400,"preparedCount":2,"preparingCount":1,
             "preparingName":"","preparingProgress":0.0,"lastError":"","status":"Mixing",
             "decks":[{"loaded":true,"playing":false,"ended":false,"positionSeconds":12.5,"durationSeconds":200.0,"bpm":123.0},
                      {"loaded":true,"trackId":8,"playing":true,"ended":false,"positionSeconds":0.5,"durationSeconds":180.0,"bpm":120.0}],
             "queue":[{"id":7,"name":"track","state":"played","progress":1.0,"bpm":123.0,"durationSeconds":200.0,"error":""}]}
        """.trimIndent().toByteArray()
        val parsed = assertNotNull(BgMixStatus.parse(json))
        assertEquals(1, parsed.master)
        assertTrue(parsed.transitionActive)
        assertEquals(2, parsed.decks.size)
        assertEquals(12.5, parsed.decks[0].positionSeconds, 1e-9)
        assertTrue(parsed.decks[1].playing)
        assertEquals(8L, parsed.decks[1].trackId)
        assertEquals(67108864L, parsed.preparedPcmBytes)
        assertEquals(1024L, parsed.retiredPcmBytes)
        assertEquals(285212672L, parsed.preparationReservedBytes)
        assertEquals(419430400L, parsed.pcmBudgetBytes)
        assertEquals(2, parsed.preparedCount)
        assertEquals(1, parsed.preparingCount)
        assertEquals(1, parsed.queue.size)
        assertEquals("track", parsed.queue[0].name)
        assertEquals("played", parsed.queue[0].state)
        assertEquals(7L, parsed.queue[0].id)
    }

    @Test fun audibleClockRejectsMissingMasterAndMalformedEntries() {
        assertEquals(4.0, BgMixStatus.parseMasterPosition("""{"master":0,"decks":[{"positionSeconds":4.0},{}],"queue":[{"id":1}]}""".toByteArray()))
        val invalid = listOf(
            "{not json",
            """{"master":3,"decks":[{"positionSeconds":1.0}]}""",
            """{"decks":[{"positionSeconds":1.0},42]}""",
            """{"decks":[{"positionSeconds":1.0}],"queue":[42]}""",
        )
        for (raw in invalid) assertNull(BgMixStatus.parseMasterPosition(raw.toByteArray()))
        assertNull(BgMixStatus.parseMasterPosition(null))
        assertNull(BgMixStatus.parseMasterPosition(ByteArray(0)))
        assertNull(BgMixStatus.parse(null))
        assertNull(BgMixStatus.parse("{not json".toByteArray()))
        val defaults = assertNotNull(BgMixStatus.parse("{}".toByteArray()))
        assertFalse(defaults.paused)
        assertEquals(0, defaults.queue.size)
        assertEquals(0, defaults.decks.size)
    }

    @Test fun transitionLineNamesTheTrackAfterTheOutgoingOneAndKeepsThePair() {
        val keys = listOf("a", "b", "c")
        val indexOfNative: (Long) -> Int? = { id -> (id - 10L).toInt().takeIf { it in keys.indices } }
        val keyAt: (Int) -> String? = { keys.getOrNull(it) }
        fun next(previous: BgMixTransitionUi?, status: BgMixStatus, previousIndex: Int) =
            nextBgMixTransition(previous, status, previousIndex, indexOfNative, keyAt)

        assertNull(next(null, status(false, preparing = true, queue = listOf(queueItem(10, "playing"), queueItem(11, "preparing"))), 0))
        val first = assertNotNull(next(null, status(true, 0.1, queue = listOf(queueItem(10, "playing"), queueItem(11, "ready"), queueItem(12, "pending"))), 0))
        assertEquals("b", first.targetKey)
        assertEquals("a", first.fromKey)
        assertEquals(10L, first.fromNativeId)
        assertEquals(0.1f, first.progress, 0.0001f)

        val later = assertNotNull(
            next(first, status(true, 0.6, queue = listOf(queueItem(10, "played"), queueItem(11, "playing"), queueItem(12, "ready"))), 1),
        )
        assertEquals("b", later.targetKey)
        assertEquals("a", later.fromKey)
        assertEquals(0.6f, later.progress, 0.0001f)

        val paused = assertNotNull(
            next(later, status(true, 0.58, paused = true, queue = listOf(queueItem(10, "played"), queueItem(11, "playing"))), 1),
        )
        assertTrue(paused.paused)
        assertEquals(0.6f, paused.progress, 0.0001f)
        assertNull(next(paused, status(false, queue = listOf(queueItem(10, "played"), queueItem(11, "playing"))), 1))

        val backToBack = assertNotNull(
            next(
                next(null, status(true, 0.95, queue = listOf(queueItem(10, "playing"), queueItem(11, "ready"), queueItem(12, "ready"))), 0),
                status(true, 0.02, queue = listOf(queueItem(10, "played"), queueItem(11, "playing"), queueItem(12, "ready"))),
                1,
            ),
        )
        assertEquals("c", backToBack.targetKey)
        assertEquals("b", backToBack.fromKey)
        val clamped = assertNotNull(next(null, status(true, Double.NaN, queue = listOf(queueItem(10, "playing"), queueItem(11, "ready"))), 0))
        assertEquals(0f, clamped.progress, 0f)
    }

    @Test fun deferredMasterAndEligibilityPoliciesMatchReference() {
        val ended = BgMixDeck(true, false, true, 180.0, 180.0, 120.0, trackId = 10)
        val terminal = status(false, queue = listOf(queueItem(10, "played"))).copy(decks = listOf(ended))
        assertTrue(bgMixDeferredMasterMatches(terminal, terminal.copy()))
        assertFalse(bgMixDeferredMasterMatches(terminal, terminal.copy(paused = true)))
        assertFalse(bgMixDeferredMasterMatches(terminal, terminal.copy(transitionActive = true)))
        assertFalse(bgMixDeferredMasterMatches(terminal, terminal.copy(decks = listOf(ended.copy(trackId = 11)))))

        assertEquals(BgMediaIneligibleReason.NotMusic, BgMediaEligibility.reasonFor(false, path = "/a.mp3", fileExists = true, sizeBytes = 1))
        assertEquals(BgMediaIneligibleReason.PrivateMedia, BgMediaEligibility.reasonFor(true, secret = true, path = "/a.mp3", fileExists = true, sizeBytes = 1))
        assertEquals(BgMediaIneligibleReason.PrivateMedia, BgMediaEligibility.reasonFor(true, systemPrivate = true, path = "/a.mp3", fileExists = true, sizeBytes = 1))
        assertEquals(BgMediaIneligibleReason.StillDownloading, BgMediaEligibility.reasonFor(true, growing = true, path = "/a.mp3", fileExists = true, sizeBytes = 1))
        assertEquals(BgMediaIneligibleReason.NotDownloaded, BgMediaEligibility.reasonFor(true, path = "/a.temp", fileExists = true, sizeBytes = 1))
        assertEquals(BgMediaIneligibleReason.NotDownloaded, BgMediaEligibility.reasonFor(true, path = "/missing.mp3", fileExists = false, sizeBytes = 0))
        assertEquals(BgMediaIneligibleReason.UnsupportedFormat, BgMediaEligibility.reasonFor(true, path = "/a.ogg", fileExists = true, sizeBytes = 1, supportedFormat = false))
        assertNull(BgMediaEligibility.reasonFor(true, path = "/a.mp3", fileExists = true, sizeBytes = 64))
        assertTrue(BgMediaEligibility.isBgMixEligible(true, false, false, "/a.flac", fileReady = true))
        assertFalse(BgMediaEligibility.isBgMixEligible(true, false, false, "/a.ogg", fileReady = true))
        assertTrue(BgMediaEligibility.isBgMixCandidate(true, false, "/stream", mimeType = "audio/mpeg"))
    }

    @Test fun queuePlanningRetargetWindowAndAlignmentPolicies() {
        val keys = listOf("a", "b", "c", "d")
        assertEquals(2, bgMixWindowEndExclusive(4, 0, 1))
        assertEquals(4, bgMixWindowEndExclusive(4, 2, 5))
        assertEquals(0, bgMixWindowEndExclusive(4, -1, 1))
        assertNull(uniqueBgMixQueueIndices(listOf("a", "a")))
        assertEquals(mapOf("a" to 0, "b" to 1), uniqueBgMixQueueIndices(listOf("a", "b")))
        val refs = listOf(BgMixQueueRef("a", "o1"), BgMixQueueRef("b", "o2"), BgMixQueueRef("a", "o3"))
        assertEquals(2, bgMixLogicalIndex(refs, "o3", "a", 0))
        assertEquals(1, bgMixLogicalIndex(refs, "missing", "b", 0))
        assertEquals(2, bgMixLogicalIndex(refs, null, null, 99))

        assertEquals(
            BgMixRetargetPlan(emptyList(), 2),
            bgMixRetargetPlan(listOf("a", "b"), 0, 2, listOf("a", "b", "c"), 0),
        )
        assertEquals(
            BgMixRetargetPlan(listOf("b"), 1),
            bgMixRetargetPlan(listOf("a", "b", "c"), 0, 2, listOf("a", "x", "b", "c"), 0),
        )
        assertEquals(
            BgMixRetargetPlan(emptyList(), 3),
            bgMixRetargetPlan(listOf("a", "b", "c", "d"), 0, 2, listOf("c", "a", "b", "d"), 1),
        )
        assertNull(bgMixRetargetPlan(listOf("a", "b"), 0, 2, listOf("b", "c"), 0))
        assertNull(bgMixRetargetPlan(listOf("a"), 1, 1, listOf("a"), 0))

        assertEquals(listOf(0), bgMixReadyPrefix(listOf("a", null, "c"), 0))
        assertEquals(listOf(1), bgMixReadyPrefix(listOf("a", "b", null, "d"), 1))
        assertNull(bgMixReadyPrefix(listOf(null, "b"), 0))
        assertNull(bgMixReadyPrefix(emptyList<String?>(), 0))

        val audible = BgMixAudible(cursorSeconds = 10.0, bufferedSeconds = 0.5)
        assertEquals(7_500.0, bgMixAlignmentOffsetMs(audible, 2_000.0), 1e-6)
        assertEquals(2_500.0, bgMixAlignmentSeekMs(audible, 2_000.0), 1e-6)
        assertTrue(bgMixAwaitsNextPage(true, null, true, PlaybackRepeatMode.Off, true))
        assertFalse(bgMixAwaitsNextPage(true, null, true, PlaybackRepeatMode.All, true))
        assertFalse(bgMixAwaitsNextPage(true, 3, true, PlaybackRepeatMode.Off, true))
        assertEquals(130.0, resolveBgMixTempoPrior("k", true) { 130.0 })
        assertNull(resolveBgMixTempoPrior("k", false) { 130.0 })
    }

    @Test fun crossfadeGainsAndOwnershipMatchReference() {
        assertEquals(196_000L, crossfadeSwitchMs(200_000L, 0L))
        assertEquals(193_000L, crossfadeSwitchMs(200_000L, 3_000L))
        assertNull(crossfadeSwitchMs(CROSSFADE_MS, 0L))
        assertEquals(1L, crossfadeSwitchMs(CROSSFADE_MS + 1L, 0L))
        assertEquals(0.5f, crossfadeProgress(CROSSFADE_MS / 2), 1e-6f)
        assertEquals(1f, outgoingGain(0f), 1e-6f)
        assertEquals(0f, incomingGain(0f), 1e-6f)
        for (step in 0..10) {
            val progress = step / 10f
            val power = outgoingGain(progress) * outgoingGain(progress) + incomingGain(progress) * incomingGain(progress)
            assertEquals(1f, power, 1e-5f)
        }
        assertEquals(1f, handoffPrimaryGain(0f) + handoffTailGain(0f), 1e-6f)
        assertEquals(1f, handoffPrimaryGain(0.4f) + handoffTailGain(0.4f), 1e-6f)
        assertTrue(isBackwardSeek(5000L, 1000L))
        assertFalse(isBackwardSeek(3000L, 2900L))
        assertEquals(CrossfadeOwnershipBlock.BgMix, crossfadeOwnershipBlock(true, true, true))
        assertEquals(CrossfadeOwnershipBlock.Handover, crossfadeOwnershipBlock(false, true, true))
        assertFalse(crossfadeAllowedBetween("Live", "Band", 200, "Live", "Band", 200, null))
        assertTrue(crossfadeAllowedBetween("Live", "Band", 200, "Live", "Band", 200, 1500L))
        assertFalse(crossfadeAllowedBetween("", "", 20, "", "", 200, null))
    }
}
