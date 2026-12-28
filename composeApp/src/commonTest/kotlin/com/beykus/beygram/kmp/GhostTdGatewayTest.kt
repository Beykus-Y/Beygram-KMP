package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostRequestResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhostTdGatewayTest {
    private fun ScriptedTd.requestsOf(type: String): List<JsonObject> =
        requests.filter { it["@type"]?.jsonPrimitive?.content == type }

    /**
     * The TDLib wrapper serializes with default values omitted, so a false boolean may be absent from the JSON request
     * (TDLib reads an absent boolean as false).
     */
    private fun JsonElement?.booleanOrFalse(): Boolean =
        if (this == null || this is JsonNull) false else jsonPrimitive.boolean

    private fun JsonObject.bool(name: String): Boolean = this[name].booleanOrFalse()

    private fun JsonObject.onlineValue(): Boolean = getValue("value").jsonObject["value"].booleanOrFalse()

    private fun ScriptedTd.onlineRequests(): List<Boolean> =
        requestsOf("setOption").filter { it["name"]?.jsonPrimitive?.content == "online" }.map { it.onlineValue() }

    private suspend fun ScriptedTd.awaitRequest(type: String, predicate: (JsonObject) -> Boolean = { true }): JsonObject =
        withTimeout(4_000) {
            while (true) {
                requestsOf(type).firstOrNull(predicate)?.let { return@withTimeout it }
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

    private suspend fun awaitHistory(gateway: TdGateway, chat: Long, predicate: (List<TextRow>) -> Boolean): List<TextRow> =
        withTimeout(4_000) {
            var rows = gateway.history(chat)
            while (!predicate(rows)) {
                delay(20)
                rows = gateway.history(chat)
            }
            rows
        }

    private suspend fun TdGateway.loginToReady() {
        start()
        login.first { it == LoginStep.AppKeys }
        configure(123, "fake-app-key")
        login.first { it == LoginStep.Phone }
        authenticate(LoginStep.Phone, "+10000000000")
        login.first { it == LoginStep.Code }
        authenticate(LoginStep.Code, "12345")
        login.first { it == LoginStep.Ready }
    }

    @Test fun defaultConfigForwardsSignalsAndSendsNoPresenceOption() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-only", native)
            try {
                gateway.loginToReady()
                assertEquals(GhostModeConfig.Normal, gateway.ghost.config)
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))

                assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, true))
                assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, false))
                assertEquals(
                    listOf("chatActionTyping", "chatActionCancel"),
                    native.requestsOf("sendChatAction").map { it.getValue("action").jsonObject.getValue("@type").jsonPrimitive.content },
                )
                assertTrue(native.requestsOf("sendChatAction").all { it.getValue("chat_id").jsonPrimitive.int == 42 })

                assertEquals(GhostRequestResult.Sent, gateway.markRead(42, listOf(7), true))
                assertEquals(GhostRequestResult.Sent, gateway.markRead(42, listOf(7), false))
                val views = native.requestsOf("viewMessages")
                assertEquals(2, views.size)
                assertTrue(views[0].bool("force_read"))
                assertEquals("messageSourceChatList", views[0].getValue("source").jsonObject.getValue("@type").jsonPrimitive.content)
                assertEquals(listOf(7), views[0].getValue("message_ids").jsonArray.map { it.jsonPrimitive.int })
                assertFalse(views[1].bool("force_read"))
                assertEquals("messageSourceChatHistory", views[1].getValue("source").jsonObject.getValue("@type").jsonPrimitive.content)

                assertEquals(GhostRequestResult.Sent, gateway.setOnline(true))
                assertEquals(GhostRequestResult.Sent, gateway.setOnline(false))
                assertEquals(listOf(true, false), native.onlineRequests())

                assertEquals(GhostRequestResult.Sent, gateway.openContent(42, 7))
                assertEquals(listOf(7L), native.requestsOf("openMessageContent").map { it.getValue("message_id").jsonPrimitive.int.toLong() })

                // OpenChat itself must not produce any read receipt.
                val viewsBeforeOpen = native.requestsOf("viewMessages").size
                gateway.open(42)
                assertEquals(1, native.requestsOf("openChat").size)
                assertEquals(viewsBeforeOpen, native.requestsOf("viewMessages").size)
                assertEquals(2, native.requestsOf("viewMessages").size)

                // Default config: no presence option is sent on Ready before the explicit calls were counted above.
                // (The two online options above came only from the explicit setOnline calls.)
                assertEquals(listOf(true, false), native.onlineRequests())

                // Default config: deleted messages disappear from history.
                native.emitDelete(42, listOf(7), fromCache = false, permanent = true)
                val rows = awaitHistory(gateway, 42) { it.isEmpty() }
                assertTrue(rows.isEmpty())
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun hideFlagsKeepPrivacySignalsOutOfTdLib() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val controller = GhostModeController(
                GhostModeConfig(hideReadReceipts = true, hideTyping = true, hideOpenContent = true)
            )
            val gateway = TdGateway("fixture-only", native, controller)
            try {
                gateway.loginToReady()
                val owner = requireNotNull(gateway.notificationOwner.first { it != null })
                assertEquals(controller, gateway.ghost)
                assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, true))
                assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, false))
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), true))
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), false))
                assertEquals(GhostRequestResult.Suppressed, gateway.openContent(42, 7))
                // A short pause catches any asynchronous leak; none is expected.
                delay(150)
                assertTrue(native.requestsOf("sendChatAction").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("openMessageContent").isEmpty())

                // A legacy unbound allowance is not permission in a live gateway.
                controller.setChatException(42, GhostChatException.Allow)
                controller.setChatException(43, GhostChatException.Block)
                controller.setChatException(44, GhostChatException.Allow)
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), true))
                // An explicit choice under the exact verified account and fresh metadata
                // overrides these account switches for the selected ordinary chat only.
                assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                    owner, 42, GhostChatException.Inherit, GhostChatException.Allow,
                ) { true })
                assertEquals(mapOf(42L to GhostChatException.Allow, 43L to GhostChatException.Block),
                    controller.config.chatExceptionsFor(owner.userId))
                assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, true))
                assertEquals(GhostRequestResult.Sent, gateway.markRead(42, listOf(7), true))
                assertEquals(GhostRequestResult.Sent, gateway.openContent(42, 7))
                assertEquals(1, native.requestsOf("sendChatAction").size)
                assertEquals(1, native.requestsOf("viewMessages").size)
                assertEquals(1, native.requestsOf("openMessageContent").size)

                // Fail-closed overrides the Allow exception and blocks everything again.
                controller.markFailClosed()
                assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, true))
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), true))
                assertEquals(GhostRequestResult.Suppressed, gateway.openContent(42, 7))
                delay(100)
                assertEquals(1, native.requestsOf("sendChatAction").size)
                assertEquals(1, native.requestsOf("viewMessages").size)
                assertEquals(1, native.requestsOf("openMessageContent").size)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun hideOnlineForcesOfflineAndSuppressesOnlineUntilDisabled() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val controller = GhostModeController(GhostModeConfig(hideOnline = true))
            val gateway = TdGateway("fixture-only", native, controller)
            try {
                gateway.loginToReady()
                // Ready + hideOnline sends SetOption("online", false) and never online=true.
                native.awaitRequest("setOption") { json ->
                    json["name"]?.jsonPrimitive?.content == "online" && !json.onlineValue()
                }
                assertEquals(listOf(false), native.onlineRequests())

                assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
                delay(150)
                assertEquals(listOf(false), native.onlineRequests())

                // Explicit offline still passes through while hidden.
                assertEquals(GhostRequestResult.Sent, gateway.setOnline(false))
                assertEquals(listOf(false, false), native.onlineRequests())

                // Turning the switch off restores online=true once.
                controller.setHideOnline(false)
                native.awaitRequest("setOption") { json ->
                    json["name"]?.jsonPrimitive?.content == "online" && json.onlineValue()
                }
                assertEquals(listOf(false, false, true), native.onlineRequests())

                // Now online=true is allowed through the explicit method as well.
                assertEquals(GhostRequestResult.Sent, gateway.setOnline(true))
                assertEquals(listOf(false, false, true, true), native.onlineRequests())

                // Turning it back on forces offline again.
                controller.setHideOnline(true)
                withTimeout(4_000) {
                    while (native.onlineRequests().size < 5) delay(20)
                }
                assertEquals(false, native.onlineRequests().last())
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun defaultConfigSendsNoOnlineOptionOnReady() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-only", native)
            try {
                gateway.loginToReady()
                delay(250)
                assertTrue(native.onlineRequests().isEmpty())
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun preserveDeletedMessagesKeepsDeletedRowOnlyWhenEnabled() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val controller = GhostModeController(GhostModeConfig(preserveDeletedMessages = true))
            val gateway = TdGateway("fixture-only", native, controller)
            try {
                gateway.loginToReady()
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))

                // A from-cache deletion must not mark the message as deleted.
                val changed = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 42L } }
                native.emitDelete(42, listOf(7), fromCache = true, permanent = true)
                assertEquals(42L, withTimeout(4_000) { changed.await() })
                delay(100)
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))

                native.emitDelete(42, listOf(7), fromCache = false, permanent = true)
                val rows = awaitHistory(gateway, 42) { list -> list.any { it.deleted } }
                val kept = rows.single()
                assertEquals(7L, kept.id)
                assertEquals("fixture", kept.body)
                assertFalse(kept.outgoing)
                assertTrue(kept.deleted)
                assertFalse(kept.edited)
                assertNull(kept.originalBody)
                assertEquals(rows, gateway.history(42))

                // Turning the switch off drops the archived copy; turning it back on does not resurrect it.
                controller.setPreserveDeletedMessages(false)
                assertTrue(gateway.history(42).isEmpty())
                delay(200)
                controller.setPreserveDeletedMessages(true)
                assertTrue(gateway.history(42).isEmpty())
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun preserveEditedMessagesKeepsOriginalTextOnlyWhenEnabled() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val controller = GhostModeController(GhostModeConfig(preserveEditedMessages = true))
            val gateway = TdGateway("fixture-only", native, controller)
            try {
                gateway.loginToReady()
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))

                // UpdateMessageEdited without new content marks the message edited; there is no earlier text to keep.
                native.emitEdited(42, 7)
                val marked = awaitHistory(gateway, 42) { list -> list.singleOrNull()?.edited == true }
                assertTrue(marked.single().edited)
                assertNull(marked.single().originalBody)
                assertEquals("fixture", marked.single().body)

                native.emitContent(42, 7, "edited fixture")
                val rows = awaitHistory(gateway, 42) { list -> list.singleOrNull()?.body == "edited fixture" }
                val edited = rows.single()
                assertEquals(7L, edited.id)
                assertEquals("edited fixture", edited.body)
                assertTrue(edited.edited)
                assertFalse(edited.deleted)
                assertEquals("fixture", edited.originalBody)

                // A further edit keeps the first original text.
                native.emitContent(42, 7, "edited twice")
                val again = awaitHistory(gateway, 42) { list -> list.singleOrNull()?.body == "edited twice" }
                assertEquals("fixture", again.single().originalBody)
                assertTrue(again.single().edited)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun voiceStartedHonoursGhostModeAndNeverDoubleMarks() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            suspend fun runScenario(
                config: GhostModeConfig,
                afterSuppress: (GhostModeController) -> Unit,
            ): Pair<EngineTdFixture, TdGateway> {
                val fixture = EngineTdFixture()
                fixture.chatHistories[42] = mutableListOf(tdVoiceMessageJson(8, 42, fileId = 27))
                val controller = GhostModeController(config)
                val gateway = TdGateway("fixture-ghost-voice", fixture, controller)
                try {
                    loginEngineGatewayToReady(gateway)
                    val ref = assertNotNull(gateway.history(42).single().media?.file, "voice ref must be issued")
                    assertEquals(ChatMediaKind.Voice, ref.kind)
                    assertTrue(ref.canDownload)
                    assertTrue(gateway.validateVoice(ref))

                    gateway.reportVoiceStarted(ref)
                    assertEquals(0, fixture.openContentRequests.size, "Ghost Mode must suppress OpenMessageContent")
                    assertTrue(fixture.requestsOf("openMessageContent").isEmpty())

                    // The suppressed attempt must not be remembered as listened: once allowed, it sends exactly once.
                    afterSuppress(controller)
                    assertTrue(gateway.validateVoice(ref))
                    gateway.reportVoiceStarted(ref)
                    assertEquals(1, fixture.requestsOf("openMessageContent").size)
                    gateway.reportVoiceStarted(ref)
                    assertEquals(1, fixture.requestsOf("openMessageContent").size, "Repeated call must not duplicate mark")
                    return fixture to gateway
                } catch (t: Throwable) {
                    gateway.shutdown()
                    fixture.finish()
                    throw t
                }
            }

            val maximum = runScenario(GhostModeConfig.Maximum) { it.setPreset(com.beykus.beygram.kmp.ghost.GhostPreset.Normal) }
            try { assertTrue(maximum.first.openContentRequests.isNotEmpty()) } finally { maximum.second.shutdown(); maximum.first.finish() }

            val hideOpen = runScenario(GhostModeConfig(hideOpenContent = true)) { it.setHideOpenContent(false) }
            try { assertTrue(hideOpen.first.openContentRequests.isNotEmpty()) } finally { hideOpen.second.shutdown(); hideOpen.first.finish() }

            val failClosed = runScenario(GhostModeConfig.Normal.copy(failClosed = true)) { it.clearFailClosed() }
            try { assertTrue(failClosed.first.openContentRequests.isNotEmpty()) } finally { failClosed.second.shutdown(); failClosed.first.finish() }
        } }
    }

    @Test fun normalModeSendsOpenMessageContentExactlyOnceForVoice() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatHistories[42] = mutableListOf(tdVoiceMessageJson(8, 42, fileId = 27))
            val gateway = TdGateway("fixture-ghost-voice-normal", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val ref = assertNotNull(gateway.history(42).single().media?.file)
                gateway.reportVoiceStarted(ref)
                gateway.reportVoiceStarted(ref)
                assertEquals(1, fixture.requestsOf("openMessageContent").size)
                assertEquals(8L, fixture.requestsOf("openMessageContent").single()["message_id"]?.jsonPrimitive?.content?.toLong())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun editedVersionsAreNotExposedWhenSwitchIsOff() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-only", native, GhostModeController(GhostModeConfig.Normal))
            try {
                gateway.loginToReady()
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))
                native.emitContent(42, 7, "edited fixture")
                val rows = awaitHistory(gateway, 42) { list -> list.singleOrNull()?.let { it.body == "edited fixture" && it.contentRevision > 0L } == true }
                val row = rows.single()
                assertEquals("edited fixture", row.body)
                assertFalse(row.edited)
                assertNull(row.originalBody)
                assertFalse(row.deleted)
            } finally { gateway.shutdown() }
        } }
    }
}
