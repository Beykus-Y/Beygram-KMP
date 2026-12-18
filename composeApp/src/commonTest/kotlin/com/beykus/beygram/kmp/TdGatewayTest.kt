package com.beykus.beygram.kmp

import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLogMessageHandler
import io.xbot.tdlib.TdLibUnavailableException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration

/** TDLib's documented JSON interface, exercised below the real wrapper's request routing/serialization. */
private class ScriptedTd(private val queueSends: Boolean = false) : TdLib {
    private data class Outbox(val id: Int, val text: String, val status: TextStatus)
    private val outbox = MutableStateFlow<Outbox?>(null)

    private fun fixtureError() = buildJsonObject {
        put("@type","error"); put("code",403); put("message","Fixture rejection")
    }

    private fun message(row: Outbox?) = buildJsonObject {
        put("@type","message"); put("id",row?.id ?: 7); put("chat_id",42)
        put("is_outgoing", row != null)
        put("sender_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",5) })
        put("receiver_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",9) })
        put("content",buildJsonObject {
            put("@type","messageText")
            put("text",buildJsonObject { put("@type","formattedText"); put("text",row?.text ?: "fixture") })
        })
        when (row?.status) {
            TextStatus.Pending -> put("sending_state",buildJsonObject { put("@type","messageSendingStatePending") })
            TextStatus.Failed -> put("sending_state",buildJsonObject {
                put("@type","messageSendingStateFailed"); put("error",fixtureError())
            })
            else -> Unit
        }
    }

    fun resolveQueuedSend(finalStatus: TextStatus) {
        val pending = requireNotNull(outbox.value)
        check(pending.status == TextStatus.Pending && finalStatus != TextStatus.Pending)
        val final = pending.copy(id = if (finalStatus == TextStatus.Sent) 22 else pending.id, status = finalStatus)
        outbox.value = final
        val event = buildJsonObject {
            put("@client_id",1)
            put("@type", if (finalStatus == TextStatus.Sent) "updateMessageSendSucceeded" else "updateMessageSendFailed")
            put("old_message_id",pending.id)
            put("message",message(final))
            if (finalStatus == TextStatus.Failed) put("error",fixtureError())
        }
        check(events.trySend(event.toString()).isSuccess)
    }
    val requests = mutableListOf<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    fun emitAuth(state: String) {
        events.trySend("""{"@client_id":1,"@type":"updateAuthorizationState","authorization_state":{"@type":"$state"}}""")
    }
    override fun createClientId() = 1
    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json["@type"]!!.jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId); put("@extra", json.getValue("@extra"))
            when (kind) {
                "getOption" -> { put("@type", "optionValueString"); put("value", "1.8.71") }
                "loadChats" -> { put("@type","error"); put("code",404); put("message","No more chats") }
                "getChats" -> { put("@type","chats"); put("chat_ids",buildJsonArray {}) }
                "getChatHistory" -> {
                    put("@type","messages")
                    put("messages",buildJsonArray { add(message(outbox.value)) })
                }
                "sendMessage" -> if (queueSends) {
                    val text = json.getValue("input_message_content").jsonObject
                        .getValue("text").jsonObject.getValue("text").jsonPrimitive.content
                    val pending = Outbox(21,text,TextStatus.Pending)
                    outbox.value = pending
                    message(pending).forEach { (name,value) -> put(name,value) }
                    val update = buildJsonObject {
                        put("@client_id",clientId); put("@type","updateNewMessage"); put("message",message(pending))
                    }
                    check(events.trySend(update.toString()).isSuccess)
                } else fixtureError().forEach { (name,value) -> put(name,value) }
                else -> put("@type","ok")
            }
        }
        events.trySend(answer.toString())
        when (kind) {
            "getOption" -> emitAuth("authorizationStateWaitTdlibParameters")
            "setTdlibParameters" -> emitAuth("authorizationStateWaitPhoneNumber")
            "close" -> { emitAuth("authorizationStateClosed"); events.close() }
        }
    }
    // Wait until an event or scripted close. Timeouts belong to the test caller, not the
    // fixture's receive loop: cancellation at a timeout boundary can consume an event.
    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
}
class TdGatewayTest {
    @Test fun nativeProtocolRoutesAuthListOpenSendAndClose() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd()
            val gateway = TdGateway("fixture-only", native)
            try {
                assertEquals("1.8.71",gateway.start())
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(1,"fixture")
                gateway.login.first { it == LoginStep.Phone }
                gateway.authenticate(LoginStep.Phone,"+10000000000")
                assertEquals(emptyList(),gateway.chats())
                gateway.open(42)
                assertEquals(listOf(TextRow(7,"fixture",false)),gateway.history(42))
                assertTrue(native.requests.none { it["@type"]?.jsonPrimitive?.content == "sendMessage" })
                assertFailsWith<IllegalArgumentException> { gateway.send(42," ") }
                val denied = assertFailsWith<io.xbot.tdlib.client.TdException> { gateway.send(42,"explicit tap") }
                assertEquals(403, denied.code)
                val sent = native.requests.single { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
                assertEquals(42, sent.getValue("chat_id").jsonPrimitive.int)
                assertEquals("explicit tap",sent.getValue("input_message_content").jsonObject
                    .getValue("text").jsonObject.getValue("text").jsonPrimitive.content)
                gateway.leave(42)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun acceptedSendCanFailLaterWithoutLosingItsText() = verifyOutbox(TextStatus.Failed,21L)

    @Test fun pendingSendBecomesServerAcceptedAndGetsItsServerId() = verifyOutbox(TextStatus.Sent,22L)

    private fun verifyOutbox(result: TextStatus, finalId: Long) = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(queueSends = true)
            val gateway = TdGateway("fixture-only",native)
            val exactText = "  line one\n    line two  "
            val snapshots = Channel<List<TextRow>>(Channel.UNLIMITED)
            try {
                suspend fun nextSnapshot(label: String) =
                    withTimeoutOrNull(4_000) { snapshots.receive() } ?: fail("No history snapshot after $label")
                gateway.start()
                gateway.open(42)
                val observing = launch { gateway.observeHistory(42).collect { snapshots.send(it) } }
                try {
                    assertEquals(listOf(TextRow(7,"fixture",false)), nextSnapshot("initial load"))
                    gateway.send(42,exactText)
                    assertEquals(listOf(TextRow(21,exactText,true,TextStatus.Pending)),nextSnapshot("TDLib enqueue"))
                    native.resolveQueuedSend(result)
                    assertEquals(listOf(TextRow(finalId,exactText,true,result)),nextSnapshot("TDLib $result update"))
                } finally {
                    observing.cancelAndJoin()
                    gateway.leave(42)
                }
            } finally { gateway.shutdown() }
        } }
    }
}
