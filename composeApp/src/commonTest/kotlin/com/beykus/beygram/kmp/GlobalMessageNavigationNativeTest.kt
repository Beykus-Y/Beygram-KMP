package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.search.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class GlobalMessageNavigationNativeTest {
    @Test fun publishedSelectionRetiresAcrossQueryChangesAndUnknownChat() {
        val session = GlobalSearchSessionState("needle")
        val chat = GlobalSearchChatItem(42, "Native target")
        val hit = GlobalSearchMessageHit(42, 20, "needle")
        session.messageChats = mapOf(42L to chat)
        session.messageHits = listOf(hit, GlobalSearchMessageHit(43, 20, "unverified"))
        session.publishedMessageVersion = session.messageRequestVersion
        val selection = assertNotNull(session.selectMessage(42, 20))
        assertTrue(session.isCurrent(selection))
        assertNull(session.selectMessage(43, 20))
        assertNull(session.selectMessage(42, 0))
        session.invalidateMessageRows()
        session.query = "other"
        session.invalidateMessageRows()
        session.query = "needle"
        assertFalse(session.isCurrent(selection))
        session.messageChats = mapOf(42L to chat)
        session.messageHits = listOf(hit)
        assertNull(session.selectMessage(42, 20), "unpublished stale page cannot authorize navigation")
        session.publishedMessageVersion = session.messageRequestVersion
        assertNotNull(session.selectMessage(42, 20))
        assertFalse(session.isCurrent(selection))
        val oldPublication = session.messagePublication
        val oldSelection = assertNotNull(session.selectMessage(42, 20, oldPublication))
        val updated = hit.copy(text = "new same-query payload")
        session.publishMessages(GlobalMessageSearchPage(listOf(updated), mapOf(42L to chat.copy(title = "new metadata")), ""), session.messageRequestVersion)
        assertFalse(session.isCurrent(oldSelection))
        assertNull(session.selectMessage(42, 20, oldPublication), "retained rendered callback cannot resolve replacement page")
        assertEquals(updated, assertNotNull(session.selectMessage(42, 20)).hit)
        val beforePreview = assertNotNull(session.selectMessage(42, 20))
        session.messagePreviewVersion++
        assertFalse(session.isCurrent(beforePreview))
        session.publishMessages(GlobalMessageSearchPage(listOf(updated.copy(text = CONCEALED_MESSAGE_TEXT,
            navigationAllowed = false)), mapOf(42L to chat), ""), session.messageRequestVersion)
        assertNull(session.selectMessage(42, 20), "a safe placeholder never authorizes navigation")
    }

    @Test fun exactGlobalNativeContextDeniesForeignProtectedTimedAndStaleHitsWithoutMediaOrMemory() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Native target"
                val target = tdMessageBase(20, 42, tdTextContent("global needle"))
                chatHistories[42] = mutableListOf(tdMessageBase(19, 42, tdTextContent("neighbor")), target,
                    tdVoiceMessageJson(21, 42), tdMessageBase(22, 43, tdTextContent("foreign")),
                    JsonObject(tdMessageBase(23, 42, tdTextContent("timed")) + ("auto_delete_in" to JsonPrimitive(1.0))))
                musicSearchPages["global needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(target))
                chatProtected += 43L
                chatSecret += 44L
                chatAutoDelete[45L] = 60
                for (id in 43L..45L) chatHistories[id] = mutableListOf(tdMessageBase(20, id, tdTextContent("unavailable")))
            }
            val gateway = TdGateway("fixture-global-message", native,
                GhostModeController(GhostModeConfig(preserveDeletedMessages = true)))
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it != null }
                val probe = gateway.chatSearchOwnerRevision.value
                val result = gateway.searchGlobalMessages("global needle").getOrThrow()
                assertEquals(listOf(42L to 20L), result.messages.map { it.chatId to it.messageId })
                assertEquals("Native target", result.chats.getValue(42).title)
                val route = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                val window = assertNotNull(route.window(20))
                assertEquals(listOf(19L, 20L, 21L), window.page.rows.map { it.id })
                assertTrue(window.page.rows.all { it.media == null })
                assertTrue(route.isWindowCurrent(window))
                assertTrue(route.olderPage(20).rows.all { it.media == null })
                assertNull(assertNotNull(route.refreshRow(21)).media)
                val abandoned = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                assertNotNull(abandoned.window(19))
                abandoned.closeGlobalContext()
                assertTrue(route.isCurrent(), "abandoning another prepared result cannot retire the mounted receipt")
                assertTrue(route.isWindowCurrent(window))
                val history = native.requestsOf("getChatHistory").first()
                assertEquals(42L, history.getValue("chat_id").jsonPrimitive.long)
                assertEquals(20L, history.getValue("from_message_id").jsonPrimitive.long)
                assertEquals(-15, history.getValue("offset").jsonPrimitive.int)
                assertEquals(40, history.getValue("limit").jsonPrimitive.int)
                val beforeDenials = native.requestsOf("getChatHistory").size
                assertNull(route.window(22), "foreign exact GetMessage cannot become the target")
                assertNull(route.window(23), "timer-bearing target is not a global read grant")
                assertNull(route.window(999))
                for (id in 43L..45L) {
                    assertNull(assertNotNull(gateway.openGlobalMessageSearch(id, probe)).window(20))
                }

                assertEquals(beforeDenials, native.requestsOf("getChatHistory").size, "denied metadata/target must not fetch context")

                // Re-read and delete the prepared target. The cached window is
                // invalid, even if a different selected chat missed its UI event.
                val fresh = assertNotNull(route.window(20))
                native.removeHistoryMessage(42, 20)
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateDeleteMessages"); put("chat_id", 42L)
                    put("message_ids", buildJsonArray { add(20L) })
                    put("is_permanent", true); put("from_cache", false)
                })
                native.emitConnectionState("connectionStateConnecting")
                gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                assertFalse(route.isWindowCurrent(fresh))
                // No Ghost retention was created by the global read-only page.
                assertTrue(gateway.history(42).none { it.id == 20L })

                assertTrue(route.privacyRevoked?.value == true)
                val nextRoute = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                native.deferNextContextHistory = true
                val held = async { runCatching { nextRoute.window(19) } }
                withTimeout(4_000) { while (native.deferredContextHistory == null) delay(10) }
                val epoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                withTimeout(4_000) { while (native.deferredGetMe == null || nextRoute.isCurrent()) delay(10) }
                native.answerDeferredContextHistory()
                assertTrue(held.await().isFailure)
                native.answerDeferredGetMe()
                gateway.authEpoch.first { it > epoch }
                gateway.verifiedDocumentOwner.first { it == 101L }
                assertNull(gateway.openGlobalMessageSearch(42, probe))
                assertFalse(nextRoute.isCurrent())
                for (rpc in listOf("viewMessages", "openMessageContent", "downloadFile", "sendMessage", "setChatDraftMessage", "openChat"))
                    assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected global read-only RPC: $rpc")
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
    @Test fun mountedNativePrivacyReceiptIsStickyAndUnrelatedChatDoesNotRetire() = runTest {
        withContext(Dispatchers.Default) { withTimeout(40_000) {
            for (event in listOf("protected", "ttl", "ephemeral", "fresh-chat-denial")) {
                val target = tdMessageBase(20, 42, tdTextContent("revoked target"))
                val native = EngineTdFixture().apply {
                    chatTitles[42] = "Privacy fixture"
                    chatHistories[42] = mutableListOf(target, tdMessageBase(19, 42, tdTextContent("neighbor")))
                    musicSearchPages["needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(target))
                }
                val gateway = TdGateway("fixture-global-revocation-$event", native, GhostModeController())
                try {
                    loginEngineGatewayToReady(gateway)
                    gateway.verifiedDocumentOwner.first { it != null }
                    val probe = gateway.chatSearchOwnerRevision.value
                    val route = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                    val window = assertNotNull(route.window(20))
                    assertTrue(route.isWindowCurrent(window))
                    val revoked = assertNotNull(route.privacyRevoked)
                    native.emitUpdate(buildJsonObject {
                        put("@type", "updateMessageEphemeralContent"); put("chat_id", 43L); put("message_id", 20L)
                    })
                    native.emitConnectionState("connectionStateConnecting")
                    gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                    assertFalse(revoked.value)
                    assertTrue(route.isCurrent())
                    if (event == "fresh-chat-denial") {
                        native.chatProtected += 42L
                        assertTrue(gateway.searchGlobalMessages("needle").getOrThrow().messages.isEmpty())
                        native.chatProtected -= 42L // stale native metadata after the definitive denial
                    } else native.emitUpdate(globalMessagePrivacyEvent(event, 42, 20))
                    revoked.first { it }
                    native.emitConnectionState("connectionStateReady")
                    gateway.connectionState.first { it == TdConnectionStatus.Ready }
                    native.emitConnectionState("connectionStateConnecting")
                    gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                    assertFalse(route.isCurrent())
                    assertFalse(route.isWindowCurrent(window))
                    val before = native.requestsOf("getChatHistory").size
                    assertTrue(runCatching { route.olderPage(19) }.isFailure)
                    assertTrue(runCatching { route.refreshRow(20) }.isFailure)
                    // Deliberately retain stale ordinary native GetChat/GetMessage
                    // fixtures; the authoritative receipt must dominate both.
                    val reopened = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                    assertNull(reopened.window(20))
                    assertEquals(before, native.requestsOf("getChatHistory").size)
                    assertTrue(gateway.searchGlobalMessages("needle").getOrThrow().messages.isEmpty())
                    for (rpc in listOf("viewMessages", "openMessageContent", "downloadFile", "sendMessage", "setChatDraftMessage"))
                        assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected privacy-revoked RPC: $rpc")
                } finally { gateway.shutdown(); native.finish() }
            }
        } }
    }

    @Test fun concealedEditPlaceholderNeverGrantsContextAndHardDenialDominates() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val raw = "fixture hidden url https://old.invalid/secret"
            val old1 = tdMessageBase(20, 42, tdTextContent(raw))
            val old2 = tdMessageBase(21, 42, tdTextContent("other hidden fixture"))
            val ordinary = tdMessageBase(22, 42, tdTextContent("ordinary target"))
            val freshSpoiler = tdMessageBase(23, 42, formattingTextContent(raw,
                listOf(formattingEntity(0, raw.length, "textEntityTypeSpoiler"))))
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Native concealment target"
                chatHistories[42] = mutableListOf(old1, old2, ordinary, freshSpoiler)
                musicSearchPages["hidden" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(old1, old2, freshSpoiler), "next")
            }
            val gateway = TdGateway("fixture-global-placeholder", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it != null }
                val probe = gateway.chatSearchOwnerRevision.value
                val initial = gateway.searchGlobalMessages("hidden").getOrThrow()
                assertFalse(initial.messages.single { it.messageId == 23L }.navigationAllowed)
                native.emitFormattingContent(42, 20, formattingTextContent(raw,
                    listOf(formattingEntity(0, raw.length, "textEntityTypeSpoiler"))))
                native.emitFormattingContent(42, 21, formattingTextContent("other hidden fixture",
                    listOf(formattingEntity(0, "other hidden fixture".length, "textEntityTypeSpoiler"))))
                native.emitConnectionState("connectionStateConnecting")
                gateway.connectionState.first { it == TdConnectionStatus.Connecting }

                // Search deliberately returns stale pre-edit data. The positive
                // concealment and bounded edit-only fact permit only safe labels.
                val concealed = gateway.searchGlobalMessages("hidden").getOrThrow()
                assertEquals(listOf(20L, 21L, 23L), concealed.messages.map { it.messageId })
                assertEquals("next", concealed.nextOffset)
                assertTrue(concealed.messages.all { it.text == CONCEALED_MESSAGE_TEXT &&
                    !it.navigationAllowed && it.senderName.isEmpty() && it.mediaKind == null && it.dateSeconds == 0L })
                val before = native.requestsOf("getChatHistory").size
                for (id in listOf(20L,21L,23L)) {
                    val denied = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                    assertNull(denied.window(id))
                    denied.closeGlobalContext()
                }
                assertEquals(before, native.requestsOf("getChatHistory").size)

                // Nonzero preview stamp must survive exact window object identity.
                val route = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                val window = assertNotNull(route.window(22))
                assertTrue(window.previewVersion > 0L)
                assertTrue(route.isWindowCurrent(window))
                assertTrue(window.page.rows.none { it.body.contains(raw) })
                assertTrue(window.page.rows.all { it.media == null })
                route.closeGlobalContext()

                // Hard denials dominate the earlier edit-only placeholder, even
                // when both the native page and exact positive ledger are stale.
                native.emitUpdate(globalMessagePrivacyEvent("ephemeral", 42, 20))
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateDeleteMessages"); put("chat_id", 42L)
                    put("message_ids", buildJsonArray { add(21L) }); put("is_permanent", true); put("from_cache", false)
                })
                native.emitConnectionState("connectionStateReady")
                gateway.connectionState.first { it == TdConnectionStatus.Ready }
                val after = gateway.searchGlobalMessages("hidden").getOrThrow()
                assertEquals(listOf(23L), after.messages.map { it.messageId })
                assertFalse(after.messages.single().navigationAllowed)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun globalSearchEnrichmentCannotDispatchOrRecordDenialInReplacementProbe() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val one = tdMessageBase(20, 42, tdTextContent("held chat"))
            val senders = (501L..507L).mapIndexed { index, sender ->
                JsonObject(tdMessageBase(30L + index, 42, tdTextContent("sender $sender")) +
                    ("sender_id" to buildJsonObject { put("@type", "messageSenderUser"); put("user_id", sender) }))
            }
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Native search target"
                chatHistories[42] = mutableListOf(one)
                musicSearchPages["held-chat" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(one))
                musicSearchPages["held-sender" to ""] = EngineTdFixture.MusicSearchFixturePage(senders)
                (501L..507L).forEach { contactUsers[it] = Triple("Sender $it", "", "") }
            }
            val gateway = TdGateway("fixture-global-search-receipt", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val owner = gateway.verifiedDocumentOwner.first { it != null }
                val epoch = gateway.authEpoch.value
                suspend fun reprobeSameOwner() {
                    val probe = gateway.chatSearchOwnerRevision.value
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    withTimeout(4_000) {
                        while (native.deferredGetMe == null || gateway.chatSearchIdentityVerified.value) delay(10)
                    }
                    native.answerDeferredGetMe()
                    gateway.verifiedDocumentOwner.first { it == owner }
                    assertTrue(gateway.chatSearchOwnerRevision.value > probe)
                    assertEquals(epoch, gateway.authEpoch.value)
                }

                native.deferredGetChatIds += 42L
                val heldChat = async { gateway.searchGlobalMessages("held-chat") }
                native.awaitDeferredGetChat(42)
                reprobeSameOwner()
                val afterChatHold = native.requestsOf("getUser").size
                // The old response must not rebind its definitive denial to the
                // newly verified same-client/same-owner probe.
                native.answerDeferredGetChat(42, JsonObject(native.chatJson(42) +
                    ("has_protected_content" to JsonPrimitive(true))))
                assertTrue(heldChat.await().isFailure)
                assertEquals(afterChatHold, native.requestsOf("getUser").size)
                assertEquals(listOf(20L), gateway.searchGlobalMessages("held-chat").getOrThrow().messages.map { it.messageId })

                native.deferGlobalSearchUserId = 501L
                val heldSender = async { gateway.searchGlobalMessages("held-sender") }
                withTimeout(4_000) { while (native.deferredGlobalSearchUser == null) delay(10) }
                reprobeSameOwner()
                native.answerDeferredGlobalSearchUser()
                assertTrue(heldSender.await().isFailure)
                // Sender 507 is in the next bounded enrichment batch; no old
                // request may reach the replacement probe after release.
                assertTrue(native.requestsOf("getUser").none { it["user_id"]?.jsonPrimitive?.long == 507L })
                val fresh = gateway.searchGlobalMessages("held-sender").getOrThrow()
                assertEquals(senders.size, fresh.messages.size)
                assertTrue(native.requestsOf("getUser").any { it["user_id"]?.jsonPrimitive?.long == 507L })
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

}

internal fun globalMessagePrivacyEvent(event: String, chat: Long, message: Long): JsonObject = buildJsonObject {
    when (event) {
        "protected" -> { put("@type", "updateChatHasProtectedContent"); put("chat_id", chat); put("has_protected_content", true) }
        "ttl" -> { put("@type", "updateChatMessageAutoDeleteTime"); put("chat_id", chat); put("message_auto_delete_time", 60) }
        "ephemeral" -> { put("@type", "updateMessageEphemeralContent"); put("chat_id", chat); put("message_id", message) }
        else -> error("Unknown fixture event")
    }
}
