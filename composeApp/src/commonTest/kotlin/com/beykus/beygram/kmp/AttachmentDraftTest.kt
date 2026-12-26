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

}
