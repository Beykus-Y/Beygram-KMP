package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.pinned.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun pinFixtureRow(id: Long, chat: Long, text: String, pinned: Boolean = true): JsonObject =
    JsonObject(tdMessageBase(id, chat, tdTextContent(text)) + ("is_pinned" to JsonPrimitive(pinned)))

class TdPinnedMessagesTest {
    @Test fun pinnedFilterPagesAndSearchLoadOnlyExplicitBoundedContext() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val target = pinFixtureRow(20, 42, "Pinned target")
            val older = pinFixtureRow(10, 42, "Older pin")
            val ordinary = pinFixtureRow(19, 42, "Nearby ordinary", false)
            val foreign = pinFixtureRow(21, 43, "Foreign chat")
            val blocked = JsonObject(pinFixtureRow(22, 42, "Restricted row") + ("can_be_saved" to JsonPrimitive(false)))
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(older, ordinary, target, blocked)
                pinnedFixturePages.value = mapOf(Triple(42L, "", 0L) to EngineTdFixture.PinnedFixturePage(listOf(target, target, foreign, ordinary, blocked), 20),
                    Triple(42L, "", 20L) to EngineTdFixture.PinnedFixturePage(listOf(older), 20),
                    Triple(42L, "target", 0L) to EngineTdFixture.PinnedFixturePage(listOf(target), 0))
                pinnedContextPages.value = mapOf((42L to 20L) to listOf(ordinary, foreign, blocked, target))
            }
            val gateway = TdGateway("fixture-pins-page", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val first = assertNotNull(session.page())
                    assertEquals(listOf(20L), first.rows.map { it.id })
                    assertEquals(20L, first.nextId)
                    val request = native.requestsOf("searchChatMessages").single()
                    assertEquals(42L, request.getValue("chat_id").jsonPrimitive.long)
                    assertEquals("searchMessagesFilterPinned", request.getValue("filter").jsonObject.getValue("@type").jsonPrimitive.content)
                    assertEquals(50, request.getValue("limit").jsonPrimitive.int)
                    assertEquals("", request["query"]?.jsonPrimitive?.content.orEmpty())
                    val page = assertNotNull(session.page(first.nextId))
                    assertEquals(listOf(10L), page.rows.map { it.id }); assertEquals(0L, page.nextId)
                    assertEquals(20L, native.requestsOf("searchChatMessages")[1].getValue("from_message_id").jsonPrimitive.long)
                    assertEquals(listOf(20L), assertNotNull(session.page(query = "target")).rows.map { it.id })
                    assertEquals("target", native.requestsOf("searchChatMessages").last().getValue("query").jsonPrimitive.content)
                    assertTrue(native.requestsOf("getChatHistory").isEmpty(), "Preview/list never request history")
                    val context = assertNotNull(session.context(20))
                    assertEquals(20L, context.targetId)
                    assertEquals(listOf(19L, 20L), context.rows.map { it.id })
                    val history = native.requestsOf("getChatHistory").single()
                    assertEquals(20L, history.getValue("from_message_id").jsonPrimitive.long)
                    assertEquals(-15, history.getValue("offset").jsonPrimitive.int)
                    assertEquals(40, history.getValue("limit").jsonPrimitive.int)
                    assertTrue(native.requestsOf("openChat").isEmpty())
                    assertTrue(native.requestsOf("viewMessages").isEmpty())
                    assertTrue(native.requestsOf("downloadFile").isEmpty())
                    assertTrue(native.requestsOf("sendMessage").isEmpty())
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun explicitPinAndUnpinRequireCurrentNativePropertiesAndExpectedState() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply { chatHistories[42] = mutableListOf(pinFixtureRow(20, 42, "Pin me", false)) }
            val gateway = TdGateway("fixture-pins-mutation", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    assertNull(session.inspect(20)); assertTrue(native.requestsOf("pinChatMessage").isEmpty())
                    native.pinPermissions.value = setOf(42L to 20L)
                    val checked = assertNotNull(session.inspect(20)); assertFalse(checked.row.pinned)
                    assertTrue(native.requestsOf("pinChatMessage").isEmpty(), "Permission check is not an explicit confirmation")
                    native.pinPermissions.value = emptySet()
                    assertFails { session.setPinned(checked) }
                    assertTrue(native.requestsOf("pinChatMessage").isEmpty())
                    native.pinPermissions.value = setOf(42L to 20L)
                    val accepted = assertNotNull(session.inspect(20))
                    session.setPinned(accepted)
                    val request = native.requestsOf("pinChatMessage").single()
                    assertEquals(42L, request.getValue("chat_id").jsonPrimitive.long)
                    assertEquals(20L, request.getValue("message_id").jsonPrimitive.long)
                    assertTrue(request.getValue("disable_notification").jsonPrimitive.boolean)
                    assertFalse(request["only_for_self"]?.jsonPrimitive?.boolean ?: false)
                    session.revision.first { it > accepted.revision && it % 2L == 0L }
                    // Wait for the authoritative fixture's own update barrier if Ok came first.
                    native.emitConnectionState("connectionStateReady")
                    gateway.connectionState.first { it == TdConnectionStatus.Ready }
                    session.revision.first { it % 2L == 0L }
                    assertEquals(listOf(20L), assertNotNull(session.page()).rows.map { it.id })
                    assertFails { session.setPinned(accepted) }
                    assertEquals(1, native.requestsOf("pinChatMessage").size)
                    val unpin = assertNotNull(session.inspect(20)); assertTrue(unpin.row.pinned)
                    session.setPinned(unpin)
                    assertEquals(20L, native.requestsOf("unpinChatMessage").single().getValue("message_id").jsonPrimitive.long)
                    session.revision.first { it > unpin.revision && it % 2L == 0L }
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun protectedSecretAutoDeleteAndOldOwnerNeverDispatchOrExposePins() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatProtected += 43; chatSecret += 44; chatAutoDelete[45] = 60
                (42L..45L).forEach { chatHistories[it] = mutableListOf(pinFixtureRow(20, it, "Fixture")) }
                pinPermissions.value = setOf(42L to 20L)
            }
            val gateway = TdGateway("fixture-pins-owner", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                for (id in 43L..45L) {
                    val session = open(gateway, id)
                    try { assertNull(session.page()); assertNull(session.inspect(20)); assertNull(session.context(20)) }
                    finally { session.close() }
                }
                assertTrue(native.requestsOf("searchChatMessages").isEmpty())
                assertTrue(native.requestsOf("getMessageProperties").isEmpty())
                assertTrue(native.requestsOf("getChatHistory").isEmpty())
                val session = open(gateway)
                try {
                    val checked = assertNotNull(session.inspect(20))
                    native.deferNextPinProperties = true
                    val delayed = async { runCatching { session.setPinned(checked) } }
                    while (native.deferredPinProperties == null) delay(10)
                    native.selfUserId = 101
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    gateway.pinnedOwner.first { it == null }
                    assertFalse(session.isCurrent())
                    native.answerDeferredPinProperties()
                    assertTrue(delayed.await().isFailure)
                    assertTrue(native.requestsOf("unpinChatMessage").isEmpty())
                    while (native.deferredGetMe == null) delay(10)
                    native.answerDeferredGetMe()
                    gateway.pinnedOwner.first { it == 101L }
                    assertFalse(session.isCurrent())
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun nativeUnpinDuringExplicitContextDropsLateHistory() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                val row = pinFixtureRow(20, 42, "Pinned")
                chatHistories[42] = mutableListOf(row)
                // A server/search cache may still repeat the old pinned row after update.
                pinnedFixturePages.value = mapOf(Triple(42L, "", 0L) to EngineTdFixture.PinnedFixturePage(listOf(row), 0L))
            }
            val gateway = TdGateway("fixture-pins-late-context", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val version = session.revision.value
                    native.deferNextPinnedContext = true
                    val pending = async { runCatching { session.context(20) } }
                    while (native.deferredPinnedContext == null) delay(10)
                    native.emitPinned(42, 20, false)
                    session.revision.first { it > version && it % 2L == 0L }
                    native.answerDeferredPinnedContext()
                    assertIs<PinnedViewChanged>(pending.await().exceptionOrNull())
                    assertTrue(assertNotNull(session.page()).rows.isEmpty())
                    val unpinnedVersion = session.revision.value
                    native.emitPinned(42, 20, true)
                    session.revision.first { it > unpinnedVersion && it % 2L == 0L }
                    assertEquals(listOf(20L), assertNotNull(session.page()).rows.map { it.id })
                    val beforeEphemeral = session.revision.value
                    // Model an authoritative ephemeral-content invalidation while the
                    // search and GetMessage fixtures still repeat the older safe row.
                    native.emitUpdate(buildJsonObject { put("@type", "updateMessageEphemeralContent"); put("chat_id", 42L); put("message_id", 20L) })
                    session.revision.first { it > beforeEphemeral && it % 2L == 0L }
                    assertTrue(assertNotNull(session.page()).rows.isEmpty())
                    assertNull(session.inspect(20)); assertNull(session.context(20))
                    assertEquals(1, native.requestsOf("getChatHistory").size)
                    assertTrue(native.requestsOf("viewMessages").isEmpty())
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun unseenUnpinEphemeralAndContentEditFactsSurviveViewCloseAndReopen() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                val rows = listOf(pinFixtureRow(20, 42, "Stale unpin"), pinFixtureRow(21, 42, "Stale ephemeral"),
                    pinFixtureRow(22, 42, "Stale edited content"), pinFixtureRow(23, 42, "Unchanged pin"))
                chatHistories[42] = rows.toMutableList()
                pinnedFixturePages.value = mapOf(Triple(42L, "", 0L) to EngineTdFixture.PinnedFixturePage(rows, 0))
                pinPermissions.value = rows.map { 42L to it.getValue("id").jsonPrimitive.long }.toSet()
            }
            val gateway = TdGateway("fixture-pins-reopen", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val first = open(gateway)
                assertEquals(listOf(23L, 22L, 21L, 20L), assertNotNull(first.page()).rows.map { it.id })
                first.close()
                // No live view, and deliberately DO NOT update native query/GetMessage fixtures:
                // they are old cache rows that cannot outrank newer authoritative receipts.
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageIsPinned"); put("chat_id", 42L); put("message_id", 20L); put("is_pinned", false) })
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageEphemeralContent"); put("chat_id", 42L); put("message_id", 21L) })
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageContent"); put("chat_id", 42L); put("message_id", 22L); put("new_content", tdTextContent("Changed fixture")) })
                native.emitConnectionState("connectionStateReady")
                gateway.connectionState.first { it == TdConnectionStatus.Ready }
                val reopened = open(gateway)
                try {
                    assertEquals(listOf(23L), assertNotNull(reopened.page()).rows.map { it.id })
                    for (id in 20L..22L) {
                        assertNull(reopened.context(id))
                        assertNull(reopened.inspect(id))
                    }
                    assertTrue(native.requestsOf("getChatHistory").isEmpty())
                    assertTrue(native.requestsOf("getMessageProperties").isEmpty())
                    assertTrue(native.requestsOf("viewMessages").isEmpty())
                    assertTrue(native.requestsOf("pinChatMessage").isEmpty())
                    assertTrue(native.requestsOf("unpinChatMessage").isEmpty())
                } finally { reopened.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun sameOwnerHoldReplaysConservativeReceiptsWithoutErasingEarlierDenials() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatHistories[42] = (20L..22L).map { pinFixtureRow(it, 42, "Synthetic pin") }.toMutableList()
                pinPermissions.value = setOf(42L to 20L, 42L to 21L, 42L to 22L)
            }
            val gateway = TdGateway("fixture-pins-held-facts", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val first = open(gateway)
                val version = first.revision.value
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageEphemeralContent"); put("chat_id", 42L); put("message_id", 20L) })
                first.revision.first { it > version && it % 2L == 0L }
                val oldProbe = gateway.pinnedOwnerRevision.value
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                gateway.pinnedOwner.first { it == null }
                while (native.deferredGetMe == null) delay(10)
                assertFalse(first.isCurrent())
                first.close()
                // Stale pinned=true during an unverified hold must not erase a denial.
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageIsPinned"); put("chat_id", 42L); put("message_id", 21L); put("is_pinned", false) })
                native.emitUpdate(buildJsonObject { put("@type", "updateMessageIsPinned"); put("chat_id", 42L); put("message_id", 21L); put("is_pinned", true) })
                native.emitConnectionState("connectionStateReady")
                gateway.connectionState.first { it == TdConnectionStatus.Ready }
                native.answerDeferredGetMe()
                gateway.pinnedOwner.first { it == 99L }
                assertTrue(gateway.pinnedOwnerRevision.value > oldProbe)
                val restored = open(gateway)
                try {
                    assertEquals(listOf(22L), assertNotNull(restored.page()).rows.map { it.id })
                    assertNull(restored.inspect(20)); assertNull(restored.context(21))
                } finally { restored.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun overflowDisablesEveryChatAndOnlySafeConfirmedNewAuthorityResets() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply { chatHistories[42] = mutableListOf(pinFixtureRow(20, 42, "Old pin")) }
            val gateway = TdGateway("fixture-pins-overflow", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val first = open(gateway)
                assertEquals(listOf(20L), assertNotNull(first.page()).rows.map { it.id })
                // Overflow on an unseen other chat must invalidate even the visible chat.
                val before = first.revision.value
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateDeleteMessages"); put("chat_id", 777L)
                    put("message_ids", buildJsonArray { repeat(PIN_RECEIPT_FACT_LIMIT + 1) { add(JsonPrimitive((it + 1).toLong())) } })
                    put("is_permanent", false); put("from_cache", false)
                })
                first.revision.first { it > before && it % 2L == 0L }
                assertFalse(first.isCurrent()); assertFails { first.page() }; first.close()
                assertNull(gateway.openPinnedMessages(42, gateway.pinnedOwnerRevision.value))
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                gateway.pinnedOwner.first { it == null }
                while (native.deferredGetMe == null) delay(10)
                native.answerDeferredGetMe()
                gateway.pinnedOwner.first { it == 99L }
                assertNull(gateway.openPinnedMessages(42, gateway.pinnedOwnerRevision.value), "Same owner must not reset overflow")
                // A positively confirmed changed owner/epoch has entirely different native data.
                native.deferNextGetMe = true
                native.selfUserId = 101
                native.emitAuth("authorizationStateReady")
                gateway.pinnedOwner.first { it == null }
                while (native.deferredGetMe == null) delay(10)
                native.chatHistories[42] = mutableListOf(pinFixtureRow(30, 42, "New owner pin"))
                native.answerDeferredGetMe()
                gateway.pinnedOwner.first { it == 101L }
                val fresh = open(gateway)
                try { assertEquals(listOf(30L), assertNotNull(fresh.page()).rows.map { it.id }) }
                finally { fresh.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun receiptBetweenPermissionAndWriteInvalidatesTheExactConfirmedRevision() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(pinFixtureRow(20, 42, "Old eligible text", false))
                pinPermissions.value = setOf(42L to 20L)
            }
            val gateway = TdGateway("fixture-pins-edit-fence", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val session = open(gateway)
                try {
                    val checked = assertNotNull(session.inspect(20))
                    native.deferNextPinProperties = true
                    val delayed = async { runCatching { session.setPinned(checked) } }
                    while (native.deferredPinProperties == null) delay(10)
                    native.emitUpdate(buildJsonObject {
                        put("@type", "updateMessageContent"); put("chat_id", 42L); put("message_id", 20L)
                        put("new_content", tdTextContent("Synthetic changed payload"))
                    })
                    session.revision.first { it > checked.revision && it % 2L == 0L }
                    assertFalse(session.isRevisionCurrent(checked.revision))
                    native.answerDeferredPinProperties()
                    assertIs<PinnedViewChanged>(delayed.await().exceptionOrNull())
                    assertTrue(native.requestsOf("pinChatMessage").isEmpty())
                    assertNull(session.inspect(20), "A newly started inspection must also reject the stale cache")
                } finally { session.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun delayedUnknownOwnerReceiptCannotRegisterAfterAccountGenerationChange() {
        // Receipt was captured while identity was held, then processed after lock acquisition.
        fun disposition(epoch: Long, generation: Long, owner: Long?, probe: Long) =
            classifyPinReceipt(null, 7L, 19L, 31L, owner, epoch, generation, probe)
        assertEquals(PinReceiptDisposition.Drop, disposition(8L, 20L, 101L, 32L))
        assertEquals(PinReceiptDisposition.Drop, disposition(8L, 19L, 101L, 32L))
        assertEquals(PinReceiptDisposition.Drop, disposition(7L, 20L, 101L, 32L))
        assertEquals(PinReceiptDisposition.Drop, disposition(7L, 20L, null, 32L))
        // Same-account probe-only movement still preserves conservative denials.
        assertEquals(PinReceiptDisposition.Conservative, disposition(7L, 19L, 99L, 32L))
        assertEquals(PinReceiptDisposition.Conservative, disposition(7L, 19L, null, 31L))
        assertEquals(PinReceiptDisposition.Drop,
            classifyPinReceipt(99L, 7L, 19L, 31L, 101L, 7L, 19L, 31L))
        assertEquals(PinReceiptDisposition.Conservative,
            classifyPinReceipt(99L, 7L, 19L, 31L, 99L, 7L, 19L, 32L))
        assertEquals(PinReceiptDisposition.Exact,
            classifyPinReceipt(99L, 7L, 19L, 31L, 99L, 7L, 19L, 31L))
    }

    private suspend fun open(gateway: TdGateway, chat: Long = 42): PinnedMessagesSession {
        gateway.pinnedOwner.first { it != null }
        return assertNotNull(gateway.openPinnedMessages(chat, gateway.pinnedOwnerRevision.value))
    }
}
