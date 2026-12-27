package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.drafts.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun tdPlainDraftFixture(text: String, rich: Boolean = false): JsonObject = buildJsonObject {
    put("@type", "draftMessage")
    put("date", 1_700_000_000)
    put("content", buildJsonObject {
        put("@type", "draftMessageContentText")
        put("text", buildJsonObject {
            put("@type", "formattedText")
            put("text", text)
            put("entities", buildJsonArray {
                if (rich) add(buildJsonObject {
                    put("@type", "textEntity"); put("offset", 0); put("length", text.length)
                    put("type", buildJsonObject { put("@type", "textEntityTypeBold") })
                })
            })
        })
    })
}

internal fun JsonObject.draftText(): String? =
    (this["draft_message"] as? JsonObject)?.get("content")?.jsonObject
        ?.get("text")?.jsonObject?.get("text")?.jsonPrimitive?.content

private suspend fun awaitDraft(condition: () -> Boolean) = withTimeout(6_000) {
    while (!condition()) delay(10)
}

@OptIn(ExperimentalCoroutinesApi::class)
class TdTextDraftTest {
    @Test fun debounceSerializesNativeWritesAndCloseFlushesExactLatestRevision() = runTest {
        val controller = TextDraftController(backgroundScope)
        val requests = mutableListOf<String>()
        val firstAck = CompletableDeferred<Boolean>()
        var remote = RemoteTextDraft.Plain("")
        val gate = kotlinx.coroutines.sync.Mutex()
        val access = DraftAccess(DraftOwner(99, 1), 1, { true },
            commit = { mutation -> gate.lock(); try { mutation(); true } finally { gate.unlock() } },
            nowSeconds = { 123 },
            fetch = { _, guard -> gate.lock(); try { check(guard()); remote } finally { gate.unlock() } },
            push = { _, value, guard, onDispatch ->
                gate.lock()
                try { check(guard()); onDispatch(); requests += value.text } finally { gate.unlock() }
                val accepted = if (requests.size == 1) firstAck.await() else true
                if (accepted) remote = value
                accepted
            },
            send = { _, _, _, _ -> error("No explicit send in debounce unit test") })
        try {
            controller.activate(access)
            val session = assertNotNull(controller.open(42, access))
            runCurrent()
            assertEquals(TextDraftStatus.Synced, session.state.value.status)
            session.edit("first")
            session.edit("latest")
            advanceTimeBy(399); runCurrent()
            assertTrue(requests.isEmpty(), "no native write before 400ms debounce")
            advanceTimeBy(1); runCurrent()
            assertEquals(listOf("latest"), requests)
            session.edit("newer while in flight")
            session.close()
            runCurrent()
            assertEquals(1, requests.size, "an older in-flight write is not canceled or overtaken")
            firstAck.complete(true)
            runCurrent()
            assertEquals(listOf("latest", "newer while in flight"), requests)
            val reopened = assertNotNull(controller.open(42, access))
            runCurrent()
            assertEquals("newer while in flight", reopened.state.value.text)
            assertFalse(session.isCurrent())
            assertTrue(reopened.isCurrent())
        } finally { controller.reset() }
    }

    @Test fun acceptedExternalCaptionUsesAuthoritativeClearAndPreservesNewerDraft() = runTest {
        val controller = TextDraftController(backgroundScope)
        var remote = RemoteTextDraft.Plain("caption", 100)
        val writes = mutableListOf<String>()
        val access = DraftAccess(DraftOwner(99, 1), 1, { true },
            commit = { mutation -> mutation(); true },
            nowSeconds = { 123 },
            fetch = { _, guard -> check(guard()); remote },
            push = { _, value, guard, onDispatch -> check(guard()); onDispatch(); writes += value.text; remote = value; true },
            send = { _,_,_,_ -> fail("External accepted caption must not send separate text") })
        try {
            controller.activate(access)
            val session = assertNotNull(controller.open(42, access))
            runCurrent()
            val caption = session.state.value
            assertEquals("caption", caption.text)
            assertFalse(session.consumeAcceptedAttachmentCaption(caption.revision + 1, caption.text))
            assertTrue(writes.isEmpty())
            assertTrue(session.consumeAcceptedAttachmentCaption(caption.revision, caption.text))
            runCurrent()
            assertEquals("", session.state.value.text)
            assertEquals(listOf(""), writes)
            session.edit("newer")
            runCurrent()
            assertFalse(session.consumeAcceptedAttachmentCaption(caption.revision, caption.text))
            assertEquals("newer", session.state.value.text)
        } finally { controller.reset() }
    }

