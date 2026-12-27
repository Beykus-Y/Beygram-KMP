package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLogMessageHandler
import io.xbot.tdlib.TdLibUnavailableException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration

/** TDLib's documented JSON interface, exercised below the real wrapper's request routing/serialization. */
internal class ScriptedTd(
    private val queueSends: Boolean = false,
    private val fullLogin: Boolean = false,
    private val requirePassword: Boolean = false,
    private val rejectFirstDocument: Boolean = false,
) : TdLib {
    private var documentSubmissions = 0
    private val selfId = MutableStateFlow(5L)
    private val holdIdentity = MutableStateFlow(false)
    private val deferredIdentity = MutableStateFlow<String?>(null)
    fun deferChangedIdentity(id: Long) {
        selfId.value = id
        check(holdIdentity.compareAndSet(false,true))
        emitAuth("authorizationStateReady")
    }
    suspend fun awaitDeferredIdentity() { deferredIdentity.first { it != null } }
    fun answerDeferredIdentity() {
        val response = requireNotNull(deferredIdentity.value)
        deferredIdentity.value = null
        check(events.trySend(response).isSuccess)
    }
    private val holdDocument = MutableStateFlow(false)
    private val deferredDocument = MutableStateFlow<String?>(null)
    fun deferNextDocument() { check(holdDocument.compareAndSet(false,true)) }
    suspend fun awaitDeferredDocument() { deferredDocument.first { it != null } }
    fun answerDeferredDocument() {
        val response = requireNotNull(deferredDocument.value)
        deferredDocument.value = null
        check(events.trySend(response).isSuccess)
    }
    private var fixtureText = "fixture"
    private val deletedIds = mutableSetOf<Long>()
    private data class Outbox(val id: Int, val text: String, val status: TextStatus, val document: Boolean = false)
    private val outbox = MutableStateFlow<Outbox?>(null)

    private fun fixtureError() = buildJsonObject {
        put("@type","error"); put("code",403); put("message","Fixture rejection")
    }

    private fun message(row: Outbox?) = buildJsonObject {
        put("@type","message"); put("id",row?.id ?: 7); put("chat_id",42)
        put("is_outgoing", row != null)
        put("sender_id",buildJsonObject { put("@type","messageSenderUser"); put("user_id",5) })
        put("can_be_saved", true)
        put("content",buildJsonObject {
            if (row?.document == true) {
                // Script the actual native MessageDocument, not a text stand-in.
                // Keep the same message id/status and terminal event identity.
                put("@type","messageDocument")
                put("caption",tdFormattedText(row.text))
                put("document",buildJsonObject {
                    put("@type","document")
                    put("file_name","fixture-document.txt")
                    put("mime_type","text/plain")
                    put("document",tdFileJson(71))
                })
            } else {
                put("@type","messageText")
                put("text",buildJsonObject { put("@type","formattedText"); put("text",row?.text ?: fixtureText) })
            }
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
    private val requestLog = MutableStateFlow<List<JsonObject>>(emptyList())
    val requests: List<JsonObject> get() = requestLog.value
    private val events = Channel<String>(Channel.UNLIMITED)
    fun emitAuth(state: String) {
        val auth = buildJsonObject {
            put("@type",state)
            if (state == "authorizationStateWaitCode") put("code_info",buildJsonObject {
                put("@type","authenticationCodeInfo")
                put("phone_number","+10000000000")
                put("type",buildJsonObject { put("@type","authenticationCodeTypeTelegramMessage"); put("length",5) })
            })
        }
        events.trySend(buildJsonObject {
            put("@client_id",1); put("@type","updateAuthorizationState"); put("authorization_state",auth)
        }.toString())
    }
    private fun emit(event: JsonObject) {
        val routed = JsonObject(event + ("@client_id" to JsonPrimitive(1)))
        check(events.trySend(routed.toString()).isSuccess)
    }
    fun emitDelete(chatId: Long = 42, ids: List<Long>, fromCache: Boolean = false, permanent: Boolean = true) {
        if (permanent && !fromCache) deletedIds += ids
        emit(buildJsonObject {
            put("@type","updateDeleteMessages"); put("chat_id",chatId)
            put("message_ids",buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
            put("is_permanent",permanent); put("from_cache",fromCache)
        })
    }
    fun emitContent(chatId: Long = 42, id: Long = 7, text: String) {
        if (id == 7L) fixtureText = text
        emit(buildJsonObject {
            put("@type","updateMessageContent"); put("chat_id",chatId); put("message_id",id)
            put("new_content",buildJsonObject {
                put("@type","messageText")
                put("text",buildJsonObject { put("@type","formattedText"); put("text",text) })
            })
        })
    }
    fun emitEdited(chatId: Long = 42, id: Long = 7, editDate: Int = 1) {
        emit(buildJsonObject {
            put("@type","updateMessageEdited"); put("chat_id",chatId); put("message_id",id)
            put("edit_date",editDate); put("reply_markup",JsonNull)
        })
    }
    override fun createClientId() = 1
    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requestLog.update { it + json }
        val kind = json["@type"]!!.jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId); put("@extra", json.getValue("@extra"))
            when (kind) {
                "getMe" -> {
                    put("@type","user"); put("id",selfId.value); put("first_name","Fixture")
                    put("last_name","Owner"); put("phone_number","+10000000001"); put("have_access",true)
                    put("status",buildJsonObject { put("@type","userStatusEmpty") })
                    put("type",buildJsonObject { put("@type","userTypeRegular") })
                }
                "getOption" -> { put("@type", "optionValueString"); put("value", "1.8.71") }
                "loadChats" -> { put("@type","error"); put("code",404); put("message","No more chats") }
                "getChats" -> {
                    put("@type","chats")
                    put("chat_ids",buildJsonArray { if (fullLogin) add(JsonPrimitive(42)) })
                }
                "getChat" -> {
                    put("@type","chat"); put("id",42); put("title","Fixture chat")
                    put("type",buildJsonObject { put("@type","chatTypePrivate"); put("user_id",5) })
                    for ((key,type) in listOf("permissions" to "chatPermissions",
                        "notification_settings" to "chatNotificationSettings",
                        "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat")) put(key,buildJsonObject { put("@type",type) })
                }
                "getChatHistory" -> {
                    put("@type","messages")
                    put("messages",buildJsonArray { if (7L !in deletedIds) add(message(outbox.value)) })
                }
                "sendMessage" -> if (fullLogin && !queueSends) {
                    val input = json.getValue("input_message_content").jsonObject
                    if (input.getValue("@type").jsonPrimitive.content != "inputMessageDocument") {
                        message(null).forEach { (name,value) -> put(name,value) }
                    } else {
                        documentSubmissions++
                        if (rejectFirstDocument && documentSubmissions == 1) {
                            fixtureError().forEach { (name,value) -> put(name,value) }
                        } else {
                            val pending = Outbox(71,"document fixture",TextStatus.Pending, document = true)
                            outbox.value = pending
                            message(pending).forEach { (name,value) -> put(name,value) }
                        }
                    }
                } else if (queueSends) {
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
        if (kind == "getMe" && holdIdentity.compareAndSet(true,false)) {
            check(deferredIdentity.compareAndSet(null,answer.toString()))
        } else if (kind == "sendMessage" &&
            json["input_message_content"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "inputMessageDocument" &&
            holdDocument.compareAndSet(true,false)) {
            check(deferredDocument.compareAndSet(null,answer.toString()))
        } else events.trySend(answer.toString())
        when (kind) {
            "getOption" -> emitAuth("authorizationStateWaitTdlibParameters")
            "setTdlibParameters" -> emitAuth("authorizationStateWaitPhoneNumber")
            "setAuthenticationPhoneNumber" -> if (fullLogin) emitAuth("authorizationStateWaitCode")
            "checkAuthenticationCode" -> if (fullLogin) emitAuth(
                if (requirePassword) "authorizationStateWaitPassword" else "authorizationStateReady")
            "checkAuthenticationPassword" -> if (fullLogin) emitAuth("authorizationStateReady")
            "close" -> { emitAuth("authorizationStateClosed"); events.close() }
        }
    }
    // Wait until an event or scripted close. Timeouts belong to the test caller, not the
    // fixture's receive loop: cancellation at a timeout boundary can consume an event.
    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
    fun closeEvents() { events.close() }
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
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))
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

    @Test fun scriptedPhoneAndCodeReachChatHistoryAndOnlyExplicitSends() = verifyFullFlow(false)

    @Test fun scriptedPhoneAndCodeWithTwoFactorReachChatHistoryAndOnlyExplicitSends() = verifyFullFlow(true)

    private fun verifyFullFlow(twoFactor: Boolean) = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fake = ScriptedTd(fullLogin = true, requirePassword = twoFactor)
            val gateway = TdGateway("fixture-only",fake)
            try {
                assertEquals("1.8.71",gateway.start())
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(123,"fake-app-key")
                gateway.login.first { it == LoginStep.Phone }
                gateway.authenticate(LoginStep.Phone,"+10000000000")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code,"12345")
                if (twoFactor) {
                    gateway.login.first { it == LoginStep.Password }
                    gateway.authenticate(LoginStep.Password,"fixture-password")
                }
                gateway.login.first { it == LoginStep.Ready }
                gateway.verifiedDocumentOwner.first { it == 5L }
                assertEquals(listOf(ChatRow(42,"Fixture chat")),gateway.chats())
                gateway.open(42)
                assertEquals(listOf(TextRow(7, "fixture", false,
                    previewVersion = gateway.previewConcealment.value.version)), gateway.history(42))
                fun sends() = fake.requests.filter { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
                assertTrue(sends().isEmpty())
                val doc = LocalDocument("/fixture/chosen-video.mp4","chosen-video.mp4")
                assertTrue(sends().isEmpty())
                gateway.send(42,"  explicit text  ")
                gateway.sendDocument(42,doc)
                val queued = sends().map { it.getValue("input_message_content").jsonObject }
                assertEquals(2,queued.size)
                assertTrue(sends().all { it.getValue("chat_id").jsonPrimitive.int == 42 })
                assertEquals("  explicit text  ",queued[0].getValue("text").jsonObject.getValue("text").jsonPrimitive.content)
                assertEquals("inputMessageDocument",queued[1].getValue("@type").jsonPrimitive.content)
                val attachment = queued[1].getValue("document").jsonObject
                assertTrue(attachment.getValue("disable_content_type_detection").jsonPrimitive.boolean)
                val file = attachment.getValue("document").jsonObject
                assertEquals("inputFileLocal",file.getValue("@type").jsonPrimitive.content)
                assertEquals("/fixture/chosen-video.mp4",file.getValue("path").jsonPrimitive.content)
                assertEquals(twoFactor,fake.requests.any { it["@type"]?.jsonPrimitive?.content == "checkAuthenticationPassword" })
                gateway.leave(42)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun definiteRefusalKeepsFileForOneExplicitRetryAndPendingCopyClearsOnlyAfterTerminal() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fake = ScriptedTd(fullLogin = true, rejectFirstDocument = true)
            val gateway = TdGateway("fixture-only",fake)
            val releases = Channel<Unit>(Channel.UNLIMITED)
            var prepared = 0
            var rejected = 0
            val file = LocalDocument("/fixture/report.pdf","report.pdf",
                started = { prepared++ },
                accepted = { chat,msg -> check(chat == 42L && msg == 71L) },
                rejected = { rejected++ },
                discardCopy = { releases.trySend(Unit) },
            )
            fun sends() = fake.requests.filter { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
            try {
                loginDocumentFixture(gateway)
                val rejectedSend = assertFailsWith<DocumentNotQueuedException> { gateway.sendDocument(42,file) }
                assertFalse(rejectedSend.message.orEmpty().contains("report.pdf"))
                assertEquals(1,rejected)
                assertEquals(1,sends().size)
                assertTrue(releases.tryReceive().isFailure)
                gateway.sendDocument(42,file)
                assertEquals(2,prepared)
                assertEquals(2,sends().size)
                assertTrue(releases.tryReceive().isFailure)
                fake.resolveQueuedSend(TextStatus.Sent)
                withTimeout(4_000) { releases.receive() }
                assertTrue(releases.tryReceive().isFailure)
                assertEquals(2,sends().size)
            } finally { gateway.shutdown() }
        } }
    }

    private suspend fun loginDocumentFixture(gateway: TdGateway) {
        assertEquals("1.8.71",gateway.start())
        gateway.login.first { it == LoginStep.AppKeys }
        gateway.configure(123,"fake-app-key")
        gateway.login.first { it == LoginStep.Phone }
        gateway.authenticate(LoginStep.Phone,"+10000000000")
        gateway.login.first { it == LoginStep.Code }
        gateway.authenticate(LoginStep.Code,"12345")
        gateway.login.first { it == LoginStep.Ready }
        gateway.verifiedDocumentOwner.first { it == 5L }
    }

    @Test fun delayedOldDocumentCannotBindNewOwnersSameNumberedMessage() = runTest {
        withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(20_000) {
            val fake = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-document-owner",fake)
            val released = Channel<String>(Channel.UNLIMITED)
            val accepted = Channel<String>(Channel.UNLIMITED)
            fun document(name: String) = LocalDocument("/fixture/$name",name,
                accepted = { chat,id -> check(chat == 42L && id == 71L); accepted.trySend(name) },
                discardCopy = { released.trySend(name) })
            fun sends() = fake.requests.count { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
            try {
                loginDocumentFixture(gateway)
                val oldEpoch = gateway.authEpoch.value
                fake.deferNextDocument()
                val old = async { gateway.sendDocument(42,document("old.txt"),oldEpoch) }
                fake.awaitDeferredDocument()
                fake.emitAuth("authorizationStateClosing")
                gateway.login.first { it == LoginStep.Closed }
                gateway.authEpoch.first { it != oldEpoch }
                fake.emitAuth("authorizationStateReady")
                gateway.login.first { it == LoginStep.Ready }
                gateway.verifiedDocumentOwner.first { it == 5L }
                val newEpoch = gateway.authEpoch.value
                assertFailsWith<DocumentNotQueuedException> { gateway.sendDocument(42,document("stale.txt"),oldEpoch) }
                assertEquals(1,sends())
                gateway.sendDocument(42,document("new.txt"),newEpoch)
                assertEquals("new.txt",accepted.receive())
                fake.answerDeferredDocument()
                old.await()
                assertTrue(accepted.tryReceive().isFailure)
                assertTrue(released.tryReceive().isFailure)
                fake.resolveQueuedSend(TextStatus.Sent)
                assertEquals("new.txt",withTimeout(4_000) { released.receive() })
                assertTrue(released.tryReceive().isFailure)
                assertEquals(2,sends())
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun changedReadyIdentityAbandonsOldBoundDocumentAndIgnoresHeldTerminal() = runTest {
        withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(20_000) {
            val fake = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-document-identity",fake)
            val accepted = Channel<Pair<Long,String>>(Channel.UNLIMITED)
            val released = Channel<String>(Channel.UNLIMITED)
            fun document(name: String) = LocalDocument("/fixture/$name",name,
                acceptedOwner = { owner,chat,id ->
                    check(chat == 42L && id == 71L); accepted.trySend(owner to name)
                }, discardCopy = { released.trySend(name) })
            try {
                loginDocumentFixture(gateway)
                val oldEpoch = gateway.authEpoch.value
                gateway.sendDocument(42,document("old.txt"),oldEpoch)
                assertEquals(5L to "old.txt",accepted.receive())
                fake.deferChangedIdentity(9)
                fake.awaitDeferredIdentity()
                assertNull(gateway.verifiedDocumentOwner.value)
                // Wait for a later update from the same collector before allowing the identity reply.
                val barrier = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 43L } }
                fake.resolveQueuedSend(TextStatus.Sent)
                fake.emitContent(chatId = 43L,id = 100L,text = "barrier")
                barrier.await()
                fake.answerDeferredIdentity()
                gateway.verifiedDocumentOwner.first { it == 9L }
                assertNotEquals(oldEpoch,gateway.authEpoch.value)
                assertTrue(released.tryReceive().isFailure,"Old input must survive uncertainty")
                // Even a persisted receipt for the former user cannot bind the same numeric key.
                gateway.restoreDocument(5L,42L,71L,document("old-receipt.txt"))
                gateway.sendDocument(42,document("new.txt"),gateway.authEpoch.value)
                assertEquals(9L to "new.txt",accepted.receive())
                fake.resolveQueuedSend(TextStatus.Sent)
                assertEquals("new.txt",withTimeout(4_000) { released.receive() })
                assertTrue(released.tryReceive().isFailure)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun shutdownClosesAdmissionBeforeNativeSend() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fake = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-document-shutdown",fake)
            try {
                loginDocumentFixture(gateway)
                val epoch = gateway.authEpoch.value
                gateway.close()
                assertFailsWith<DocumentNotQueuedException> {
                    gateway.sendDocument(42,LocalDocument("/fixture/after-close.txt","after-close.txt"),epoch)
                }
                assertTrue(fake.requests.none { it["@type"]?.jsonPrimitive?.content == "sendMessage" })
            } finally { gateway.close() }
        } }
    }

    @Test fun nativeDocumentTimeoutRetainsAttemptedInputAndDoesNotSendTail() = runTest {
        withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(25_000) {
            val fake = ScriptedTd(fullLogin = true)
            val gateway = TdGateway("fixture-document-timeout",fake)
            val discarded = mutableListOf<String>()
            fun document(name: String) = LocalDocument("/fixture/$name",name, discardCopy = { discarded += name })
            val first = document("attempted.txt")
            val tail = document("untouched.txt")
            val draft = AttachmentDraft { true }
            val picker = object : DocumentChooser {
                override suspend fun choose(): LocalDocument? = first
                override suspend fun chooseMany() = listOf(first,tail)
            }
            try {
                loginDocumentFixture(gateway)
                val epoch = gateway.authEpoch.value
                draft.pick(picker)
                fake.deferNextDocument()
                draft.sendAll { gateway.sendDocument(42,it,epoch) }
                assertEquals(listOf(AttachmentSubmission.Uncertain,AttachmentSubmission.Ready),draft.entries.map { it.submission })
                assertFalse(draft.canSend)
                draft.sendAll { fail("Ambiguous send must block retries and the tail") }
                assertEquals(1,fake.requests.count { it["@type"]?.jsonPrimitive?.content == "sendMessage" })
                fake.answerDeferredDocument()
                draft.dispose()
                assertEquals(listOf("untouched.txt"),discarded)
            } finally { gateway.shutdown() }
        } }
    }

    @Test fun earlyTerminalAndRepeatedTerminalDoNotLoseOrReleaseTheWrongUpload() = runTest {
        val registry = DocumentUploads()
        var released = 0
        val file = LocalDocument("/fixture/report.pdf","report.pdf",discardCopy = { released++ })
        registry.complete(UploadKey(6,7))
        registry.bind(UploadKey(8,7),file)
        assertEquals(0,released)
        registry.bind(UploadKey(6,7),file)
        assertEquals(1,released)
        registry.complete(UploadKey(6,7))
        assertEquals(1,released)
        registry.complete(UploadKey(8,7))
        assertEquals(2,released)
    }

    @Test fun acceptedSendCanFailLaterWithoutLosingItsText() = verifyOutbox(TextStatus.Failed,21L)

    @Test fun pendingSendBecomesServerAcceptedAndGetsItsServerId() = verifyOutbox(TextStatus.Sent,22L)

    private fun verifyOutbox(result: TextStatus, finalId: Long) = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = ScriptedTd(queueSends = true, fullLogin = true)
            val gateway = TdGateway("fixture-outbox", native, GhostModeController(GhostModeConfig.Normal))
            val exactText = "  line one\n    line two  "
            val snapshots = Channel<List<TextRow>>(Channel.UNLIMITED)
            try {
                suspend fun nextSnapshot(label: String) =
                    withTimeoutOrNull(4_000) { snapshots.receive() } ?: fail("No history snapshot after $label")
                // The native GetOption response can precede its asynchronous
                // WaitTdlibParameters update. Sending before login is not a
                // valid TDLib outbox scenario: account resets can legitimately
                // invalidate an in-flight history snapshot. Finish real auth.
                assertEquals("1.8.71", gateway.start())
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(123, "fake-app-key")
                gateway.login.first { it == LoginStep.Phone }
                gateway.authenticate(LoginStep.Phone, "+10000000000")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code, "12345")
                gateway.login.first { it == LoginStep.Ready }
                // Ready precedes the asynchronous GetMe probe. The live history
                // observer also refreshes on a newly verified music identity so
                // existing audio bubbles receive their actual capability. Establish
                // that identity before subscribing to this send-only scenario;
                // do not consume/drop an extra initial snapshot as a send result.
                gateway.verifiedDocumentOwner.first { it == 5L }
                val music = gateway.telegramMusicGateway
                if (music.supported) music.identity.first {
                    it != null && it.owner == 5L && it.epoch == gateway.authEpoch.value
                }
                gateway.open(42)
                // The snapshot carries the receipt revision captured before the native read.
                // No concealed updates occur during this outbox-only scenario.
                val previewVersion = gateway.previewConcealment.value.version
                val observing = launch { gateway.observeHistory(42).collect { snapshots.send(it) } }
                try {
                    assertEquals(listOf(TextRow(7, "fixture", false, previewVersion = previewVersion)), nextSnapshot("initial load"),
                        "Initial history after authorization")
                    gateway.send(42,exactText)
                    assertEquals(listOf(TextRow(21, exactText, true, TextStatus.Pending, previewVersion = previewVersion)), nextSnapshot("TDLib enqueue"),
                        "Pending message must retain the local id and exact text before server confirmation")
                    native.resolveQueuedSend(result)
                    assertEquals(listOf(TextRow(finalId, exactText, true, result, previewVersion = previewVersion)), nextSnapshot("TDLib $result update"),
                        "Terminal update must replace the local id/status with the exact server result")
                    assertEquals(1, native.requests.count { it["@type"]?.jsonPrimitive?.content == "sendMessage" },
                        "Refreshing after server confirmation must not resend")
                } finally {
                    observing.cancelAndJoin()
                    gateway.leave(42)
                }
            } finally { gateway.shutdown() }
        } }
    }
}
