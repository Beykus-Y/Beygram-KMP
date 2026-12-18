package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.interactions.*
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration

class MessagePermissionsDesktopTest {
    @Test fun noExportWithoutBothNativeRightsAndKnownSafeContent(): Unit = runBlocking {
        withFixture { f, actions ->
            assertEquals("Fixture text", actions.copyText(42, 8))
            f.hasProtectedChat = true
            val blocked = actions.capabilities(42, 8)
            assertFalse(blocked.canCopyText)
            assertFalse(blocked.canForward)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.copyText(42, 8) }.reason)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.forwardMessage(42, 8, 99) }.reason)
            f.hasProtectedChat = false
            f.canBeCopied = false
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.copyText(42, 8) }.reason)
            f.canBeCopied = true
            f.canBeSaved = false
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.copyText(42, 8) }.reason)
            f.canBeSaved = true
            f.messageProtectedBySender = true
            assertFalse(actions.capabilities(42, 8).canForward)
            assertFalse(actions.capabilities(42, 8).canCopyText)
            assertTrue(f.mutations.tryReceive().isFailure)
        }
    }

    @Test fun forwardReportsOnlyOneCorrectlyScopedQueuedResultAndNeverPays(): Unit = runBlocking {
        withFixture { f, actions ->
            f.forwardReply = "[null]"
            assertEquals(MessageActionError.NotAccepted,
                assertFailsWith<MessageActionException> { actions.forwardMessage(42, 8, 99) }.reason)
            assertEquals("forwardMessages", f.mutations.receive().getValue("@type").jsonPrimitive.content)
            f.forwardReply = "[${f.message(8, 42)}]"
            assertEquals(MessageActionError.NotAccepted,
                assertFailsWith<MessageActionException> { actions.forwardMessage(42, 8, 99) }.reason)
            f.mutations.receive()
            f.forwardReply = "[${f.message(88, 99)},null]"
            assertEquals(MessageActionError.NotAccepted,
                assertFailsWith<MessageActionException> { actions.forwardMessage(42, 8, 99) }.reason)
            f.mutations.receive()
            f.forwardReply = "[${f.message(88, 99)}]"
            assertEquals(ForwardQueued(99, 88), actions.forwardMessage(42, 8, 99))
            val wire = f.mutations.receive()
            assertEquals(99, wire.getValue("chat_id").jsonPrimitive.int)
            assertEquals(42, wire.getValue("from_chat_id").jsonPrimitive.int)
            val options = wire["options"]?.jsonObject
            assertEquals(0, options?.get("paid_message_star_count")?.jsonPrimitive?.intOrNull ?: 0)
            assertFalse(options?.get("allow_paid_broadcast")?.jsonPrimitive?.booleanOrNull ?: false)
        }
    }

    @Test fun revocationIsExplicitCheckedAndOnlyMeIsNotOfferedWhereTdlibAlwaysRevokes(): Unit = runBlocking {
        withFixture { f, actions ->
            f.canDeleteEveryone = false
            assertEquals(setOf(MessageDeleteScope.LocalOnly), actions.capabilities(42, 8).deleteScopes)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.deleteMessage(42, 8, MessageDeleteScope.Everyone) }.reason)
            assertTrue(f.mutations.tryReceive().isFailure)
            actions.deleteMessage(42, 8, MessageDeleteScope.LocalOnly)
            assertFalse(f.mutations.receive()["revoke"]?.jsonPrimitive?.booleanOrNull ?: false)
            f.sourceIsSupergroup = true
            f.canDeleteEveryone = true
            assertEquals(setOf(MessageDeleteScope.Everyone), actions.capabilities(42, 8).deleteScopes)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.deleteMessage(42, 8, MessageDeleteScope.LocalOnly) }.reason)
            assertTrue(f.mutations.tryReceive().isFailure)
            actions.deleteMessage(42, 8, MessageDeleteScope.Everyone)
            assertTrue(f.mutations.receive().getValue("revoke").jsonPrimitive.boolean)
        }
    }

    @Test fun paidAndCustomReactionsAreDisplayOnlyAndARevokedPermissionStopsMutation(): Unit = runBlocking {
        withFixture { f, actions ->
            assertEquals(listOf("👍"), actions.capabilities(42, 8).ordinaryReactions)
            val displayed = actions.reactions(42, 8)
            assertEquals(
                listOf(MessageReactionKind.Ordinary, MessageReactionKind.Custom, MessageReactionKind.Paid),
                displayed.map(MessageReactionSummary::kind),
            )
            assertEquals("", displayed.last().emoji)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.addReaction(42, 8, "⭐") }.reason)
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.removeReaction(42, 8, "⭐") }.reason)
            f.canEdit = false
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.editMessage(42, 8, "New text") }.reason)
            f.canReply = false
            assertEquals(MessageActionError.PermissionDenied,
                assertFailsWith<MessageActionException> { actions.sendReply(42, 8, "Draft") }.reason)
            assertTrue(f.mutations.tryReceive().isFailure)
            actions.addReaction(42, 8, "👍")
            val write = f.mutations.receive()
            assertEquals("addMessageReaction", write.getValue("@type").jsonPrimitive.content)
            assertEquals("reactionTypeEmoji",
                write.getValue("reaction_type").jsonObject.getValue("@type").jsonPrimitive.content)
        }
    }

    @Test fun authFailureRateLimitAndWireScopeAreNotTreatedAsEmptyContent(): Unit = runBlocking {
        withFixture { f, actions ->
            for ((code, reason) in listOf(
                403 to MessageActionError.PermissionDenied, 404 to MessageActionError.NotFound,
                429 to MessageActionError.Unavailable,
            )) {
                f.messageError = code
                assertEquals(reason, assertFailsWith<MessageActionException> { actions.copyText(42, 8) }.reason)
            }
            f.messageError = 0
            f.returnOtherSource = true
            assertEquals(MessageActionError.NotFound,
                assertFailsWith<MessageActionException> { actions.copyText(42, 8) }.reason)
            assertTrue(f.mutations.tryReceive().isFailure)
        }
    }

    private suspend fun withFixture(block: suspend (PermissionFixture, MessageInteractionsGateway) -> Unit) {
        val root = Files.createTempDirectory("td-interaction-fixture")
        val fixture = PermissionFixture()
        val gateway = TdGateway(root.toString(), fixture)
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                block(fixture, gateway.messageInteractions())
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            root.toFile().deleteRecursively()
        }
    }
}

