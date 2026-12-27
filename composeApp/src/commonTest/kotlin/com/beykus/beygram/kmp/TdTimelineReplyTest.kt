package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.replies.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal const val REPLY_FIXTURE_INCOMING = "Привет! Как тебе новая тема?"
internal const val REPLY_FIXTURE_QUOTE = "Как тебе новая тема?"
internal const val REPLY_FIXTURE_OUTGOING = "Пока смотрю, выглядит спокойно"

internal fun localReplyFixture(
    id: Long, chat: Long, target: Long, targetChat: Long = chat,
    quote: String? = REPLY_FIXTURE_QUOTE, position: Int = "Привет! ".length,
): JsonObject = JsonObject(tdMessageBase(id, chat, tdTextContent(REPLY_FIXTURE_OUTGOING), outgoing = true) +
    ("sender_id" to buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 99L) }) +
    ("reply_to" to buildJsonObject {
        put("@type", "messageReplyToMessage")
        put("chat_id", targetChat)
        put("message_id", target)
        if (quote != null) put("quote", buildJsonObject {
            put("@type", "textQuote")
            put("text", tdFormattedText(quote))
            put("position", position)
            put("is_manual", true)
        })
        // A raw cached content payload is never trusted or displayed.
        put("content", tdTextContent("RAW_CACHED_REPLY_MUST_NOT_LEAK"))
    }))

class TdTimelineReplyTest {
    private suspend fun open(gateway: TdGateway, chat: Long = 42): TimelineReplySession {
        gateway.replyOwner.first { it == 99L }
        return assertNotNull(gateway.openTimelineReplies(chat, gateway.replyProbe.value))
    }

    private fun fixture(): EngineTdFixture = EngineTdFixture().apply {
        chatTitles[42] = "Анна"
        contactUsers[5] = Triple("Анна", "", "")
        chatIds += 42L
        chatHistories[42] = mutableListOf(
            tdMessageBase(100, 42, tdTextContent(REPLY_FIXTURE_INCOMING)),
            localReplyFixture(101, 42, 100),
        )
    }

