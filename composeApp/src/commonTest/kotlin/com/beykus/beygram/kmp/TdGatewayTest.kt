package com.beykus.beygram.kmp

import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration

/** TDLib's documented JSON interface, exercised below the real wrapper's request routing/serialization. */
private class ScriptedTd : TdLib {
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
                    put("messages",buildJsonArray {
                        add(buildJsonObject {
                            put("@type","message"); put("id",7); put("chat_id",42)
                            put("sender_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",5) })
                            put("receiver_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",9) })
                            put("content",buildJsonObject { put("@type","messageText"); put("text",buildJsonObject {
                                put("@type","formattedText"); put("text","fixture")
                            }) })
                        })
                    })
                }
                "sendMessage" -> { put("@type","error"); put("code",403); put("message","Fixture rejection") }
                else -> put("@type","ok")
            }
        }
        events.trySend(answer.toString())
        when (kind) {
            "getOption" -> emitAuth("authorizationStateWaitTdlibParameters")
            "setTdlibParameters" -> emitAuth("authorizationStateWaitPhoneNumber")
            "close" -> emitAuth("authorizationStateClosed")
        }
    }
    override suspend fun receive(timeout: Duration): String? = withTimeoutOrNull(timeout) { events.receive() }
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
}
