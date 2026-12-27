package com.beykus.beygram.kmp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AttachmentDraftTest {
    private fun chooser(vararg docs: LocalDocument) = object : DocumentChooser {
        override suspend fun choose(): LocalDocument? = docs.singleOrNull()
        override suspend fun chooseMany(): List<LocalDocument> = docs.toList()
    }

    private fun file(name: String, discarded: MutableList<String>) =
        LocalDocument("/fixture/$name", name, discardCopy = { discarded += name })

    @Test fun orderedFilesAreReviewedRemovedAndSentOnlyOnExplicitAction() = runTest {
        val discarded = mutableListOf<String>()
        val sent = mutableListOf<String>()
        val a = file("one.pdf", discarded)
        val b = file("two.mp4", discarded)
        val c = file("three.txt", discarded)
        val draft = AttachmentDraft { true }
        draft.pick(chooser(a,b,c))
        assertEquals(listOf(a,b,c), draft.entries.map { it.document })
        assertTrue(sent.isEmpty())
        draft.remove(b)
        assertEquals(listOf("two.mp4"), discarded)
        draft.sendAll { sent += it.displayName }
        assertEquals(listOf("one.pdf","three.txt"), sent)
        assertTrue(draft.entries.isEmpty())
        draft.dispose()
        assertEquals(listOf("two.mp4"), discarded, "Accepted copies stay with the native upload owner")
    }

    @Test fun reorderChangesActualSendOrderAndPreservesDuplicateNamesAndCopies() = runTest {
        val discarded = mutableListOf<String>()
        val a = file("same.pdf", discarded)
        val b = file("same.pdf", discarded)
        val c = file("other.txt", discarded)
        val draft = AttachmentDraft { true }
        draft.pick(chooser(a,b,c))
        draft.move(b,-1)
        assertEquals(listOf(b,a,c),draft.entries.map { it.document })
        draft.move(a,1)
        assertEquals(listOf(b,c,a),draft.entries.map { it.document })
        draft.move(b,-1)
        draft.move(a,1)
        draft.move(c,0)
        draft.move(c,2)
        draft.move(file("same.pdf", discarded),-1)
        assertEquals(listOf(b,c,a),draft.entries.map { it.document })
        assertTrue(discarded.isEmpty())
        val sent = mutableListOf<LocalDocument>()
        draft.sendAll { sent += it }
        assertEquals(listOf(b,c,a),sent)
        assertTrue(discarded.isEmpty())
    }

    @Test fun cannotReorderWhileSendingUncertainOrStaleButCanReorderKnownRemainingTail() = runTest {
        val discarded = mutableListOf<String>()
        val a = file("a", discarded)
        val b = file("b", discarded)
        val c = file("c", discarded)
        var current = true
        val draft = AttachmentDraft { current }
        draft.pick(chooser(a,b,c))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<LocalDocument>()
        val task = async {
            draft.sendAll {
                calls += it
                if (it === a) { entered.complete(Unit); release.await() }
                if (it === b) throw DocumentNotQueuedException()
            }
        }
        entered.await()
        assertFalse(draft.canMove(c,-1))
        draft.move(c,-1)
        assertEquals(listOf(a,b,c),draft.entries.map { it.document })
        release.complete(Unit)
        task.await()
        assertEquals(listOf(a,b),calls)
        assertEquals(listOf(b,c),draft.entries.map { it.document })
        draft.move(c,-1)
        assertEquals(listOf(c,b),draft.entries.map { it.document })
        current = false
        assertFalse(draft.canMove(b,-1))
        draft.move(b,-1)
        assertEquals(listOf(c,b),draft.entries.map { it.document })
        current = true
        draft.sendAll { error("Uncertain fixture submission") }
        assertEquals(AttachmentSubmission.Uncertain,draft.entries.first().submission)
        assertFalse(draft.canMove(b,-1))
        draft.move(b,-1)
        assertEquals(listOf(c,b),draft.entries.map { it.document })
        draft.remove(c)
        assertTrue(discarded.isEmpty())
        draft.sendAll { calls += it }
        assertEquals(listOf(a,b,b),calls)
    }

    @Test fun cancelAndStalePickerDoNotUploadOrRetainUnsubmittedCopies() = runTest {
        val discarded = mutableListOf<String>()
        var current = true
        val draft = AttachmentDraft { current }
        draft.pick(chooser())
        assertTrue(draft.entries.isEmpty())
        assertFalse(draft.canSend)
        val waiting = CompletableDeferred<Unit>()
        val result = CompletableDeferred<List<LocalDocument>>()
        val late = async {
            draft.pick(object : DocumentChooser {
                override suspend fun choose(): LocalDocument? = null
                override suspend fun chooseMany(): List<LocalDocument> { waiting.complete(Unit); return result.await() }
            })
        }
        waiting.await()
        current = false
        draft.dispose()
        result.complete(listOf(file("old-a", discarded), file("old-b", discarded)))
        late.await()
        assertEquals(listOf("old-a","old-b"), discarded)
        assertTrue(draft.entries.isEmpty())
        draft.sendAll { fail("A stale picker must not send") }
    }

    @Test fun knownFailureKeepsOnlyRemainingFilesForExplicitRetry() = runTest {
        val discarded = mutableListOf<String>()
        val calls = mutableListOf<String>()
        val draft = AttachmentDraft { true }
        draft.pick(chooser(file("a", discarded), file("b", discarded), file("c", discarded)))
        draft.sendAll {
            calls += it.displayName
            if (it.displayName == "b") throw DocumentNotQueuedException()
        }
        assertEquals(listOf("a","b"), calls)
        assertEquals(listOf("b","c"), draft.entries.map { it.document.displayName })
        assertTrue(draft.canSend)
        assertTrue(draft.error.orEmpty().contains("1 из 3"))
        draft.sendAll { calls += it.displayName }
        assertEquals(listOf("a","b","b","c"), calls)
        assertTrue(discarded.isEmpty())
    }

    @Test fun uncertainFailureStopsSnapshotAndNeedsExplicitRemovalBeforeSendingTail() = runTest {
        val discarded = mutableListOf<String>()
        val calls = mutableListOf<String>()
        val a = file("a", discarded)
        val b = file("b", discarded)
        val c = file("c", discarded)
        val draft = AttachmentDraft { true }
        draft.pick(chooser(a,b,c))
        draft.sendAll {
            calls += it.displayName
            if (it === b) error("Uncertain fixture submission")
        }
        assertEquals(listOf("a","b"), calls)
        assertEquals(listOf(AttachmentSubmission.Uncertain, AttachmentSubmission.Ready), draft.entries.map { it.submission })
        assertFalse(draft.canSend)
        draft.sendAll { fail("Uncertain item must not be retried automatically") }
        draft.remove(b)
        assertTrue(discarded.isEmpty(), "Ambiguous pending copy is never discarded")
        draft.sendAll { calls += it.displayName }
        assertEquals(listOf("a","b","c"), calls)
    }

    @Test fun switchingChatAfterFirstAcceptanceDiscardsOnlyUnsubmittedTail() = runTest {
        val discarded = mutableListOf<String>()
        var current = true
        val draft = AttachmentDraft { current }
        draft.pick(chooser(file("a", discarded), file("b", discarded), file("c", discarded)))
        val calls = mutableListOf<String>()
        draft.sendAll {
            calls += it.displayName
            current = false
        }
        assertEquals(listOf("a"), calls)
        assertEquals(listOf("b","c"), discarded)
        assertTrue(draft.entries.isEmpty())
    }

    @Test fun cancelledInFlightSendNeverDeletesItsInputButDisposesUnsubmittedTail() = runTest {
        val discarded = mutableListOf<String>()
        val draft = AttachmentDraft { true }
        draft.pick(chooser(file("a", discarded), file("b", discarded)))
        val entered = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val job = async {
            draft.sendAll { entered.complete(Unit); waiting.await() }
        }
        entered.await()
        draft.dispose()
        job.cancelAndJoin()
        assertEquals(listOf("b"), discarded)
    }

    @Test fun ownershipIsRecheckedAfterSuspendingReservationAndOldLeaseCannotRetireNewOne() = runTest {
        val registry = DocumentUploads()
        var epoch = 0L
        var dispatches = 0
        var old: DocumentUploads.Submission? = null
        assertFailsWith<DocumentNotQueuedException> {
            reserveCurrentDocumentOwner({ epoch == 0L }) {
                old = registry.beginSubmission(42)
                epoch++ // Simulates epoch changing while registry acquisition was suspended.
            }
            dispatches++
        }
        assertEquals(0, dispatches)
        registry.abandon()
        val fresh = registry.beginSubmission(42)
        registry.endSubmission(assertNotNull(old))
        val discarded = mutableListOf<String>()
        val current = file("fresh", discarded)
        val key = UploadKey(42,71)
        registry.completeMessage(key)
        registry.bind(key,current)
        assertEquals(listOf("fresh"), discarded, "Old lease must not consume the new in-flight terminal")
        registry.endSubmission(fresh)
    }

    @Test fun overLimitPickerCleansEntireUnsubmittedSelection() = runTest {
        val discarded = mutableListOf<String>()
        val draft = AttachmentDraft { true }
        val docs = List(MAX_PENDING_DOCUMENTS + 1) { file("file-$it", discarded) }
        draft.pick(chooser(*docs.toTypedArray()))
        assertTrue(draft.entries.isEmpty())
        assertEquals(docs.map { it.displayName }, discarded)
        assertFalse(draft.canSend)
    }

    @Test fun sameOwnerLateBatchSurvivesHistoryHoldAndNeedsExplicitLatestSend() = runTest {
        val discarded = mutableListOf<String>()
        val sent = mutableListOf<String>()
        var latest = true
        val draft = AttachmentDraft(canAct = { latest }) { true }
        val waiting = CompletableDeferred<Unit>()
        val result = CompletableDeferred<List<LocalDocument>>()
        val picking = async {
            draft.pick(object : DocumentChooser {
                override suspend fun choose(): LocalDocument? = null
                override suspend fun chooseMany(): List<LocalDocument> {
                    waiting.complete(Unit)
                    return result.await()
                }
            })
        }
        waiting.await()
        latest = false
        result.complete(listOf(file("a", discarded), file("b", discarded)))
        picking.await()
        assertEquals(listOf("a", "b"), draft.entries.map { it.document.displayName })
        assertFalse(draft.canChoose)
        assertFalse(draft.canSend)
        draft.sendAll { sent += it.displayName }
        assertTrue(sent.isEmpty())
        assertTrue(discarded.isEmpty(), "historical navigation is not owner loss")
        latest = true
        assertTrue(draft.canSend)
        assertTrue(sent.isEmpty(), "returning to latest must not auto-submit")
        draft.sendAll { sent += it.displayName }
        assertEquals(listOf("a", "b"), sent)
        assertTrue(draft.entries.isEmpty())
        assertTrue(discarded.isEmpty())
    }

    @Test fun enteringHistoryBetweenAcceptedItemsKeepsOnlyUnsubmittedTailReady() = runTest {
        var latest = true
        val discarded = mutableListOf<String>()
        val sent = mutableListOf<String>()
        val draft = AttachmentDraft(canAct = { latest }) { true }
        draft.pick(chooser(file("a", discarded), file("b", discarded), file("c", discarded)))
        draft.sendAll {
            sent += it.displayName
            latest = false // First native request accepted; no subsequent dispatch is allowed.
        }
        assertEquals(listOf("a"), sent)
        assertEquals(listOf("b", "c"), draft.entries.map { it.document.displayName })
        assertTrue(draft.entries.all { it.submission == AttachmentSubmission.Ready })
        assertFalse(draft.canSend)
        assertTrue(discarded.isEmpty())
        latest = true
        draft.sendAll { sent += it.displayName }
        assertEquals(listOf("a", "b", "c"), sent)
        assertTrue(draft.entries.isEmpty())
        assertTrue(discarded.isEmpty())
    }

    @Test fun reorderIsDisabledDuringSameOwnerHistoricalHoldEvenForRetainedAction() = runTest {
        val discarded = mutableListOf<String>()
        val sent = mutableListOf<LocalDocument>()
        val a = file("a", discarded)
        val b = file("b", discarded)
        val c = file("c", discarded)
        var latest = true
        val draft = AttachmentDraft(canAct = { latest }) { true }
        draft.pick(chooser(a,b,c))
        draft.move(c,-1)
        assertEquals(listOf(a,c,b), draft.entries.map { it.document })
        assertTrue(draft.canMove(a,1))
        // These are the exact production draft operations called by the review's
        // Move/Send callbacks. Keep the application operations, not a detached UI node.
        val retainedMove = { draft.move(a,1) }
        val retainedSend: suspend () -> Unit = { draft.sendAll { sent += it } }

        latest = false
        assertFalse(draft.canSend)
        assertFalse(draft.canMove(a,1))
        assertFalse(draft.canMove(b,-1))
        retainedMove()
        draft.move(b,-1)
        retainedSend()
        assertEquals(listOf(a,c,b), draft.entries.map { it.document })
        assertTrue(sent.isEmpty())
        assertTrue(discarded.isEmpty(), "History is not owner loss")

        latest = true
        assertTrue(draft.canMove(a,1))
        assertEquals(listOf(a,c,b), draft.entries.map { it.document })
        assertTrue(sent.isEmpty(), "Returning to latest cannot submit the batch")
        retainedMove()
        assertEquals(listOf(c,a,b), draft.entries.map { it.document })
        retainedSend()
        assertEquals(listOf(c,a,b), sent)
        assertTrue(draft.entries.isEmpty())
        assertTrue(discarded.isEmpty())
    }

    @Test fun captionAndReplyAreFrozenOnceAndOnlyAcceptedFirstItemConsumesCaption() = runTest {
        val discarded = mutableListOf<String>()
        val a = file("a", discarded)
        val b = file("b", discarded)
        val c = file("c", discarded)
        val draft = AttachmentDraft { true }
        draft.pick(chooser(a,b,c))
        val calls = mutableListOf<Triple<String,String,Long?>>()
        var captionCurrent = true
        var consumes = 0
        var completes = 0
        draft.sendBatch("caption", 19L, { captionCurrent }, {
            consumes++
            captionCurrent = false // accepted first intentionally clears the original editor snapshot
        }, { completes++ }) { row, caption, reply, mayDispatch ->
            assertTrue(mayDispatch())
            calls += Triple(row.document.displayName, caption, reply)
            if (row.document === b) throw DocumentNotQueuedException()
        }
        assertEquals(listOf<Triple<String,String,Long?>>(Triple("a","caption",19L),Triple("b","",19L)), calls)
        assertEquals(listOf(b,c), draft.entries.map { it.document })
        assertEquals(1, consumes)
        assertEquals(0, completes)
        assertTrue(draft.error.orEmpty().contains("1 из 3"))
        draft.sendBatch("", 19L, { true }, { fail("Empty retry caption must not clear draft") }, { completes++ }) { row, caption, reply, guard ->
            assertTrue(guard()); calls += Triple(row.document.displayName, caption, reply)
        }
        assertEquals(listOf<Triple<String,String,Long?>>(Triple("a","caption",19L),Triple("b","",19L),Triple("b","",19L),Triple("c","",19L)),calls)
        assertEquals(1, completes)
        assertTrue(discarded.isEmpty())
    }

    @Test fun uncertainFirstItemNeverConsumesCaptionAndUnclearedAcceptedCaptionCannotRepeat() = runTest {
        val discarded = mutableListOf<String>()
        val draft = AttachmentDraft { true }
        val a = file("a", discarded)
        val b = file("b", discarded)
        draft.pick(chooser(a,b))
        var consumes = 0
        draft.sendBatch("caption", 19L, { true }, { consumes++ }, { fail("not complete") }) { _,_,_,_ ->
            error("uncertain native response")
        }
        assertEquals(0, consumes)
        assertFalse(draft.canSend)
        draft.remove(a)
        assertTrue(discarded.isEmpty())
        val another = file("c", discarded)
        draft.pick(chooser(another))
        val sent = mutableListOf<String>()
        // Explicit removal is the user resolution. Retained caption remains usable, never auto-submitted.
        draft.sendBatch("caption", null, { true }, { error("local clear failed") }, {}) { row,_,_,_ -> sent += row.document.displayName }
        assertEquals(listOf("b"), sent)
        draft.sendBatch("caption", null, { true }, {}, {}) { _,_,_,_ -> fail("Already delivered caption cannot repeat") }
        draft.sendBatch("", null, { true }, {}, {}) { row,_,_,_ -> sent += row.document.displayName }
        assertEquals(listOf("b","c"), sent)
    }

}
