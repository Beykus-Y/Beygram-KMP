package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.interactions.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun participantType(emoji: String): JsonObject = buildJsonObject {
    put("@type", if (emoji == "paid") "reactionTypePaid" else if (emoji.startsWith("custom:")) "reactionTypeCustomEmoji" else "reactionTypeEmoji")
    if (emoji.startsWith("custom:")) put("custom_emoji_id", emoji.substringAfter(':').toLong())
    else if (emoji != "paid") put("emoji", emoji)
}
internal fun reactionTarget(chat: Long, message: Long, canList: Boolean = true,
    filters: List<String> = listOf("👍", "custom:555", "paid")): JsonObject =
    JsonObject(tdMessageBase(message, chat, tdTextContent("Reaction fixture")) + ("interaction_info" to buildJsonObject {
        put("@type", "messageInteractionInfo")
        put("reactions", buildJsonObject {
            put("@type", "messageReactions")
            put("can_get_added_reactions", canList)
            put("reactions", buildJsonArray {
                for (emoji in filters) add(buildJsonObject {
                    put("@type", "messageReaction"); put("type", participantType(emoji)); put("total_count", 3)
                })
            })
        })
    }))
internal fun addedParticipant(id: Long, reaction: String = "👍", chat: Boolean = false): JsonObject = buildJsonObject {
    put("@type", "addedReaction"); put("type", participantType(reaction)); put("date", 1_700_000_000)
    put("sender_id", buildJsonObject {
        put("@type", if (chat) "messageSenderChat" else "messageSenderUser")
        put(if (chat) "chat_id" else "user_id", id)
    })
}
internal fun EngineTdFixture.installReactionParticipants() {
    chatIds += 42L
    chatTitles[42] = "Participants chat"
    chatTitles[44] = "Fixture channel"
    contactUsers[501] = Triple("Fixture Alice", "", "")
    contactUsers[502] = Triple("Fixture Bob", "", "")
    chatHistories[42] = mutableListOf(reactionTarget(42, 20))
    reactionParticipantPages.value = mapOf(
        EngineTdFixture.ReactionPageKey(42, 20, "👍", "") to EngineTdFixture.ReactionFixturePage(
            listOf(addedParticipant(501), addedParticipant(501), addedParticipant(502, "paid"), addedParticipant(502, "custom:555")), "next"),
        EngineTdFixture.ReactionPageKey(42, 20, "👍", "next") to EngineTdFixture.ReactionFixturePage(
            listOf(addedParticipant(501), addedParticipant(502)), "next"),
        EngineTdFixture.ReactionPageKey(42, 20, "", "") to EngineTdFixture.ReactionFixturePage(
            listOf(addedParticipant(44, "custom:555", chat = true), addedParticipant(502, "paid"))),
    )
}