    @Test fun exactQuoteAndSenderComeFromFreshSameChatNativeRows(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = fixture()
            val gateway = TdGateway("fixture-timeline-replies", native, GhostModeController())
            try {
                assertNull(gateway.openTimelineReplies(42, gateway.replyProbe.value))
                loginEngineGatewayToReady(gateway)
                val history = gateway.history(42)
                assertEquals(100L, history.single { it.id == 101L }.replyTargetId)
                assertNull(history.single { it.id == 100L }.replyTargetId)
                val session = open(gateway)
                try {
                    val result = assertIs<ReplyPreviewFetch.Found>(session.preview(101, 100))
                    assertEquals("Анна", result.quote.title)
                    assertEquals(REPLY_FIXTURE_QUOTE, result.quote.text)
                    assertTrue(session.retains(result.quote))
                    val requests = native.requestsOf("getMessage")
                    assertEquals(listOf(101L, 100L), requests.map { it.getValue("message_id").jsonPrimitive.long })
                    assertTrue(requests.all { it.getValue("chat_id").jsonPrimitive.long == 42L })
                    assertEquals(5L, native.requestsOf("getUser").last().getValue("user_id").jsonPrimitive.long)
                    for (type in listOf("getRepliedMessage", "downloadFile", "viewMessages", "openMessageContent", "sendMessage")) {
                        assertTrue(native.requestsOf(type).isEmpty(), "Unexpected reply preview side effect: $type")
                    }
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun foreignMismatchedTimedAndProtectedRepliesNeverExposePayload(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = fixture().apply {
                chatHistories[42] = mutableListOf(
                    tdMessageBase(100, 42, tdTextContent(REPLY_FIXTURE_INCOMING)),
                    localReplyFixture(101, 42, 100, targetChat = 88),
                    localReplyFixture(102, 42, 100, quote = "Old deleted quote", position = 0),
                    localReplyFixture(103, 42, 99),
                    JsonObject(tdMessageBase(99, 42, tdTextContent("Ephemeral target")) +
                        ("auto_delete_in" to JsonPrimitive(30.0))),
                    JsonObject(localReplyFixture(104, 42, 100) + ("can_be_saved" to JsonPrimitive(false))),
                    localReplyFixture(105, 42, 777),
                )
                chatProtected += 43L
                chatSecret += 44L
                chatAutoDelete[45] = 60
            }
            val gateway = TdGateway("fixture-reply-private", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val rows = gateway.history(42).associateBy { it.id }
                assertNull(rows.getValue(101).replyTargetId)
                assertNull(rows.getValue(104).replyTargetId)
                val session = open(gateway)
                try {
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(101, 100))
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(102, 100))
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(103, 99))
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(104, 100))
                    assertFalse(session.preview(105, 777) is ReplyPreviewFetch.Found)
                    assertTrue(native.requestsOf("getMessage").none {
                        it.getValue("chat_id").jsonPrimitive.long == 88L
                    })
                    assertTrue(native.requestsOf("getUser").isEmpty())
                } finally { session.close() }
                for (id in 43L..45L) {
                    val denied = open(gateway, id)
                    try {
                        val before = native.requestsOf("getMessage").size
                        denied.preview(101, 100)
                        assertEquals(before, native.requestsOf("getMessage").size)
                    } finally { denied.close() }
                }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun relevantDeleteAndFreshChatPrivacyInvalidateExistingQuoteButUnrelatedTrafficDoesNot(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = fixture()
            val gateway = TdGateway("fixture-reply-receipts", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val result = assertIs<ReplyPreviewFetch.Found>(session.preview(101, 100))
                    val unrelated = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 88L } }
                    native.emitContent(88, 100, "Unrelated synthetic update")
                    unrelated.await()
                    assertTrue(session.retains(result.quote))
                    // Fresh chat metadata only, without UpdateChatMessageAutoDeleteTime.
                    native.chatAutoDelete[42] = 60
                    gateway.chats()
                    assertFalse(session.retains(result.quote))
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun freshTargetSpoilerRevokesPreviouslyVisibleQuoteWithoutUpdate(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = fixture()
            val gateway = TdGateway("fixture-reply-spoiler", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val previous = assertIs<ReplyPreviewFetch.Found>(session.preview(101, 100))
                    val spoiler = buildJsonObject {
                        put("@type", "messageText")
                        put("text", buildJsonObject {
                            put("@type", "formattedText")
                            put("text", REPLY_FIXTURE_INCOMING)
                            put("entities", buildJsonArray {
                                add(buildJsonObject {
                                    put("@type", "textEntity")
                                    put("offset", 8)
                                    put("length", REPLY_FIXTURE_QUOTE.length)
                                    put("type", buildJsonObject { put("@type", "textEntityTypeSpoiler") })
                                })
                            })
                        })
                    }
                    native.chatHistories[42] = mutableListOf(tdMessageBase(100, 42, spoiler), localReplyFixture(101, 42, 100))
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(101, 100))
                    assertFalse(session.retains(previous.quote))
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun delayedSourceCannotPublishAcrossDeletionOrReadyHold(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = fixture()
            val gateway = TdGateway("fixture-reply-held", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val revision = session.revisionNow().receipt
                    native.deferNextGetMessage = true
                    val delayed = async { session.preview(101, 100) }
                    while (native.deferredGetMessage == null) delay(10)
                    native.emitDelete(42, listOf(100))
                    session.changes.first { it.receipt >= revision + 2 }
                    native.answerDeferredGetMessage()
                    assertFalse(delayed.await() is ReplyPreviewFetch.Found)
                    val before = native.requestsOf("getMessage").size
                    assertEquals(ReplyPreviewFetch.Omit, session.preview(101, 100))
                    assertEquals(before, native.requestsOf("getMessage").size)
                    val probe = gateway.replyProbe.value
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    gateway.replyOwner.first { it == null }
                    assertFalse(session.isCurrent())
                    assertNull(gateway.openTimelineReplies(42, probe))
                    while (native.deferredGetMe == null) delay(10)
                    native.answerDeferredGetMe()
                    gateway.replyOwner.first { it == 99L }
                    assertFalse(session.isCurrent())
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
