package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.stickers.RawMediaTransfer
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*
import kotlin.time.Duration

class ChatMediaTdDesktopTest {
    @Test fun readyIdentityChangeRejectsOldMediaAndAcceptsFreshBytesWithSameNativeId() = runBlocking {
        val root = Files.createTempDirectory("media-account-boundary")
        val previousBytes = byteArrayOf(1, 2, 3, 4)
        val currentBytes = byteArrayOf(8, 7, 6, 5)
        val previousFile = Files.write(root.resolve("previous.jpg"), previousBytes)
        val currentFile = Files.write(root.resolve("current.jpg"), currentBytes)
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(), fixture)
        try {
            withTimeout(20_000) {
                loginEngineGatewayToReady(gateway)
                fixture.awaitRequest("getMe")
                // Let the initial identity probe complete before the Ready-to-Ready event.
                delay(150)
                fixture.chatHistories[42] = mutableListOf(tdPhotoMessageJson(8, 42, 27, 4))
                val oldRef = assertNotNull(gateway.history(42).single().media?.file)
                val oldTransfer = async {
                    gateway.transferMedia(oldRef).mapNotNull { (it as? ChatMediaTransfer.Cached)?.imageBytes }.first()
                }
                fixture.awaitRequest("downloadFile")
                fixture.emitCompleteFile(27, previousFile.toString(), previousBytes.size)
                assertContentEquals(previousBytes, oldTransfer.await())
                fixture.chatHistories[43] = mutableListOf(tdMessageBase(9, 43, buildJsonObject {
                    put("@type", "messageSticker")
                    put("sticker", buildJsonObject {
                        put("@type", "sticker")
                        put("id", 1001L)
                        put("set_id", 55L)
                        put("width", 512)
                        put("height", 512)
                        put("emoji", "fixture")
                        put("format", buildJsonObject { put("@type", "stickerFormatTgs") })
                        put("full_type", buildJsonObject { put("@type", "stickerFullTypeRegular") })
                        put("sticker", tdFileJson(301, size = 4))
                    })
                }))
                val rawRef = assertNotNull(gateway.richMediaHistory(43, 20).single().sticker?.file)
                val oldRawTransfer = async {
                    gateway.transferRawMedia(rawRef).mapNotNull { (it as? RawMediaTransfer.Ready)?.bytes }.first()
                }
                fixture.awaitRequest("downloadFile", { it["file_id"]?.jsonPrimitive?.int == 301 })
                fixture.emitCompleteFile(301, previousFile.toString(), previousBytes.size)
                assertContentEquals(previousBytes, oldRawTransfer.await())
                val staleObserver = CompletableDeferred<Unit>()
                val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                    gateway.transferMedia(oldRef).collect {
                        if (it == ChatMediaTransfer.Unavailable) staleObserver.complete(Unit)
                    }
                }
                // A repeated Ready for the same identity temporarily suspends
                // access while GetMe is unanswered; it must not discard valid cache.
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                staleObserver.await()
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldRef).first())
                assertTrue(gateway.history(42).isEmpty())
                assertEquals(RawMediaTransfer.Unavailable, gateway.transferRawMedia(rawRef).first())
                assertTrue(gateway.richMediaHistory(43, 20).isEmpty())
                val sends = fixture.requestsOf("sendMessage").size
                val dismissals = fixture.requestsOf("removeNotificationGroup").size
                assertTrue(gateway.replyFromNotification(42, "fixture", 0, 0).isFailure)
                assertTrue(gateway.dismissNotificationGroup(42, 1).isFailure)
                assertEquals(sends, fixture.requestsOf("sendMessage").size)
                assertEquals(dismissals, fixture.requestsOf("removeNotificationGroup").size)
                fixture.answerDeferredGetMe()
                var restored: ByteArray? = null
                while (restored == null) {
                    restored = (gateway.transferMedia(oldRef).first { it is ChatMediaTransfer.Cached || it == ChatMediaTransfer.Unavailable } as? ChatMediaTransfer.Cached)?.imageBytes
                    if (restored == null) delay(10)
                }
                assertContentEquals(previousBytes, restored)
                assertEquals(0L, gateway.authEpoch.value)
                assertContentEquals(previousBytes,
                    gateway.transferRawMedia(rawRef).mapNotNull { (it as? RawMediaTransfer.Ready)?.bytes }.first())

                // A failed probe must not reopen the gate. A later successful
                // probe can recover it, without discarding a verified same-id cache.
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                fixture.answerDeferredGetMe(fail = true)
                delay(50)
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldRef).first())
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                fixture.answerDeferredGetMe()
                while (gateway.transferMedia(oldRef).first { it is ChatMediaTransfer.Cached || it == ChatMediaTransfer.Unavailable } !is ChatMediaTransfer.Cached) delay(10)

                fixture.deferredGetChatIds += 42L
                val staleHistory = async { gateway.history(42) }
                fixture.awaitDeferredGetChat(42)
                fixture.selfUserId = 555L
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldRef).first())
                assertTrue(gateway.history(42).isEmpty())
                assertEquals(RawMediaTransfer.Unavailable, gateway.transferRawMedia(rawRef).first())
                assertTrue(gateway.richMediaHistory(43, 20).isEmpty())
                fixture.answerDeferredGetMe()
                gateway.authEpoch.first { it == 1L }
                gateway.notificationIdentityVerified.first { it }
                staleObserver.await()
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldRef).first())
                assertEquals(RawMediaTransfer.Unavailable, gateway.transferRawMedia(rawRef).first())
                fixture.answerDeferredGetChat(42)
                assertTrue(staleHistory.await().isEmpty())
                val freshRef = assertNotNull(gateway.history(42).single().media?.file)
                assertEquals(oldRef.fileId, freshRef.fileId)
                assertTrue(freshRef.revision > oldRef.revision)
                val previousRequests = fixture.requestsOf("downloadFile").size
                val fresh = async {
                    gateway.transferMedia(freshRef).mapNotNull { (it as? ChatMediaTransfer.Cached)?.imageBytes }.first()
                }
                while (fixture.requestsOf("downloadFile").size <= previousRequests) delay(10)
                fixture.emitCompleteFile(27, currentFile.toString(), currentBytes.size)
                assertContentEquals(currentBytes, fresh.await())
                val freshRaw = assertNotNull(gateway.richMediaHistory(43, 20).single().sticker?.file)
                assertEquals(rawRef.fileId, freshRaw.fileId)
                assertTrue(freshRaw.revision > rawRef.revision)
                val previousRawRequests = fixture.requestsOf("downloadFile").count { it["file_id"]?.jsonPrimitive?.int == 301 }
                val raw = async {
                    gateway.transferRawMedia(freshRaw).mapNotNull { (it as? RawMediaTransfer.Ready)?.bytes }.first()
                }
                while (fixture.requestsOf("downloadFile").count { it["file_id"]?.jsonPrimitive?.int == 301 } <= previousRawRequests) delay(10)
                fixture.emitCompleteFile(301, currentFile.toString(), currentBytes.size)
                assertContentEquals(currentBytes, raw.await())
                assertEquals(RawMediaTransfer.Unavailable, gateway.transferRawMedia(rawRef).first())
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldRef).first())
                observer.cancelAndJoin()
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun onlyIssuedVoiceCapabilityCanYieldBoundedPrivateVoiceBytes() = runBlocking {
        val root = Files.createTempDirectory("voice-td-test")
        val media = root.resolve("original-tone.ogg")
        val compressed = checkNotNull(javaClass.getResourceAsStream("/chat-voice.ogg.b64")).use {
            java.util.Base64.getMimeDecoder().decode(it.readBytes())
        }
        Files.write(media,compressed)
        val native = TdMediaFixture(media.toString(),voiceSize=compressed.size)
        val gateway = TdGateway(root.toString(),native)
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val voice = assertNotNull(gateway.history(42).single().media?.file)
                assertEquals(ChatMediaKind.Voice,voice.kind)
                assertEquals(8L,voice.messageId)
                assertEquals(ChatMediaTransfer.Unavailable,gateway.transferMedia(voice.copy(messageId=9)).first())
                val reading = async { gateway.transferMedia(voice).first { it is ChatMediaTransfer.Cached } }
                val request = native.downloads.receive()
                assertEquals(VOICE_LIMIT+1,request.getValue("limit").jsonPrimitive.int)
                native.complete()
                val cached = assertIs<ChatMediaTransfer.Cached>(reading.await())
                assertNull(cached.imageBytes)
                assertContentEquals(compressed,cached.voiceBytes)
                assertTrue(gateway.validateVoice(voice))
                gateway.reportVoiceStarted(voice)
                gateway.reportVoiceStarted(voice)
                assertEquals(1,native.marks)
                val observing = async { gateway.transferMedia(voice).first { it == ChatMediaTransfer.Unavailable } }
                native.downloads.receive()
                native.protected=true
                assertFalse(assertNotNull(gateway.history(42).single().media?.file).canDownload)
                assertEquals(ChatMediaTransfer.Unavailable,observing.await())
                assertFalse(gateway.validateVoice(voice))
                native.protected=false
                val fresh = assertNotNull(gateway.history(42).single().media?.file)
                assertNotEquals(voice.revision,fresh.revision)
                assertTrue(gateway.validateVoice(fresh))
                assertFalse(gateway.validateVoice(voice))
                assertEquals(ChatMediaTransfer.Unavailable,gateway.transferMedia(voice).first())
                gateway.reportVoiceStarted(fresh)
                assertEquals(1,native.marks)
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            root.toFile().deleteRecursively()
        }
    }


    @Test fun nonPermanentAccessLossRejectsLateNativeFileCompletion() = runBlocking {
        val root = Files.createTempDirectory("media-td-revocation")
        val file = root.resolve("only-test-data.jpg")
        Files.write(file,byteArrayOf(11,12,13,14))
        val fixture = TdMediaFixture(file.toString())
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val ref = assertNotNull(gateway.history(42).single().media?.file)
                val output = async { gateway.transferMedia(ref).first { it !is ChatMediaTransfer.Downloading } }
                fixture.downloads.receive()
                fixture.delete(permanent = false)
                fixture.complete()
                assertEquals(ChatMediaTransfer.Unavailable,output.await())
                assertEquals(ChatMediaTransfer.Unavailable,gateway.transferMedia(ref).first())
                assertTrue(gateway.history(42).isEmpty()) // Non-cache inaccessibility hides stale text as well as media.
                assertTrue(fixture.downloads.tryReceive().isFailure)
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            root.toFile().deleteRecursively()
        }
    }
    @Test fun actualWrapperMapsPhotoAndReadsACompletedFileAfterNativeUpdate() = runBlocking {
        val root = Files.createTempDirectory("media-td-test")
        val file = root.resolve("fixture.jpg")
        val bytes = byteArrayOf(10,20,30,40)
        Files.write(file,bytes)
        val fixture = TdMediaFixture(file.toString())
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(12_000) {
                assertEquals("1.8.71",gateway.start())
                gateway.login.first { it == LoginStep.Ready }
                val message = gateway.history(42).single()
                assertEquals("Photo caption",message.body)
                val asset = assertNotNull(message.media?.file)
                assertEquals(ChatMediaKind.Photo,asset.kind)
                assertEquals(27,asset.fileId)
                assertTrue(asset.canDownload)
                val transfer = async {
                    gateway.transferMedia(asset).mapNotNull { (it as? ChatMediaTransfer.Cached)?.imageBytes }.first()
                }
                val request = fixture.downloads.receive()
                assertEquals(27, request.getValue("file_id").jsonPrimitive.int)
                assertEquals(8*1024*1024+1,request.getValue("limit").jsonPrimitive.int)
                assertTrue(request["synchronous"] == null || !request.getValue("synchronous").jsonPrimitive.boolean)
                fixture.complete()
                assertContentEquals(bytes,transfer.await())
                val revoked = async(start = CoroutineStart.UNDISPATCHED) {
                    gateway.transferMedia(asset).first { it == ChatMediaTransfer.Unavailable }
                }
                fixture.delete(permanent = true)
                assertEquals(ChatMediaTransfer.Unavailable,revoked.await())
                assertTrue(gateway.history(42).isEmpty())
                fixture.messageId = 9
                fixture.protected = true
                val blocked = assertNotNull(gateway.history(42).single().media?.file)
                assertFalse(blocked.canDownload)
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(blocked).first())
                assertTrue(fixture.downloads.tryReceive().isFailure)
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            root.toFile().deleteRecursively()
        }
    }
}
private class TdMediaFixture(private val path: String, private val voiceSize: Int? = null) : TdLib {
    @Volatile var protected = false
    val downloads = Channel<JsonObject>(Channel.UNLIMITED)
    private val events = Channel<String>(Channel.UNLIMITED)
    override fun createClientId() = 1
    private fun file(complete: Boolean = false) = buildJsonObject {
        put("@type","file"); put("id",27); put("size",voiceSize ?: 4); put("expected_size",voiceSize ?: 4)
        put("local",buildJsonObject {
            put("@type","localFile"); put("can_be_downloaded",true)
            put("is_downloading_active",!complete); put("is_downloading_completed",complete)
            if (complete) { put("path",path); put("downloaded_prefix_size",voiceSize ?: 4) }
        })
        put("remote",buildJsonObject { put("@type","remoteFile") })
    }
    @Volatile var messageId = 8
    @Volatile var marks = 0
    private fun message() = buildJsonObject {
        put("@type","message"); put("id",messageId); put("chat_id",42); put("can_be_saved",true)
        for (k in listOf("sender_id","receiver_id")) put(k,buildJsonObject {
            put("@type","messageSenderUser");put("user_id",9)
        })
        put("content",buildJsonObject {
            if (voiceSize != null) {
                put("@type","messageVoiceNote")
                put("voice_note",buildJsonObject {
                    put("@type","voiceNote"); put("duration",5); put("mime_type","audio/ogg"); put("voice",file())
                })
            } else {
            put("@type","messagePhoto")
            put("photo",buildJsonObject {
                put("@type","photo")
                put("sizes",buildJsonArray { add(buildJsonObject {
                    put("@type","photoSize"); put("type","m");put("width",120);put("height",80);put("photo",file())
                }) })
            })
            }
            put("caption",buildJsonObject { put("@type","formattedText");put("text","Photo caption") })
        })
    }
    fun complete() {
        events.trySend(buildJsonObject { put("@type","updateFile"); put("@client_id",1); put("file",file(true)) }.toString())
    }
    fun delete(permanent: Boolean) {
        events.trySend("""{"@type":"updateDeleteMessages","@client_id":1,"chat_id":42,"message_ids":[8],"is_permanent":$permanent,"from_cache":false}""")
    }
    private fun authorization(type: String) {
        events.trySend("""{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}""")
    }
    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id",clientId)
            json["@extra"]?.let { put("@extra",it) }
            when (kind) {
                "getOption" -> { put("@type","optionValueString"); put("value","1.8.71") }
                "getChat" -> {
                    put("@type","chat"); put("id",42); put("title","Photo fixture")
                    put("has_protected_content",protected)
                    put("type",buildJsonObject { put("@type","chatTypePrivate"); put("user_id",42) })
                    for ((key,type) in listOf("permissions" to "chatPermissions",
                        "notification_settings" to "chatNotificationSettings", "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat")) put(key,buildJsonObject { put("@type",type) })
                }
                "getChatHistory" -> {
                    put("@type","messages"); put("messages",buildJsonArray { add(message()) })
                }
                "getMessage" -> message().forEach { (key,value) -> put(key,value) }
                "openMessageContent" -> { marks++; put("@type","ok") }
                "downloadFile" -> {
                    file().forEach { (key,value) -> put(key,value) };downloads.trySend(json)
                }
                else -> put("@type","ok")
            }
        }
        events.trySend(answer.toString())
        if (kind == "getOption") authorization("authorizationStateReady")
        if (kind == "close") { authorization("authorizationStateClosed"); events.close() }
    }
    override suspend fun receive(timeout: Duration) =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")
    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) = Unit
}
