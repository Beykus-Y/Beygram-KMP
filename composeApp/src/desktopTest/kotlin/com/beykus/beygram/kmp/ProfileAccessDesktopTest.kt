package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.profiles.ProfileUnavailable
import com.beykus.beygram.kmp.profiles.SharedMediaCounts
import com.beykus.beygram.kmp.profiles.SharedMediaKind
import com.beykus.beygram.kmp.ui.profile.verifiedProfileHttps
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLogMessageHandler
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration

class ProfileAccessDesktopTest {
    @Test fun expiredProtectedAndForeignRowsCannotEscapeProfileScope() = runBlocking {
        val root = Files.createTempDirectory("safe-profile")
        val fake = ProfileFixture()
        val native = TdGateway(root.toString(), fake)
        try {
            withTimeout(12_000) {
                native.start()
                native.login.first { it == LoginStep.Ready }
                val profile = native.profiles()
                fake.mode = "secret"
                assertEquals(SharedMediaCounts(), profile.sharedMediaCounts(42))
                assertTrue(profile.sharedMedia(42, SharedMediaKind.Links).items.isEmpty())
                fake.mode = "protected"
                assertEquals(SharedMediaCounts(), profile.sharedMediaCounts(42))
                assertTrue(profile.sharedMedia(42, SharedMediaKind.Links).items.isEmpty())
                fake.mode = "different"
                assertFailsWith<ProfileUnavailable> { profile.sharedMediaCounts(42) }
                assertFalse(fake.calls.any { it == "searchChatMessages" || it == "getChatMessageCount" })
                fake.mode = "normal"
                val page = profile.sharedMedia(42, SharedMediaKind.Links)
                assertEquals(listOf(12L), page.items.map { it.messageId })
                assertEquals("https://example.com/song", page.items.single().url)
                assertEquals(5L, page.nextFromMessageId)
                assertTrue(page.hasMore)
                assertFalse(profile.sharedMedia(42, SharedMediaKind.Links, 5).hasMore)

                val before = profile.currentRevision(42)
                fake.holdSearch = true
                val pending = async {
                    runCatching { profile.sharedMedia(42, SharedMediaKind.Links) }
                }
                val reply = fake.pending.receive()
                fake.revoke()
                profile.revision(42).first { it != before }
                fake.answer(reply)
                assertIs<ProfileUnavailable>(pending.await().exceptionOrNull())
                assertEquals(SharedMediaCounts(), profile.sharedMediaCounts(42))
                assertTrue(profile.sharedMedia(42, SharedMediaKind.Links).items.isEmpty())
                assertFalse(fake.calls.contains("downloadFile"))
            }
        } finally {
            withTimeout(4_000) { native.shutdown() }
            root.toFile().deleteRecursively()
        }
    }

    @Test fun memberEnumerationChecksFreshTdlibVisibilityAndLinksAreConservative() = runBlocking {
        val root = Files.createTempDirectory("safe-profile-members")
        val fake = ProfileFixture()
        val native = TdGateway(root.toString(), fake)
        try {
            withTimeout(12_000) {
                native.start()
                native.login.first { it == LoginStep.Ready }
                val profile = native.profiles()
                fake.mode = "group"
                fake.hidden = true
                assertTrue(profile.loadMembers(42, 0, 10).isEmpty())
                fake.hidden = false
                fake.canList = false
                assertTrue(profile.loadMembers(42, 0, 10).isEmpty())
                assertFalse(fake.calls.contains("getSupergroupMembers"))
                fake.canList = true
                assertTrue(profile.loadMembers(42, 0, 10).isEmpty())
                assertEquals(1, fake.calls.count { it == "getSupergroupMembers" })
            }
        } finally {
            withTimeout(4_000) { native.shutdown() }
            root.toFile().deleteRecursively()
        }
        assertEquals("https://example.com/path?q=a%20b", verifiedProfileHttps("https://example.com/path?q=a%20b"))
        listOf(
            "http://example.com", "tg://example.com", "javascript:alert(1)", "https://a.com@other.com",
            "https://example.com:444", "https://127.0.0.1/", "https://a.internal/", "https://127.0.0.0x1/", "https://a.com\\other",
            "https://a.com/q%r", "https://a.com/\nnext", "https://\u202eexample.org",
        ).forEach { assertNull(verifiedProfileHttps(it), it) }
    }
}