    @Test fun nativePlainDraftRestoresPerChatIgnoresStaleUpdatesAndClearsOnlyAcceptedSnapshot() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                draftMessages.value = mapOf(42L to tdPlainDraftFixture("Cloud A"), 43L to tdPlainDraftFixture("Cloud B"))
            }
            val gateway = TdGateway("fixture-plain-drafts", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val a = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { a.state.value.text == "Cloud A" && a.state.value.status == TextDraftStatus.Synced }
                val oldVersion = a.state.value.revision
                native.deferNextDraftWrite = true
                a.edit("first"); a.edit("latest")
                awaitDraft { native.pendingDraftWrite != null }
                val first = native.requestsOf("setChatDraftMessage").single()
                assertEquals(42L, first.getValue("chat_id").jsonPrimitive.long)
                assertTrue(first["topic_id"] == null || first["topic_id"] is JsonNull)
                assertEquals("latest", first.draftText())

                a.edit("newest")
                native.emitDraft(42, tdPlainDraftFixture("stale cloud"))
                native.answerDeferredDraft()
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 2 &&
                    a.state.value.status == TextDraftStatus.Synced }
                assertEquals("newest", native.requestsOf("setChatDraftMessage").last().draftText())
                assertEquals("newest", a.state.value.text)
                val latestAck = native.draftMessages.value.getValue(42L)
                native.emitDraft(42, tdPlainDraftFixture("stale after ack"))
                native.emitConnectionState("connectionStateConnecting")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Connecting }
                assertEquals("newest", a.state.value.text, "locally edited open composer is not overwritten")
                assertTrue(runCatching { a.submit(oldVersion, "Cloud A", 7L) }.isFailure)
                assertEquals("newest", a.state.value.text, "a stale composer cannot send or clear newer typing")

                // Before leaving, update fixture's authoritative copy to the one
                // acknowledged by the actual native request.
                native.emitDraft(42, latestAck)
                native.emitConnectionState("connectionStateUpdating")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Updating }
                a.close()
                val b = assertNotNull(gateway.openTextDraft(43, gateway.draftOwnerRevision.value))
                awaitDraft { b.state.value.text == "Cloud B" }
                b.close()
                val restored = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { restored.state.value.text == "newest" && restored.state.value.status == TextDraftStatus.Synced }
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("setChatAction").isEmpty())
                assertTrue(native.requestsOf("openChat").isEmpty(), "draft synchronization never opens/reads a chat")
                val sent = restored.state.value
                restored.submit(sent.revision, sent.text) // Explicit user action only.
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 3 && restored.state.value.text.isEmpty() }
                assertEquals(1, native.requestsOf("sendMessage").size)
                assertNull(native.requestsOf("setChatDraftMessage").last().draftText())
                assertTrue(native.requestsOf("setChatDraftMessage").last()["draft_message"] == null ||
                    native.requestsOf("setChatDraftMessage").last()["draft_message"] is JsonNull)
                restored.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun richUpdateCommitsBeforeDispatchAndBlocksPlainWrite() = runTest {
        val controller = TextDraftController(backgroundScope)
        val gate = kotlinx.coroutines.sync.Mutex()
        val beforeGate = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var remote: RemoteTextDraft = RemoteTextDraft.Plain("Cloud", 10)
        val writes = mutableListOf<RemoteTextDraft.Plain>()
        val access = DraftAccess(DraftOwner(99, 1), 1, { true },
            commit = { mutation -> gate.lock(); try { mutation(); true } finally { gate.unlock() } },
            nowSeconds = { 11 },
            fetch = { _, guard -> gate.lock(); try { check(guard()); remote } finally { gate.unlock() } },
            push = { _, value, guard, onDispatch ->
                beforeGate.complete(Unit)
                release.await() // deterministic barrier before acquiring native dispatch gate
                gate.lock()
                try {
                    if (!guard()) false else { onDispatch(); writes += value; true }
                } finally { gate.unlock() }
            },
            send = { _, _, _, _ -> error("No user send") })
        try {
            controller.activate(access)
            val session = assertNotNull(controller.open(42, access))
            runCurrent()
            session.edit("Local text")
            advanceTimeBy(400); runCurrent()
            assertTrue(beforeGate.isCompleted)
            remote = RemoteTextDraft.Unsupported
            controller.receive(42, remote, access)
            release.complete(Unit)
            runCurrent()
            assertEquals(TextDraftStatus.Unsupported, session.state.value.status)
            assertEquals("Local text", session.state.value.text)
            assertTrue(writes.isEmpty(), "rich authority was committed before the exact native dispatch guard")
        } finally { release.complete(Unit); controller.reset() }
    }

    @Test fun acceptedSendPreservesNewerRemoteDraftAndLateOwnEchoOnReopen() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { draftMessages.value = mapOf(42L to tdPlainDraftFixture("Cloud A")) }
            val gateway = TdGateway("fixture-draft-accepted-remote", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val session = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { session.state.value.text == "Cloud A" }
                session.edit("Local B")
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 1 &&
                    session.state.value.status == TextDraftStatus.Synced }
                val ownB = native.draftMessages.value.getValue(42L)
                val sent = session.state.value
                // The user has edited this open editor, so a newer remote draft
                // must not replace the visible B before the explicit Send.
                native.emitDraft(42, tdPlainDraftFixture("Newer C"))
                native.emitConnectionState("connectionStateConnecting")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Connecting }
                assertEquals("Local B", session.state.value.text)
                session.submit(sent.revision, sent.text, 7L)
                awaitDraft { session.state.value.text == "Newer C" && session.state.value.status == TextDraftStatus.Synced }
                val request = native.requestsOf("sendMessage").single()
                assertEquals(42L, request.getValue("chat_id").jsonPrimitive.long)
                assertEquals(7L, request.getValue("reply_to").jsonObject.getValue("message_id").jsonPrimitive.long)
                assertEquals(false, request["input_message_content"]?.jsonObject?.get("clear_draft")?.jsonPrimitive?.boolean ?: false)
                assertEquals(1, native.requestsOf("setChatDraftMessage").size, "newer C was never cleared")
                assertEquals("Newer C", native.draftMessages.value.getValue(42).getValue("content").jsonObject
                    .getValue("text").jsonObject.getValue("text").jsonPrimitive.content)
                val beforeOpenReads = native.requestsOf("getChat").size
                session.close()
                val reopened = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { reopened.state.value.text == "Newer C" && reopened.state.value.status == TextDraftStatus.Synced &&
                    native.requestsOf("getChat").size >= beforeOpenReads + 2 }
                native.deferredGetChatIds += 42L
                native.emitDraft(42, ownB, apply = false) // delayed echo, actual native copy remains C
                native.awaitDeferredGetChat(42)
                assertEquals("Newer C", reopened.state.value.text, "suspicious echo is never shown while native read is held")
                native.answerDeferredGetChat(42)
                awaitDraft { reopened.state.value.status == TextDraftStatus.Synced }
                assertEquals("Newer C", reopened.state.value.text)
                assertEquals(1, native.requestsOf("setChatDraftMessage").size)
                reopened.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun onlyAcceptedOrPendingNativeMessageCanClearDraft() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val original = tdPlainDraftFixture("Keep until accepted")
            val native = EngineTdFixture().apply { draftMessages.value = mapOf(42L to original) }
            val gateway = TdGateway("fixture-draft-native-acceptance", native, GhostModeController())
            fun message(id: Long, chat: Long) = tdMessageBase(id, chat, tdTextContent("Keep until accepted"), outgoing = true)
            fun state(message: JsonObject, sending: JsonObject) = JsonObject(message + ("sending_state" to sending))
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val session = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { session.state.value.text == "Keep until accepted" && session.state.value.status == TextDraftStatus.Synced }
                val snapshot = session.state.value
                val failed = state(message(9L, 42L), buildJsonObject {
                    put("@type", "messageSendingStateFailed")
                    put("error", buildJsonObject {
                        put("@type", "error"); put("code", 400); put("message", "Fixture rejection")
                    })
                    put("can_retry", false); put("need_another_sender", false)
                    put("need_another_reply_quote", false); put("need_drop_reply", false)
                    put("required_paid_message_star_count", 0); put("retry_after", 0.0)
                })
                val rejected = listOf(
                    buildJsonObject { put("@type", "ok") }, // Wrong result shape.
                    message(9L, 43L),                       // Wrong chat.
                    message(0L, 42L),                       // Invalid message id.
                    message(-1L, 42L),
                    failed,                                  // TDLib returned a failed message.
                )
                for (response in rejected) {
                    native.nextDraftSendResponse = response
                    assertTrue(runCatching { session.submit(snapshot.revision, snapshot.text) }.isFailure)
                    assertEquals(snapshot, session.state.value)
                    assertEquals(original, native.draftMessages.value[42L])
                    assertTrue(native.requestsOf("setChatDraftMessage").isEmpty(), "failed native response cannot queue a null draft write")
                }
                assertEquals(rejected.size, native.requestsOf("sendMessage").size)
                native.nextDraftSendResponse = state(message(10L, 42L), buildJsonObject {
                    put("@type", "messageSendingStatePending"); put("sending_id", 1)
                })
                session.submit(snapshot.revision, snapshot.text)
                awaitDraft { session.state.value.text.isEmpty() && session.state.value.status == TextDraftStatus.Synced &&
                    native.requestsOf("setChatDraftMessage").size == 1 && !native.draftMessages.value.containsKey(42L) }
                assertEquals(rejected.size + 1, native.requestsOf("sendMessage").size)
                assertFalse(native.draftMessages.value.containsKey(42L))
                assertNull(native.requestsOf("setChatDraftMessage").single().draftText())
                session.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun explicitOwnerBoundReplyRejectsHeldAndLateOldOwnerAcceptance() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { draftMessages.value = mapOf(42L to tdPlainDraftFixture("Old reply")) }
            val gateway = TdGateway("fixture-draft-late-reply", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val old = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { old.state.value.text == "Old reply" }
                val snap = old.state.value
                assertTrue(runCatching { old.submit(snap.revision + 1, snap.text, 7L) }.isFailure)
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                native.deferNextDraftSend = true
                val pending = async { runCatching { old.submit(snap.revision, snap.text, 7L) } }
                awaitDraft { native.pendingDraftSend != null }
                val oldEpoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitDraft { native.deferredGetMe != null && !gateway.draftIdentityVerified.value }
                assertTrue(runCatching { old.submit(snap.revision, snap.text, 8L) }.isFailure)
                assertEquals(1, native.requestsOf("sendMessage").size)
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("New owner draft"))
                native.answerDeferredGetMe()
                awaitDraft { gateway.draftIdentityVerified.value && gateway.authEpoch.value > oldEpoch }
                val current = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { current.state.value.text == "New owner draft" }
                native.answerDeferredDraftSend()
                assertTrue(pending.await().isFailure)
                assertEquals("New owner draft", current.state.value.text)
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty(), "old accepted reply did not clear new owner")
                assertEquals(1, native.requestsOf("sendMessage").size)
                current.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun sameOwnerHoldRechecksRichRemoteAndReconnectRetriesOnlyDirtyText() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { draftMessages.value = mapOf(42L to tdPlainDraftFixture("Cloud")) }
            val gateway = TdGateway("fixture-draft-same-owner", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val session = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { session.state.value.text == "Cloud" }
                native.failNextDraftWrite = true
                session.edit("unsynced")
                awaitDraft { session.state.value.status == TextDraftStatus.Failed }
                assertEquals(1, native.requestsOf("setChatDraftMessage").size)
                native.emitConnectionState("connectionStateReady")
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 2 &&
                    session.state.value.status == TextDraftStatus.Synced }

                // Preserve newer dirty text through the same-id identity hold,
                // but re-fetch before sending because remote type may have changed.
                native.failNextDraftWrite = true
                session.edit("still local")
                awaitDraft { session.state.value.status == TextDraftStatus.Failed &&
                    native.requestsOf("setChatDraftMessage").size == 3 }
                val epoch = gateway.authEpoch.value
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitDraft { native.deferredGetMe != null && !gateway.draftIdentityVerified.value }
                native.emitDraft(42, tdPlainDraftFixture("Rich remote while held", rich = true))
                native.emitConnectionState("connectionStateConnecting")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Connecting }
                native.answerDeferredGetMe()
                awaitDraft { gateway.draftIdentityVerified.value }
                assertEquals(epoch, gateway.authEpoch.value)
                val resumed = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { resumed.state.value.status == TextDraftStatus.Unsupported }
                assertEquals("still local", resumed.state.value.text)
                assertEquals(3, native.requestsOf("setChatDraftMessage").size)
                // Only an authoritative supported/empty draft re-enables sync.
                native.emitDraft(42, null)
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 4 &&
                    resumed.state.value.status == TextDraftStatus.Synced }
                assertEquals("still local", native.requestsOf("setChatDraftMessage").last().draftText())
                assertFalse(session.isCurrent())
                resumed.close()
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldOwnerCannotWriteAndChangedOwnerCannotAdoptOldResponseOrRichDraft() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                draftMessages.value = mapOf(42L to tdPlainDraftFixture("Old owner draft"),
                    43L to tdPlainDraftFixture("Rich draft", rich = true))
                chatSecret += 44L
            }
            val gateway = TdGateway("fixture-draft-owner", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                val rich = assertNotNull(gateway.openTextDraft(43, gateway.draftOwnerRevision.value))
                awaitDraft { rich.state.value.status == TextDraftStatus.Unsupported }
                rich.edit("local plain text")
                native.deferredGetChatIds += 43L
                native.emitDraft(43, tdPlainDraftFixture("Delayed plain echo"), apply = false)
                native.awaitDeferredGetChat(43)
                assertEquals("local plain text", rich.state.value.text)
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                native.answerDeferredGetChat(43)
                awaitDraft { rich.state.value.status == TextDraftStatus.Unsupported }
                rich.close()
                val secret = assertNotNull(gateway.openTextDraft(44, gateway.draftOwnerRevision.value))
                awaitDraft { secret.state.value.status == TextDraftStatus.Unsupported }
                secret.edit("secret local")
                secret.close()

                val old = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { old.state.value.text == "Old owner draft" }
                native.deferNextDraftWrite = true
                old.edit("old pending")
                awaitDraft { native.pendingDraftWrite != null }
                assertEquals(listOf(42L), native.requestsOf("setChatDraftMessage").map { it.getValue("chat_id").jsonPrimitive.long })
                val oldEpoch = gateway.authEpoch.value
                val oldProbe = gateway.draftOwnerRevision.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitDraft { native.deferredGetMe != null && !gateway.draftIdentityVerified.value }
                assertFalse(old.isCurrent())
                old.edit("must never be submitted")
                assertTrue(runCatching { old.submit(old.state.value.revision, old.state.value.text, 7L) }.isFailure)
                assertNull(gateway.openTextDraft(42, oldProbe))
                native.emitDraft(42, tdPlainDraftFixture("held stale"))
                native.emitConnectionState("connectionStateConnecting")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Connecting }
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("New verified owner"))
                native.answerDeferredGetMe()
                awaitDraft { gateway.draftIdentityVerified.value && gateway.authEpoch.value > oldEpoch }
                val current = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { current.state.value.text == "New verified owner" }
                native.answerDeferredDraft(apply = false) // old account's late Ok, not a new account mutation
                assertFalse(old.isCurrent())
                assertEquals("New verified owner", current.state.value.text)
                native.emitConnectionState("connectionStateUpdating")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Updating }
                assertEquals(1, native.requestsOf("setChatDraftMessage").size)
                current.edit("New owner's text")
                current.close() // close flushes the latest verified owner text immediately
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 2 }
                assertEquals("New owner's text", native.requestsOf("setChatDraftMessage").last().draftText())
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
    @Test fun historicalHoldFencesQueuedWritesAndClosingDoesNotFlushPreservedText() = runTest {
        val controller = TextDraftController(backgroundScope)
        val gate = kotlinx.coroutines.sync.Mutex()
        val pending = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var remote = RemoteTextDraft.Plain("cloud")
        var reads = 0
        val writes = mutableListOf<String>()
        val access = DraftAccess(DraftOwner(99, 1), 1, { true },
            commit = { mutation -> gate.lock(); try { mutation(); true } finally { gate.unlock() } },
            nowSeconds = { 123 },
            fetch = { _, guard -> gate.lock(); try { check(guard()); reads++; remote } finally { gate.unlock() } },
            push = { _, value, guard, onDispatch ->
                entered.complete(Unit); pending.await()
                gate.lock()
                try { check(guard()); onDispatch(); writes += value.text; remote = value; true } finally { gate.unlock() }
            },
            send = { _, _, _, guard -> check(guard()); error("Historical send must not dispatch") })
        try {
            controller.activate(access)
            val session = assertNotNull(controller.open(42, access))
            runCurrent()
            session.edit("local")
            advanceTimeBy(400); runCurrent()
            assertTrue(entered.isCompleted)
            assertTrue(session.setHistoricalHold(true))
            pending.complete(Unit); runCurrent()
            val beforeReads = reads
            session.edit("stale")
            assertFails { session.submit(session.state.value.revision, "local") }
            session.retry()
            controller.receive(42, RemoteTextDraft.Plain(""), access)
            controller.reconnect(access)
            session.close()
            runCurrent()
            assertEquals("local", session.state.value.text)
            assertEquals(beforeReads, reads)
            assertTrue(writes.isEmpty())
            val latest = assertNotNull(controller.open(42, access))
            runCurrent()
            advanceTimeBy(400); runCurrent()
            assertEquals("local", latest.state.value.text)
            assertEquals(listOf("local"), writes)
            assertTrue(reads > beforeReads)
        } finally { controller.reset() }
    }

    @Test fun actualNativeDraftHoldDefersReadWriteAndAcceptedClearUntilLatest() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                draftMessages.value = mapOf(42L to tdPlainDraftFixture("cloud draft"))
            }
            val gateway = TdGateway("fixture-draft-historical", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitDraft { gateway.draftIdentityVerified.value }
                // Hydrate the independent Main projection first. Draft updates
                // also carry complete list positions; a previously unseen chat
                // would correctly trigger a separate folder GetChat, unrelated
                // to the draft controller's historical read fence.
                gateway.selectChatList(com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main).getOrThrow()
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id })
                val session = assertNotNull(gateway.openTextDraft(42, gateway.draftOwnerRevision.value))
                awaitDraft { session.state.value.text == "cloud draft" && session.state.value.status == TextDraftStatus.Synced }
                native.deferNextDraftSend = true
                val sending = async { session.submit(session.state.value.revision, "cloud draft") }
                awaitDraft { native.pendingDraftSend != null }
                assertTrue(session.setHistoricalHold(true))
                val reads = native.requestsOf("getChat").size
                native.answerDeferredDraftSend()
                sending.await()
                native.emitDraft(42, null, apply = false)
                native.emitConnectionState("connectionStateConnecting")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Connecting }
                native.emitConnectionState("connectionStateReady")
                awaitDraft { gateway.connectionState.value == TdConnectionStatus.Ready }
                assertEquals(reads, native.requestsOf("getChat").size)
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                awaitDraft { session.state.value.text.isEmpty() }
                assertTrue(session.setHistoricalHold(false))
                awaitDraft { native.requestsOf("setChatDraftMessage").size == 1 }
                assertNull(native.requestsOf("setChatDraftMessage").single().draftText())
                assertEquals(1, native.requestsOf("sendMessage").size)
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun historicalResumeCannotReplaceUnconfirmedNonemptyTextWithDifferentCloudValue() = runTest {
        val controller = TextDraftController(backgroundScope)
        var remote = RemoteTextDraft.Plain("cloud",10)
        val writes = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val access = DraftAccess(DraftOwner(99,1),1,{ true },
            commit = { mutation -> mutation(); true },
            nowSeconds = { 11 },
            fetch = { _, guard -> check(guard()); remote },
            push = { _, value, guard, onDispatch ->
                if (!guard()) false else {
                    onDispatch()
                    writes += value.text
                    remote = value
                    if (writes.size == 1) {
                        entered.complete(Unit)
                        awaitCancellation() // Native dispatch occurred but no definite Ok.
                    }
                    true
                }
            },
            send = { _,_,_,_ -> error("No user send") })
        try {
            controller.activate(access)
            val draft = assertNotNull(controller.open(42L,access))
            runCurrent()
            draft.edit("local uncertain")
            advanceTimeBy(400); runCurrent()
            assertTrue(entered.isCompleted)
            // A fresh own echo proves the exact current text, but the
            // in-flight write remains unresolved until it returns.
            controller.receive(42L,remote,access)
            runCurrent()
            assertEquals("local uncertain",draft.state.value.text)
            assertTrue(draft.setHistoricalHold(true))
            draft.close()
            runCurrent()
            remote = RemoteTextDraft.Plain("different cloud",12)
            controller.receive(42L,remote,access)
            advanceTimeBy(8_000); runCurrent()
            assertFalse(controller.sealForAccountSwitch())
            val resumed = assertNotNull(controller.open(42L,access))
            runCurrent()
            assertEquals("local uncertain",resumed.state.value.text)
            assertEquals(TextDraftStatus.Failed,resumed.state.value.status)
            // Passive updates may not silently resolve the outstanding write
            // by overwriting the local text either.
            remote = RemoteTextDraft.Plain("later cloud",13)
            controller.receive(42L,remote,access)
            runCurrent()
            assertEquals("local uncertain",resumed.state.value.text)
            assertEquals(listOf("local uncertain"),writes)
            assertFalse(controller.sealForAccountSwitch())
            resumed.edit("explicit resolution")
            advanceTimeBy(400); runCurrent()
            assertEquals(listOf("local uncertain","explicit resolution"),writes)
            assertEquals(TextDraftStatus.Synced,resumed.state.value.status)
            assertTrue(controller.sealForAccountSwitch())
        } finally { controller.reset() }
    }

}