class ReactionParticipantsNativeTest {
    @Test fun exactReadOnlyPagesRejectPaidWrongFiltersAndPrivacyBeforeNativeList() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { installReactionParticipants() }
            val gateway = TdGateway("fixture-reaction-participants", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val owner = gateway.reactionParticipantsOwner.first { it != null }
                val probe = gateway.reactionParticipantsProbe.value
                val session = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                val version = session.version.value
                val first = assertNotNull(session.page(ParticipantReaction.Emoji("👍"), "", version))
                assertEquals(listOf("Fixture Alice"), first.rows.map { it.name })
                assertEquals("next", first.nextOffset)
                val second = assertNotNull(session.page(ParticipantReaction.Emoji("👍"), first.nextOffset, version))
                assertEquals(listOf("Fixture Alice", "Fixture Bob"), second.rows.map { it.name })
                assertEquals("", second.nextOffset)
                val all = assertNotNull(session.page(null, "", version))
                assertEquals(listOf("Fixture channel"), all.rows.map { it.name })
                assertEquals(ParticipantReaction.Custom(555), all.rows.single().reaction)
                val req = native.requestsOf("getMessageAddedReactions")
                assertEquals(3, req.size)
                assertEquals(listOf("", "next", ""), req.map { it["offset"]?.jsonPrimitive?.content.orEmpty() })
                assertTrue(req.all { it["chat_id"]!!.jsonPrimitive.long == 42L &&
                    it["message_id"]!!.jsonPrimitive.long == 20L && it["limit"]!!.jsonPrimitive.int == 40 })
                session.close()
                assertFalse(session.isCurrent(version))

                native.chatHistories[42] = mutableListOf(reactionTarget(42, 20, canList = false))
                val denied = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                val deniedVersion = denied.version.value
                assertFailsWith<ReactionParticipantsChanged> { denied.page(null, "", deniedVersion) }
                assertFalse(denied.isCurrent(deniedVersion))
                denied.close()
                native.chatHistories[42] = mutableListOf(JsonObject(reactionTarget(42, 20) + ("auto_delete_in" to JsonPrimitive(1.0))))
                val timed = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                assertTrue(runCatching { timed.page(null, "", timed.version.value) }.getOrNull() == null)
                timed.close()
                assertNull(gateway.openReactionParticipants(42, 20, probe))
                native.chatHistories[42] = mutableListOf(reactionTarget(42, 21))
                native.chatProtected += 42L
                val protected = assertNotNull(gateway.openReactionParticipants(42, 21, probe))
                assertTrue(runCatching { protected.page(null, "", protected.version.value) }.getOrNull() == null)
                protected.close()
                native.chatSecret += 45L
                native.chatHistories[45] = mutableListOf(reactionTarget(45, 20))
                val secret = assertNotNull(gateway.openReactionParticipants(45, 20, probe))
                assertTrue(runCatching { secret.page(null, "", secret.version.value) }.getOrNull() == null)
                secret.close()
                assertEquals(3, native.requestsOf("getMessageAddedReactions").size)
                assertEquals(owner, gateway.reactionParticipantsOwner.value)
                for (rpc in listOf("addMessageReaction", "removeMessageReaction", "addPaidMessageReaction", "viewMessages",
                    "downloadFile", "openMessageContent", "sendMessage", "setChatDraftMessage"))
                    assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected reaction read RPC $rpc")
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun dependentSenderPrivacyMissingAndFreshDenialAreExactAndFailClosed() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { installReactionParticipants() }
            val gateway = TdGateway("fixture-reaction-sender-dependencies", native, GhostModeController())
            var failure: Throwable? = null
            var stage = "login"
            fun checkpoint(value: String) { stage = value; println("REACTION_DEPENDENCY_STEP $value") }
            suspend fun <T> await(label: String, block: suspend () -> T): T {
                checkpoint(label)
                return withTimeout(5_000) { block() }
            }
            try {
                loginEngineGatewayToReady(gateway)
                await("initial-owner") { gateway.reactionParticipantsOwner.first { it != null } }
                val probe = gateway.reactionParticipantsProbe.value
                suspend fun open() = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                fun pages(first: List<JsonObject>, second: List<JsonObject> = emptyList()) {
                    native.reactionParticipantPages.value = mapOf(
                        EngineTdFixture.ReactionPageKey(42, 20, "", "") to
                            EngineTdFixture.ReactionFixturePage(first, if (second.isEmpty()) "" else "next"),
                        EngineTdFixture.ReactionPageKey(42, 20, "", "next") to
                            EngineTdFixture.ReactionFixturePage(second))
                }
                checkpoint("first-page-and-missing-senders")
                val sender44 = addedParticipant(44, chat = true)
                pages(listOf(sender44, addedParticipant(501), addedParticipant(999), addedParticipant(49, chat = true)),
                    listOf(sender44, addedParticipant(502)))
                native.failGetChatIds += 49L
                val first = open()
                val initial = first.version.value
                assertEquals(listOf("Fixture channel", "Fixture Alice", "Недоступный участник", "Недоступный участник"),
                    assertNotNull(first.page(null, "", initial)).rows.map { it.name })
                assertTrue(first.isCurrent(initial))
                // No update: exact shared fresh denial on a repeated sender must
                // invalidate the previous page, not append a duplicate placeholder.
                checkpoint("fresh-repeated-chat-denial")
                native.chatProtected += 44L
                assertFailsWith<ReactionParticipantsChanged> { first.page(null, "next", initial) }
                assertFalse(first.isCurrent(initial))
                assertFalse(first.isCurrent(first.version.value))
                first.close()

                // The native API may now return stale positive metadata. An
                // already recorded chat denial must prevent the title RPC itself.
                checkpoint("cross-session-stale-chat")
                native.chatProtected -= 44L
                val stale = open()
                val previous = native.requestsOf("getChat").count { it["chat_id"]?.jsonPrimitive?.long == 44L }
                assertEquals("Недоступный участник", assertNotNull(stale.page(null, "", stale.version.value)).rows.first().name)
                assertEquals(previous, native.requestsOf("getChat").count { it["chat_id"]?.jsonPrimitive?.long == 44L })
                stale.close()

                checkpoint("ttl-sender")
                native.chatTitles[45] = "TTL sender"
                pages(listOf(addedParticipant(45, chat = true)))
                val ttl = open()
                val ttlVersion = ttl.version.value
                assertEquals("TTL sender", assertNotNull(ttl.page(null, "", ttlVersion)).rows.single().name)
                checkpoint("unrelated-ttl")
                native.emitChatAutoDelete(46, 60)
                native.emitConnectionState("connectionStateConnecting")
                await("unrelated-ttl-connection") { gateway.connectionState.first { it == TdConnectionStatus.Connecting } }
                assertTrue(ttl.isCurrent(ttlVersion))
                checkpoint("dependent-ttl")
                native.emitChatAutoDelete(45, 60)
                await("dependent-ttl-retired") { ttl.version.first { it != ttlVersion } }
                assertFalse(ttl.isCurrent(ttl.version.value))
                ttl.close()

                native.emitConnectionState("connectionStateReady")
                await("ready-after-ttl") { gateway.connectionState.first { it == TdConnectionStatus.Ready } }
                // A privacy event received before an otherwise stale GetChat.
                checkpoint("preexisting-chat-denial")
                native.chatTitles[47] = "Must not surface"
                native.emitChatHasProtectedContent(47, true)
                native.emitConnectionState("connectionStateConnecting")
                await("preexisting-chat-receipt") { gateway.connectionState.first { it == TdConnectionStatus.Connecting } }
                native.chatProtected -= 47L
                pages(listOf(addedParticipant(47, chat = true)))
                val preDenied = open()
                val preCalls = native.requestsOf("getChat").size
                assertEquals("Недоступный участник", assertNotNull(preDenied.page(null, "", preDenied.version.value)).rows.single().name)
                assertTrue(native.requestsOf("getChat").drop(preCalls).none { it["chat_id"]?.jsonPrimitive?.long == 47L })
                preDenied.close()

                checkpoint("fresh-user-404")
                pages(listOf(addedParticipant(501)), listOf(addedParticipant(501), addedParticipant(502)))
                val user = open()
                val userVersion = user.version.value
                assertEquals("Fixture Alice", assertNotNull(user.page(null, "", userVersion)).rows.single().name)
                native.contactUsers.remove(501)
                assertFailsWith<ReactionParticipantsChanged> { user.page(null, "next", userVersion) }
                assertFalse(user.isCurrent(user.version.value))
                user.close()

                // Both the fresh 404 from an earlier session and the first
                // unseen 404 stay denied even if the native cache later lies.
                checkpoint("cross-session-stale-users")
                native.contactUsers[501] = Triple("Stale Alice", "", "")
                native.contactUsers[999] = Triple("Stale missing", "", "")
                pages(listOf(addedParticipant(501), addedParticipant(999), addedParticipant(502)))
                val crossSession = open()
                val crossBefore = native.requestsOf("getUser").size
                assertEquals(listOf("Недоступный участник", "Недоступный участник", "Fixture Bob"),
                    assertNotNull(crossSession.page(null, "", crossSession.version.value)).rows.map { it.name })
                assertEquals(listOf(502L), native.requestsOf("getUser").drop(crossBefore).map { it["user_id"]!!.jsonPrimitive.long })
                crossSession.close()

                checkpoint("unrelated-user-update")
                pages(listOf(addedParticipant(502)))
                val userUpdate = open()
                val userUpdateVersion = userUpdate.version.value
                assertEquals("Fixture Bob", assertNotNull(userUpdate.page(null, "", userUpdateVersion)).rows.single().name)
                val unrelatedRevision = gateway.reactionPresentationRevision.value
                native.emitReactionUserDenied(504L, "Other user")
                await("unrelated-user-receipt") { gateway.reactionPresentationRevision.first { it != unrelatedRevision } }
                assertTrue(userUpdate.isCurrent(userUpdateVersion))
                native.emitReactionUserDenied(502L, "Fixture Bob")
                await("dependent-user-retired") { userUpdate.version.first { it != userUpdateVersion } }
                assertFalse(userUpdate.isCurrent(userUpdate.version.value))
                userUpdate.close()
                checkpoint("preexisting-user-denial")
                native.contactUsers[504] = Triple("Stale pre-denied", "", "")
                pages(listOf(addedParticipant(502), addedParticipant(504)))
                val afterUpdate = open()
                val afterBefore = native.requestsOf("getUser").size
                assertEquals(listOf("Недоступный участник", "Недоступный участник"),
                    assertNotNull(afterUpdate.page(null, "", afterUpdate.version.value)).rows.map { it.name })
                assertEquals(afterBefore, native.requestsOf("getUser").size)
                afterUpdate.close()
                checkpoint("account-change")
                native.selfUserId = 100L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                await("account-hold") { gateway.reactionParticipantsOwner.first { it == null } }
                await("account-held-getme") { while (native.deferredGetMe == null) delay(10) }
                native.answerDeferredGetMe()
                await("new-account-owner") { gateway.reactionParticipantsOwner.first { it == 100L } }
                checkpoint("new-account-fresh-user")
                pages(listOf(addedParticipant(501)))
                val otherOwner = assertNotNull(gateway.openReactionParticipants(42, 20, gateway.reactionParticipantsProbe.value))
                assertEquals("Stale Alice", assertNotNull(otherOwner.page(null, "", otherOwner.version.value)).rows.single().name)
                otherOwner.close()
            } catch (error: Throwable) {
                val diagnostic = IllegalStateException("Reaction dependency failed at $stage", error)
                failure = diagnostic
                throw diagnostic
            } finally {
                // A failed assertion/timeout must not be hidden by cancelled
                // native teardown. Keep the original result, still close the
                // real wrapper and fixture, and report any cleanup failure.
                try {
                    withContext(NonCancellable) {
                        withTimeout(5_000) { gateway.shutdown() }
                    }
                } catch (cleanup: Throwable) {
                    if (failure != null) failure?.addSuppressed(cleanup) else throw cleanup
                } finally { native.finish() }
            }
        } }
    }

    @Test fun exactSummaryReceiptRejectsHeldPositiveAndRemovedFilterBeforeNativeList() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { installReactionParticipants() }
            val gateway = TdGateway("fixture-reaction-summary", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val owner = gateway.reactionParticipantsOwner.first { it != null }
                val probe = gateway.reactionParticipantsProbe.value
                val initialStamp = gateway.reactionProjectionStamp(42, 20, owner, probe)
                val session = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                val version = session.version.value
                native.deferNextGetMessage = true
                val pending = async { runCatching { session.page(ParticipantReaction.Emoji("👍"), "", version) } }
                withTimeout(4_000) { while (native.deferredGetMessage == null) delay(10) }
                val lost = reactionTarget(42, 20, filters = listOf("custom:555"))
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateMessageInteractionInfo")
                    put("chat_id", 42L); put("message_id", 20L); put("interaction_info", lost.getValue("interaction_info"))
                })
                session.version.first { it != version }
                val currentStamp = assertNotNull(gateway.reactionProjectionStamp(42, 20, owner, probe))
                assertNotEquals(initialStamp, currentStamp)
                assertEquals(setOf(ParticipantReaction.Custom(555)), currentStamp.filters)
                native.answerDeferredGetMessage()
                assertTrue(pending.await().isFailure)
                assertTrue(native.requestsOf("getMessageAddedReactions").isEmpty())
                session.close()

                // Native GetMessage still returns the old full summary; the
                // recorded loss disallows the removed filter before list RPC.
                val removed = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                assertNull(removed.page(ParticipantReaction.Emoji("👍"), "", removed.version.value))
                removed.close()
                assertTrue(native.requestsOf("getMessageAddedReactions").isEmpty())
                native.reactionParticipantPages.value = mapOf(EngineTdFixture.ReactionPageKey(42, 20, "", "") to
                    EngineTdFixture.ReactionFixturePage(listOf(addedParticipant(501), addedParticipant(44, "custom:555", chat = true))))
                val remaining = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                assertEquals(listOf("Fixture channel"), assertNotNull(remaining.page(null, "", remaining.version.value)).rows.map { it.name })
                assertTrue(native.requestsOf("getUser").none { it["user_id"]?.jsonPrimitive?.long == 501L })
                remaining.close()

                // No update packet arrives: the final exact GetMessage loses
                // capability while a sender resolution was in flight.
                val finalLoss = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                native.deferredGetChatIds += 44L
                val finalPending = async { runCatching { finalLoss.page(null, "", finalLoss.version.value) } }
                withTimeout(4_000) { while (native.deferredGetChats[44L] == null) delay(10) }
                native.chatHistories[42] = mutableListOf(reactionTarget(42, 20, canList = false))
                native.answerDeferredGetChat(44)
                assertTrue(finalPending.await().isFailure)
                assertFalse(finalLoss.isCurrent(finalLoss.version.value))
                assertEquals(emptySet(), gateway.reactionProjectionStamp(42, 20, owner, probe)?.filters)
                finalLoss.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldDependentSenderResponseCannotPublishAfterPrivacyUpdate() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { installReactionParticipants() }
            val gateway = TdGateway("fixture-reaction-held-sender", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.reactionParticipantsOwner.first { it != null }
                val session = assertNotNull(gateway.openReactionParticipants(42, 20, gateway.reactionParticipantsProbe.value))
                val version = session.version.value
                native.deferredGetChatIds += 44L
                val delayed = async { runCatching { session.page(null, "", version) } }
                withTimeout(4_000) { while (native.deferredGetChats[44L] == null) delay(10) }
                native.emitChatHasProtectedContent(44, true)
                session.version.first { it != version }
                native.chatProtected -= 44L // deliberately stale positive native response
                native.answerDeferredGetChat(44)
                assertTrue(delayed.await().isFailure)
                assertFalse(session.isCurrent(session.version.value))
                session.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldParticipantsResponseCannotResolveNamesAfterOwnerProbeOrPrivacyRetiresReceipt() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { installReactionParticipants() }
            val gateway = TdGateway("fixture-reaction-participants-retire", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.reactionParticipantsOwner.first { it != null }
                val probe = gateway.reactionParticipantsProbe.value
                val session = assertNotNull(gateway.openReactionParticipants(42, 20, probe))
                val version = session.version.value
                assertNotNull(session.page(ParticipantReaction.Emoji("👍"), "", version))
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatHasProtectedContent"); put("chat_id", 43L); put("has_protected_content", true)
                })
                native.emitConnectionState("connectionStateConnecting")
                gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                assertTrue(session.isCurrent(version))
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateMessageEphemeralContent"); put("chat_id", 42L); put("message_id", 20L)
                })
                session.version.first { it != version }
                assertFalse(session.isCurrent(version))
                session.close()
                native.emitConnectionState("connectionStateReady")
                gateway.connectionState.first { it == TdConnectionStatus.Ready }
                // Use a separate ordinary target for the delayed receipt.
                native.chatHistories[42] = mutableListOf(reactionTarget(42, 21))
                native.reactionParticipantPages.value = mapOf(EngineTdFixture.ReactionPageKey(42, 21, "", "") to
                    EngineTdFixture.ReactionFixturePage(listOf(addedParticipant(502))))
                val pending = assertNotNull(gateway.openReactionParticipants(42, 21, probe))
                native.deferNextReactionParticipants = true
                val beforeUsers = native.requestsOf("getUser").size
                val delayed = async { runCatching { pending.page(null, "", pending.version.value) } }
                withTimeout(4_000) { while (native.deferredReactionParticipants == null) delay(10) }
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                withTimeout(4_000) { while (native.deferredGetMe == null || pending.isCurrent(pending.version.value)) delay(10) }
                native.answerDeferredReactionParticipants()
                assertTrue(delayed.await().isFailure)
                native.answerDeferredGetMe()
                gateway.reactionParticipantsOwner.first { it != null }
                assertEquals(beforeUsers, native.requestsOf("getUser").size)
                assertNull(gateway.openReactionParticipants(42, 21, probe))
                pending.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