private class PermissionFixture : TdLib {
    @Volatile var hasProtectedChat = false
    @Volatile var canBeSaved = true
    @Volatile var canBeCopied = true
    @Volatile var messageProtectedBySender = false
    @Volatile var canDeleteEveryone = true
    @Volatile var sourceIsSupergroup = false
    @Volatile var canEdit = true
    @Volatile var canReply = true
    @Volatile var messageError = 0
    @Volatile var returnOtherSource = false
    @Volatile var forwardReply = "[null]"
    val mutations = Channel<JsonObject>(Channel.UNLIMITED)
    private val events = Channel<String>(Channel.UNLIMITED)
    private val ordinary = """{"@type":"reactionTypeEmoji","emoji":"👍"}"""
    private val custom = """{"@type":"reactionTypeCustomEmoji","custom_emoji_id":"77"}"""
    private val paid = """{"@type":"reactionTypePaid"}"""

    override fun createClientId() = 1

    fun message(number: Long, chat: Long): JsonObject = buildJsonObject {
        put("@type", "message")
        put("id", number)
        put("chat_id", chat)
        put("can_be_saved", true)
        for (field in listOf("sender_id", "receiver_id")) {
            put(field, buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9) })
        }
        put("content", Json.parseToJsonElement(
            """{"@type":"messageText","text":{"@type":"formattedText","text":"Fixture text"}}""",
        ))
        put("interaction_info", buildJsonObject {
            put("@type", "messageInteractionInfo")
            put("reactions", buildJsonObject {
                put("@type", "messageReactions")
                put("reactions", buildJsonArray {
                    for (data in listOf(ordinary, custom, paid)) add(buildJsonObject {
                        put("@type", "messageReaction"); put("type", Json.parseToJsonElement(data))
                        put("total_count", 1); put("is_chosen", true)
                    })
                })
            })
        })
    }

    private fun auth(kind: String) {
        events.trySend("""{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$kind"}}""")
    }

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> { put("@type", "optionValueString"); put("value", "1.8.71") }
                "getChat" -> {
                    val id = json.getValue("chat_id").jsonPrimitive.long
                    put("@type", "chat"); put("id", id); put("title", "Fixture chat")
                    put("has_protected_content", id == 42L && hasProtectedChat)
                    put("type", buildJsonObject {
                        if (id == 42L && sourceIsSupergroup) {
                            put("@type", "chatTypeSupergroup"); put("supergroup_id", 255)
                        } else {
                            put("@type", "chatTypePrivate"); put("user_id", id)
                        }
                    })
                    for ((key, type) in listOf("permissions" to "chatPermissions",
                        "notification_settings" to "chatNotificationSettings", "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat")) put(key, buildJsonObject { put("@type", type) })
                }
                "getMessage" -> {
                    if (messageError != 0) {
                        put("@type", "error"); put("code", messageError); put("message", "Fixture error")
                    } else {
                        message(8, if (returnOtherSource) 99 else 42).forEach { (key, value) -> put(key, value) }
                    }
                }
                "getMessageProperties" -> {
                    put("@type", "messageProperties")
                    put("can_be_copied", canBeCopied)
                    put("can_be_saved", canBeSaved)
                    put("can_be_forwarded", true)
                    put("can_be_replied", canReply)
                    put("can_be_edited", canEdit)
                    put("can_be_deleted_only_for_self", true)
                    put("can_be_deleted_for_all_users", canDeleteEveryone)
                    put("has_protected_content_by_other_user", messageProtectedBySender)
                }
                "getMessageAvailableReactions" -> {
                    put("@type", "availableReactions")
                    put("top_reactions", buildJsonArray {
                        for (data in listOf(ordinary, custom, paid)) add(buildJsonObject {
                            put("@type", "availableReaction"); put("type", Json.parseToJsonElement(data))
                        })
                    })
                }
                "forwardMessages" -> {
                    mutations.trySend(json)
                    put("@type", "messages"); put("messages", Json.parseToJsonElement(forwardReply))
                }
                else -> {
                    if (kind in listOf("deleteMessages", "addMessageReaction", "removeMessageReaction", "editMessageText", "sendMessage")) {
                        mutations.trySend(json)
                    }
                    put("@type", "ok")
                }
            }
        }
        events.trySend(answer.toString())
        if (kind == "getOption") auth("authorizationStateReady")
        if (kind == "close") { auth("authorizationStateClosed"); events.close() }
    }

    override suspend fun receive(timeout: Duration) =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) = Unit
}
