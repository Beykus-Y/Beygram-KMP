package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.calls.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun callFixtureRow(
    id: Long, chat: Long, duration: Int = 0, outgoing: Boolean = false,
    video: Boolean = false, reason: String = "callDiscardReasonMissed",
): JsonObject = tdMessageBase(id, chat, buildJsonObject {
    put("@type", "messageCall")
    put("is_video", video)
    put("duration", duration)
    put("discard_reason", buildJsonObject { put("@type", reason) })
}, outgoing)

private fun JsonObject.withTimer(seconds: Double) = JsonObject(this + ("auto_delete_in" to JsonPrimitive(seconds)))

class TdCallHistoryTest {
    // TDLib JSON omits default-valued fields: an absent offset is the
    // first page, and an absent only_missed is false. Non-default cursors
    // and the required limit are still checked against actual requests.
    private suspend fun open(gateway: TdGateway): CallHistorySession {
        gateway.callHistoryOwner.first { it != null }
        return assertNotNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
    }

    @Test fun exactConfirmedPagesDeduplicateAndRejectPrivateOrStaleRows(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val answered = callFixtureRow(8, 42, duration = 65, outgoing = true, video = true)
            val missed = callFixtureRow(7, 42)
            val declined = callFixtureRow(8, 43, reason = "callDiscardReasonDeclined")
            val noAnswer = callFixtureRow(6, 43, outgoing = true)
            val protected = callFixtureRow(5, 44)
            val secret = callFixtureRow(4, 45)
            val expiry = callFixtureRow(3, 46)
            val changed = callFixtureRow(2, 46)
            val missing = callFixtureRow(1, 46)
            val rawTimer = expiry.withTimer(30.0)
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Synthetic A"
                chatTitles[43] = "Synthetic B"
                chatProtected += 44
                chatSecret += 45
                chatHistories[42] = mutableListOf(answered, missed)
                chatHistories[43] = mutableListOf(declined, noAnswer)
                chatHistories[44] = mutableListOf(protected)
                chatHistories[45] = mutableListOf(secret)
                chatHistories[46] = mutableListOf(expiry, tdMessageBase(2, 46, tdTextContent("Not a call")))
                callSearchPages.value = mapOf(
                    "" to EngineTdFixture.CallSearchFixturePage(listOf(answered, missed, protected, secret,
                        rawTimer, changed, missing, tdMessageBase(11, 42, tdTextContent("Not a call"))), "cursor-2"),
                    "cursor-2" to EngineTdFixture.CallSearchFixturePage(listOf(answered, declined, noAnswer)),
                )
            }
            val gateway = TdGateway("fixture-call-pages", native, GhostModeController())
            try {
                assertNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    session.loadMore()
                    assertEquals(listOf(8L, 7L), session.state.value.rows.map { it.messageId })
                    assertTrue(session.state.value.canLoadMore)
                    assertEquals(CallHistoryStatus.Answered, session.state.value.rows.first().status)
                    assertTrue(session.state.value.rows.first().video)
                    assertTrue(session.state.value.rows.first().outgoing)
                    assertEquals(65, session.state.value.rows.first().durationSeconds)
                    assertEquals(CallHistoryStatus.Missed, session.state.value.rows.last().status)
                    session.loadMore()
                    val rows = session.state.value.rows
                    assertEquals(listOf(42L to 8L, 42L to 7L, 43L to 8L, 43L to 6L),
                        rows.map { it.chatId to it.messageId })
                    assertEquals(listOf(CallHistoryStatus.Answered, CallHistoryStatus.Missed,
                        CallHistoryStatus.Declined, CallHistoryStatus.NoAnswer), rows.map { it.status })
                    assertFalse(session.state.value.canLoadMore)
                    assertFalse(session.state.value.failed)
                    session.loadMore()
                    val searches = native.requestsOf("searchCallMessages")
                    assertEquals(listOf("", "cursor-2"), searches.map { it["offset"]?.jsonPrimitive?.content ?: "" })
                    assertTrue(searches.all { it.getValue("limit").jsonPrimitive.int == 50 &&
                        !(it["only_missed"]?.jsonPrimitive?.boolean ?: false) })
                    val checkedIds = native.requestsOf("getMessage").map { it.getValue("message_id").jsonPrimitive.long }
                    assertFalse(5L in checkedIds || 4L in checkedIds || 3L in checkedIds)
                    for (type in listOf("createCall", "acceptCall", "discardCall", "openChat", "viewMessages",
                        "openMessageContent", "downloadFile", "getFile", "sendMessage")) {
                        assertTrue(native.requestsOf(type).isEmpty(), "Unexpected call-history side effect: $type")
                    }
                } finally { session.close() }
                // A fresh denied chat remains hidden on another view even if
                // the test transport starts returning contradictory metadata.
                native.chatProtected -= 44
                val reopened = open(gateway)
                try {
                    reopened.loadMore()
                    assertEquals(listOf(8L, 7L), reopened.state.value.rows.map { it.messageId })
                } finally { reopened.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun filteredEmptyPageStillPaginatesAndFailedCursorRetries(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val row = callFixtureRow(9, 42)
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(row)
                callSearchPages.value = mapOf(
                    "" to EngineTdFixture.CallSearchFixturePage(emptyList(), "next"),
                    "next" to EngineTdFixture.CallSearchFixturePage(listOf(row)),
                )
            }
            val gateway = TdGateway("fixture-call-retry", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    session.loadMore()
                    assertTrue(session.state.value.loadedOnce)
                    assertTrue(session.state.value.rows.isEmpty())
                    assertTrue(session.state.value.canLoadMore)
                    native.failNextCallSearch = true
                    session.loadMore()
                    assertTrue(session.state.value.failed)
                    assertTrue(session.state.value.canLoadMore)
                    session.loadMore()
                    assertFalse(session.state.value.failed)
                    assertEquals(listOf(9L), session.state.value.rows.map { it.messageId })
                    assertEquals(listOf("", "next", "next"),
                        native.requestsOf("searchCallMessages").map { it["offset"]?.jsonPrimitive?.content ?: "" })
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldPageCannotPublishAfterDeletionOrOwnerSwitch(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val row = callFixtureRow(9, 42)
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(row)
                callSearchPages.value = mapOf("" to EngineTdFixture.CallSearchFixturePage(listOf(row)))
            }
            val gateway = TdGateway("fixture-call-retire", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    native.deferNextGetMessage = true
                    val delayed = async { session.loadMore() }
                    while (native.deferredGetMessage == null) delay(10)
                    val revision = gateway.callHistoryRevision.value
                    native.emitDelete(42, listOf(9))
                    gateway.callHistoryRevision.first { it > revision }
                    native.answerDeferredGetMessage()
                    delayed.await()
                    assertFalse(session.isCurrent())
                    assertTrue(session.state.value.rows.isEmpty())
                    // The fixture deliberately keeps repeating the stale index
                    // and GetMessage row. Sticky denial survives a fresh view.
                    val reopened = open(gateway)
                    try {
                        reopened.loadMore()
                        assertTrue(reopened.state.value.rows.isEmpty())
                    } finally { reopened.close() }
                } finally { session.close() }

                val next = open(gateway)
                try {
                    native.deferNextCallSearch = true
                    val delayed = async { next.loadMore() }
                    while (native.deferredCallSearch == null) delay(10)
                    val originalProbe = gateway.callHistoryProbe.value
                    val before = native.requestsOf("getChat").size
                    native.selfUserId = 101
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    gateway.callHistoryOwner.first { it == null }
                    assertNull(gateway.openCallHistory(originalProbe))
                    native.answerDeferredCallSearch()
                    delayed.await()
                    assertFalse(next.isCurrent())
                    assertTrue(next.state.value.rows.isEmpty())
                    assertEquals(before, native.requestsOf("getChat").size)
                    while (native.deferredGetMe == null) delay(10)
                    native.answerDeferredGetMe()
                    gateway.callHistoryOwner.first { it == 101L }
                    assertFalse(next.isCurrent())
                } finally { next.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun unrelatedTrafficAndPinChangesRetainRowsAndExactCursor(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val first = callFixtureRow(8, 42)
            val second = callFixtureRow(7, 43)
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(first)
                chatHistories[43] = mutableListOf(second)
                callSearchPages.value = mapOf(
                    "" to EngineTdFixture.CallSearchFixturePage(listOf(first), "more"),
                    "more" to EngineTdFixture.CallSearchFixturePage(listOf(second)),
                )
            }
            val gateway = TdGateway("fixture-call-unrelated-receipts", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    session.loadMore()
                    assertEquals(listOf(8L), session.state.value.rows.map { it.messageId })
                    val revision = gateway.callHistoryRevision.value
                    native.deferNextGetMessage = true
                    val nextPage = async { session.loadMore() }
                    while (native.deferredGetMessage == null) delay(10)
                    // The second page has installed its exact in-flight
                    // candidate watch and is waiting for the fresh message.
                    val unrelated = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 88L } }
                    native.emitContent(88, 8, "Unrelated synthetic text")
                    unrelated.await()
                    val deleted = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 89L } }
                    native.emitDelete(89, listOf(8))
                    deleted.await()
                    // Even a pin update with the call's numeric key is not a
                    // change in the privacy or call metadata contract.
                    val pins = assertNotNull(gateway.openPinnedMessages(42, gateway.pinnedOwnerRevision.value))
                    try {
                        val pinRevision = pins.revision.value
                        native.emitPinned(42, 8, true)
                        pins.revision.first { it >= pinRevision + 2 }
                    } finally { pins.close() }
                    assertEquals(revision, gateway.callHistoryRevision.value)
                    assertTrue(session.isCurrent())
                    assertEquals(listOf(8L), session.state.value.rows.map { it.messageId })
                    native.answerDeferredGetMessage()
                    nextPage.await()
                    assertEquals(listOf(8L, 7L), session.state.value.rows.map { it.messageId })
                    assertEquals(listOf("", "more"), native.requestsOf("searchCallMessages")
                        .map { it["offset"]?.jsonPrimitive?.content ?: "" })
                    // Ready-to-Ready must hide even the same owner's stale
                    // snapshot while its fresh GetMe is held.
                    val probe = gateway.callHistoryProbe.value
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    gateway.callHistoryOwner.first { it == null }
                    assertFalse(session.isCurrent())
                    assertNull(gateway.openCallHistory(probe))
                    while (native.deferredGetMe == null) delay(10)
                    native.answerDeferredGetMe()
                    gateway.callHistoryOwner.first { it == 99L }
                    assertFalse(session.isCurrent())
                } finally { session.close() }
                val reopened = open(gateway)
                try {
                    reopened.loadMore()
                    assertEquals(listOf(8L), reopened.state.value.rows.map { it.messageId })
                    val revision = gateway.callHistoryRevision.value
                    native.emitDelete(42, listOf(8))
                    gateway.callHistoryRevision.first { it > revision }
                    assertFalse(reopened.isCurrent())
                } finally { reopened.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun freshChatPrivacyFromAnotherGatewayReadRevokesOnlyMatchingCall(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val row = callFixtureRow(8, 42)
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 88L)
                chatHistories[42] = mutableListOf(row)
                callSearchPages.value = mapOf("" to EngineTdFixture.CallSearchFixturePage(listOf(row)))
            }
            val gateway = TdGateway("fixture-call-cross-chat-metadata", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    session.loadMore()
                    assertEquals(listOf(8L), session.state.value.rows.map { it.messageId })
                    val revision = gateway.callHistoryRevision.value
                    // No native update is emitted: actual GetChat reads are
                    // the sole evidence of this privacy change.
                    native.chatProtected += 88L
                    gateway.chats()
                    assertEquals(revision, gateway.callHistoryRevision.value)
                    assertTrue(session.isCurrent())
                    assertEquals(listOf(8L), session.state.value.rows.map { it.messageId })
                    native.chatAutoDelete[42] = 60
                    gateway.chats()
                    assertTrue(gateway.callHistoryRevision.value > revision)
                    assertFalse(session.isCurrent())
                } finally { session.close() }
                native.chatAutoDelete[42] = 0
                val reopened = open(gateway)
                try {
                    reopened.loadMore()
                    assertTrue(reopened.state.value.rows.isEmpty(), "Contradictory later metadata cannot revive denied chat")
                } finally { reopened.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun durationAndStatusMatchOriginal(): Unit {
        assertEquals("0:00", callDuration(-1))
        assertEquals("1:05", callDuration(65))
        assertEquals("2:03:04", callDuration(7384))
        val row = CallHistoryRow(1, 2, "", false, true, CallHistoryStatus.Declined, 0, 100)
        assertEquals("Входящий · Отклонён · видеозвонок", row.summary())
    }
}