private class ProfileFixture : TdLib {
    @Volatile var mode = "normal"
    @Volatile var hidden = true
    @Volatile var canList = true
    @Volatile var holdSearch = false
    val calls = ConcurrentLinkedQueue<String>()
    val pending = Channel<JsonObject>(Channel.UNLIMITED)
    private val events = Channel<String>(Channel.UNLIMITED)
    override fun createClientId() = 1

    override fun send(clientId: Int, request: String) {
        val command = Json.parseToJsonElement(request).jsonObject
        val kind = command.getValue("@type").jsonPrimitive.content
        calls.add(kind)
        val reply = buildJsonObject {
            put("@client_id", clientId)
            command["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> { put("@type", "optionValueString"); put("value", "1.8.71") }
                "getChat" -> {
                    put("@type", "chat"); put("id", if (mode == "different") 43 else 42)
                    put("title", "Local profile fixture"); put("has_protected_content", mode == "protected")
                    put("type", when (mode) {
                        "secret" -> obj("""{"@type":"chatTypeSecret","secret_chat_id":4,"user_id":9}""")
                        "group" -> obj("""{"@type":"chatTypeSupergroup","supergroup_id":7,"is_channel":false}""")
                        else -> obj("""{"@type":"chatTypePrivate","user_id":9}""")
                    })
                    for ((key, type) in listOf("permissions" to "chatPermissions",
                        "notification_settings" to "chatNotificationSettings", "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat")) put(key, buildJsonObject { put("@type", type) })
                }
                "getSupergroupFullInfo" -> {
                    put("@type", "supergroupFullInfo"); put("can_get_members", canList); put("has_hidden_members", hidden)
                }
                "getSupergroupMembers" -> {
                    put("@type", "chatMembers"); put("total_count", 0); put("members", buildJsonArray {})
                }
                "getChatMessageCount" -> { put("@type", "count"); put("count", 4) }
                "searchChatMessages" -> {
                    put("@type", "foundChatMessages"); put("total_count", 4); put("next_from_message_id", 5)
                    put("messages", buildJsonArray {
                        add(linkMessage(12, 42, true, "https://example.com/song"))
                        add(linkMessage(11, 77, true, "https://example.com/other"))
                        add(linkMessage(10, 42, false, "https://example.com/private"))
                        add(linkMessage(9, 42, true, "tg://example.com"))
                        add(linkMessage(8, 42, true, "https://example.com/ephemeral", ephemeral = true))
                    })
                }
                else -> put("@type", "ok")
            }
        }
        if (kind == "searchChatMessages" && holdSearch) pending.trySend(reply) else answer(reply)
        if (kind == "getOption" && command["name"]?.jsonPrimitive?.content == "version") authorize("authorizationStateReady")
        if (kind == "close") { authorize("authorizationStateClosed"); events.close() }
    }

    private fun linkMessage(id: Int, chat: Int, save: Boolean, url: String, ephemeral: Boolean = false) =
        buildJsonObject {
            put("@type", "message"); put("id", id); put("chat_id", chat); put("can_be_saved", save)
            for (key in listOf("sender_id", "receiver_id")) {
                put(key, obj("""{"@type":"messageSenderUser","user_id":9}"""))
            }
            if (ephemeral) put("self_destruct_type", obj("""{"@type":"messageSelfDestructTypeTimer","self_destruct_time":1}"""))
            put("content", buildJsonObject {
                put("@type", "messageText")
                put("text", buildJsonObject {
                    put("@type", "formattedText"); put("text", "Fixture")
                    put("entities", buildJsonArray {
                        add(buildJsonObject {
                            put("@type", "textEntity"); put("offset", 0); put("length", 7)
                            put("type", buildJsonObject { put("@type", "textEntityTypeTextUrl"); put("url", url) })
                        })
                    })
                })
            })
        }

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject
    fun answer(reply: JsonObject) { events.trySend(reply.toString()) }
    fun revoke() { events.trySend("""{"@type":"updateChatHasProtectedContent","@client_id":1,"chat_id":42,"has_protected_content":true}""") }
    private fun authorize(type: String) {
        events.trySend("""{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}""")
    }
    override suspend fun receive(timeout: Duration) =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) = Unit
}
