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

    @Test fun sharedFreshChatPrivacyFromMusicRevokesBothViewsButNonAudioAndUnrelatedDoNot(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val call = callFixtureRow(80, 42)
            val native = fixture().apply {
                chatIds += 88L
                chatHistories.getValue(42).add(call)
                callSearchPages.value = mapOf("" to EngineTdFixture.CallSearchFixturePage(listOf(call)))
            }
            val gateway = TdGateway("fixture-shared-chat-privacy", native, GhostModeController())
            try {
                // iOS currently does not expose a Telegram music-file gateway.
                // Android/Desktop run the cross-authority native regression.
                val music = gateway.telegramMusicGateway
                if (!music.supported) return@withTimeout
                loginEngineGatewayToReady(gateway)
                val reply = open(gateway)
                val calls = assertNotNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
                try {
                    val quote = assertIs<ReplyPreviewFetch.Found>(reply.preview(101, 100)).quote
                    calls.loadMore()
                    assertEquals(listOf(80L), calls.state.value.rows.map { it.messageId })
                    val identity = assertNotNull(music.identity.first { it != null })
                    // A true fresh GetMessage which is not audio denies only the music origin,
                    // not the chat, timeline quote, or existing call metadata.
                    for (id in listOf(100L, 80L)) {
                        assertEquals(TelegramMusicLookup.Denied, music.inspect(TelegramMusicOrigin(99, 42, id), identity))
                        assertTrue(reply.retains(quote))
                        assertTrue(calls.isCurrent())
                    }
                    native.chatProtected += 88L
                    gateway.chats()
                    assertTrue(reply.retains(quote))
                    assertTrue(calls.isCurrent())
                    // The shared observer must discover fresh chat privacy from a real existing
                    // music gateway GetChat RPC, without another native update or extra read.
                    native.chatAutoDelete[42] = 60
                    val reads = native.requestsOf("getChat").size
                    assertEquals(TelegramMusicLookup.Denied, music.inspect(TelegramMusicOrigin(99, 42, 101), identity))
                    assertEquals(reads + 1, native.requestsOf("getChat").size)
                    assertFalse(reply.retains(quote))
                    assertFalse(calls.isCurrent())
                } finally { reply.close(); calls.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun sharedGetChatReceiptSignalsCannotExposeOtherPublishedPrivateView(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val call = callFixtureRow(80, 42)
            val native = fixture().apply {
                chatHistories.getValue(42).add(call)
                callSearchPages.value = mapOf("" to EngineTdFixture.CallSearchFixturePage(listOf(call)))
            }
            val gateway = TdGateway("fixture-shared-chat-signal-order", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val reply = open(gateway)
                val calls = assertNotNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
                try {
                    val quote = assertIs<ReplyPreviewFetch.Found>(reply.preview(101, 100)).quote
                    calls.loadMore()
                    assertEquals(listOf(80L), calls.state.value.rows.map { it.messageId })
                    assertTrue(reply.retains(quote))
                    // Unconfined observers check the opposite view at the actual
                    // publication signal, not after the native read returns.
                    val beforeCall = gateway.callHistoryRevision.value
                    val beforeReply = reply.revisionNow().receipt
                    val replyValidAtCallSignal = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        gateway.callHistoryRevision.first { it > beforeCall }
                        reply.retains(quote)
                    }
                    val callsValidAtReplySignal = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        reply.changes.first { it.receipt > beforeReply }
                        calls.isCurrent()
                    }
                    // Metadata is discovered through the actual existing chat-list
                    // GetChat; no native update or music denial can hide the race.
                    native.chatProtected += 42L
                    gateway.chats()
                    assertFalse(replyValidAtCallSignal.await())
                    assertFalse(callsValidAtReplySignal.await())
                    assertFalse(reply.retains(quote))
                    assertFalse(calls.isCurrent())
                } finally { reply.close(); calls.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun ownCallPageGetChat404RevokesQuoteWithoutRetiringUnpublishedCallPage(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val call = callFixtureRow(80, 42)
            val native = fixture().apply {
                chatHistories.getValue(42).add(call)
                callSearchPages.value = mapOf("" to EngineTdFixture.CallSearchFixturePage(listOf(call)))
            }
            val gateway = TdGateway("fixture-shared-chat-404", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val reply = open(gateway)
                val calls = assertNotNull(gateway.openCallHistory(gateway.callHistoryProbe.value))
                try {
                    val quote = assertIs<ReplyPreviewFetch.Found>(reply.preview(101, 100)).quote
                    native.failGetChatIds += 42L
                    val reads = native.requestsOf("getChat").size
                    calls.loadMore()
                    assertEquals(reads + 1, native.requestsOf("getChat").size)
                    assertTrue(calls.isCurrent(), "An own in-flight denial may omit an unpublished row without retiring the view")
                    assertTrue(calls.state.value.loadedOnce)
                    assertFalse(calls.state.value.failed)
                    assertTrue(calls.state.value.rows.isEmpty())
                    assertFalse(reply.retains(quote))
                } finally { reply.close(); calls.close() }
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
