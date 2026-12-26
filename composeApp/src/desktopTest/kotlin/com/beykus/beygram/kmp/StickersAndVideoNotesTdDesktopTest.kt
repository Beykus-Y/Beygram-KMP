package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.stickers.RawMediaTransfer
import com.beykus.beygram.kmp.stickers.StickerFormatKind
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration

private class StickersAndVideoNotesTdFixture(
    private val tgsPath: String,
    private val videoNotePath: String,
) : TdLib {
    @Volatile
    var protectedChat = false
    val downloadRequests = Channel<JsonObject>(Channel.UNLIMITED)
    private val events = Channel<String>(Channel.UNLIMITED)

    private fun fileJson(id: Int, path: String, size: Int, complete: Boolean = false) = buildJsonObject {
        put("@type", "file")
        put("id", id)
        put("size", size)
        put("expected_size", size)
        put(
            "local",
            buildJsonObject {
                put("@type", "localFile")
                put("can_be_downloaded", true)
                put("is_downloading_active", !complete)
                put("is_downloading_completed", complete)
                if (complete) {
                    put("path", path)
                    put("downloaded_prefix_size", size)
                }
            }
        )
        put("remote", buildJsonObject { put("@type", "remoteFile") })
    }

    fun completeFile(id: Int, path: String, size: Int) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateFile")
                put("file", fileJson(id, path, size, complete = true))
            }.toString()
        )
    }

    fun deleteMessage(messageId: Long) {
        events.trySend(
            """{"@type":"updateDeleteMessages","@client_id":1,"chat_id":42,"message_ids":[$messageId],"is_permanent":true,"from_cache":false}"""
        )
    }

    fun completeFileWithUnknownSize(id: Int, path: String) {
        val file = buildJsonObject {
            put("@type", "file")
            put("id", id)
            put("size", 0)
            put("expected_size", 0)
            put("local", buildJsonObject {
                put("@type", "localFile")
                put("can_be_downloaded", true)
                put("is_downloading_active", false)
                put("is_downloading_completed", true)
                put("path", path)
                put("downloaded_prefix_size", 0)
            })
            put("remote", buildJsonObject { put("@type", "remoteFile") })
        }
        events.trySend(buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateFile")
            put("file", file)
        }.toString())
    }

    fun emitProtected(hasProtected: Boolean) {
        protectedChat = hasProtected
        events.trySend(buildJsonObject {
            put("@client_id", 1)
            put("@type", "updateChatHasProtectedContent")
            put("chat_id", 42L)
            put("has_protected_content", hasProtected)
        }.toString())
    }

    private fun emitAuth(type: String) {
        events.trySend(
            """{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}"""
        )
    }

    override fun createClientId() = 1

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> {
                    put("@type", "optionValueString")
                    put("value", "1.8.71")
                }
                "getChat" -> {
                    put("@type", "chat")
                    put("id", 42)
                    put("title", "Sticker Chat")
                    put("has_protected_content", protectedChat)
                    put("type", buildJsonObject { put("@type", "chatTypePrivate"); put("user_id", 42) })
                    for ((k, t) in listOf(
                        "permissions" to "chatPermissions",
                        "notification_settings" to "chatNotificationSettings",
                        "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat",
                    )) put(k, buildJsonObject { put("@type", t) })
                }
                "getChatHistory" -> {
                    put("@type", "messages")
                    put(
                        "messages",
                        buildJsonArray {
                            // 1. TGS animated sticker
                            add(
                                buildJsonObject {
                                    put("@type", "message")
                                    put("id", 10L)
                                    put("chat_id", 42L)
                                    put("can_be_saved", true)
                                    for (k in listOf("sender_id", "receiver_id")) {
                                        put(k, buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) })
                                    }
                                    put(
                                        "content",
                                        buildJsonObject {
                                            put("@type", "messageSticker")
                                            put("is_premium", false)
                                            put(
                                                "sticker",
                                                buildJsonObject {
                                                    put("@type", "sticker")
                                                    put("id", 1001L)
                                                    put("set_id", 55L)
                                                    put("width", 512)
                                                    put("height", 512)
                                                    put("emoji", "🔥")
                                                    put("format", buildJsonObject { put("@type", "stickerFormatTgs") })
                                                    put("full_type", buildJsonObject { put("@type", "stickerFullTypeRegular") })
                                                    put("sticker", fileJson(301, tgsPath, 4))
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                            // 2. WEBM sticker (should disallow raw file download while keeping thumbnail)
                            add(
                                buildJsonObject {
                                    put("@type", "message")
                                    put("id", 11L)
                                    put("chat_id", 42L)
                                    put("can_be_saved", true)
                                    for (k in listOf("sender_id", "receiver_id")) {
                                        put(k, buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) })
                                    }
                                    put(
                                        "content",
                                        buildJsonObject {
                                            put("@type", "messageSticker")
                                            put("is_premium", false)
                                            put(
                                                "sticker",
                                                buildJsonObject {
                                                    put("@type", "sticker")
                                                    put("id", 1002L)
                                                    put("set_id", 55L)
                                                    put("width", 512)
                                                    put("height", 512)
                                                    put("emoji", "🎬")
                                                    put("format", buildJsonObject { put("@type", "stickerFormatWebm") })
                                                    put("full_type", buildJsonObject { put("@type", "stickerFullTypeRegular") })
                                                    put(
                                                        "thumbnail",
                                                        buildJsonObject {
                                                            put("@type", "thumbnail")
                                                            put("format", buildJsonObject { put("@type", "thumbnailFormatWebp") })
                                                            put("width", 128)
                                                            put("height", 128)
                                                            put("file", fileJson(302, tgsPath, 4))
                                                        }
                                                    )
                                                    put("sticker", fileJson(303, tgsPath, 4))
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                            // 3. Video Note
                            add(
                                buildJsonObject {
                                    put("@type", "message")
                                    put("id", 12L)
                                    put("chat_id", 42L)
                                    put("can_be_saved", true)
                                    for (k in listOf("sender_id", "receiver_id")) {
                                        put(k, buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) })
                                    }
                                    put(
                                        "content",
                                        buildJsonObject {
                                            put("@type", "messageVideoNote")
                                            put("is_viewed", false)
                                            put("is_secret", false)
                                            put(
                                                "video_note",
                                                buildJsonObject {
                                                    put("@type", "videoNote")
                                                    put("duration", 14)
                                                    put("waveform", "")
                                                    put("length", 384)
                                                    put("video", fileJson(304, videoNotePath, 5))
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
                "downloadFile" -> {
                    val fid = json.getValue("file_id").jsonPrimitive.content.toInt()
                    val path = if (fid == 304) videoNotePath else tgsPath
                    val size = if (fid == 304) 5 else 4
                    fileJson(fid, path, size, complete = false).forEach { (k, v) -> put(k, v) }
                    downloadRequests.trySend(json)
                }
                else -> put("@type", "ok")
            }
        }
        events.trySend(answer.toString())
        if (kind == "getOption") emitAuth("authorizationStateReady")
        if (kind == "close") {
            emitAuth("authorizationStateClosed")
            events.close()
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")

    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
}

class StickersAndVideoNotesTdDesktopTest {

    @Test
    fun tdGatewayMapsStickersAndVideoNotesDownloadsSafelyAndRevokesOnDelete(): Unit = runBlocking {
        val root = Files.createTempDirectory("stickers-videonotes-td")
        val tgsFile = root.resolve("sticker.tgs")
        val vnFile = root.resolve("circle.mp4")
        val tgsBytes = byteArrayOf(1, 2, 3, 4)
        val vnBytes = byteArrayOf(5, 6, 7, 8, 9)
        Files.write(tgsFile, tgsBytes)
        Files.write(vnFile, vnBytes)

        val fixture = StickersAndVideoNotesTdFixture(tgsFile.toString(), vnFile.toString())
        val gateway = TdGateway(root.toString(), fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    val history = gateway.richMediaHistory(42L)
                    assertEquals(3, history.size)

                    // Reversed to chronological order: VideoNote(12), WebM(11), TGS(10)
                    val vnMsg = history[0]
                    val vn = assertNotNull(vnMsg.videoNote)
                    assertEquals(14, vn.durationSeconds)
                    assertEquals(384, vn.lengthPx)
                    assertFalse(vn.isViewed)
                    val vnRef = assertNotNull(vn.file)
                    assertTrue(vnRef.canDownload)

                    val webmSticker = assertNotNull(history[1].sticker)
                    assertEquals(StickerFormatKind.Webm, webmSticker.format)
                    assertFalse(assertNotNull(webmSticker.file).canDownload)
                    assertTrue(assertNotNull(webmSticker.thumbnail).canDownload)

                    val tgsSticker = assertNotNull(history[2].sticker)
                    assertEquals(StickerFormatKind.Tgs, tgsSticker.format)
                    val tgsRef = assertNotNull(tgsSticker.file)
                    assertTrue(tgsRef.canDownload)

                    // Download TGS raw bytes
                    val tgsTransfer = async {
                        gateway.transferRawMedia(tgsRef).first { it is RawMediaTransfer.Ready } as RawMediaTransfer.Ready
                    }
                    fixture.downloadRequests.receive()
                    fixture.completeFile(301, tgsFile.toString(), 4)
                    val tgsReady = tgsTransfer.await()
                    assertContentEquals(tgsBytes, tgsReady.bytes)
                    assertEquals(tgsFile.toFile().canonicalPath, tgsReady.privatePath)

                    // Download VideoNote raw media
                    val vnTransfer = async {
                        gateway.transferRawMedia(vnRef).first { it is RawMediaTransfer.Ready } as RawMediaTransfer.Ready
                    }
                    fixture.downloadRequests.receive()
                    fixture.completeFile(304, vnFile.toString(), 5)
                    val vnReady = vnTransfer.await()
                    assertEquals(vnFile.toFile().canonicalPath, vnReady.privatePath)

                    // Delete revokes access
                    val revoked = async {
                        gateway.transferRawMedia(tgsRef).first { it == RawMediaTransfer.Unavailable }
                    }
                    fixture.deleteMessage(10L)
                    assertEquals(RawMediaTransfer.Unavailable, revoked.await())
                }
            }
        } finally {
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun unknownReportedStickerSizeStillYieldsBytesAndUnprotectRestoresAccess(): Unit = runBlocking {
        val root = Files.createTempDirectory("stickers-videonotes-unknown-size")
        val tgsFile = root.resolve("sticker.tgs")
        val vnFile = root.resolve("circle.mp4")
        val tgsBytes = byteArrayOf(9, 8, 7, 6)
        val vnBytes = byteArrayOf(5, 4, 3)
        Files.write(tgsFile, tgsBytes)
        Files.write(vnFile, vnBytes)
        val fixture = StickersAndVideoNotesTdFixture(tgsFile.toString(), vnFile.toString())
        val gateway = TdGateway(root.toString(), fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }
                    val tgsRef = assertNotNull(
                        gateway.richMediaHistory(42L).first { it.sticker?.format == StickerFormatKind.Tgs }.sticker?.file
                    )
                    val transfer = async {
                        gateway.transferRawMedia(tgsRef).first { it is RawMediaTransfer.Ready } as RawMediaTransfer.Ready
                    }
                    fixture.downloadRequests.receive()
                    // TDLib reports size=0 and expected_size=0 for a small completed sticker.
                    fixture.completeFileWithUnknownSize(301, tgsFile.toString())
                    val ready = transfer.await()
                    assertContentEquals(tgsBytes, ready.bytes)
                    assertEquals(tgsFile.toFile().canonicalPath, ready.privatePath)

                    // Protected content revokes; clearing the flag restores eligibility again.
                    fixture.emitProtected(true)
                    withTimeout(4_000) {
                        while (gateway.richMediaHistory(42L).any { it.sticker?.file?.canDownload == true }) kotlinx.coroutines.delay(10)
                    }
                    fixture.emitProtected(false)
                    withTimeout(4_000) {
                        while (gateway.richMediaHistory(42L).none { it.sticker?.format == StickerFormatKind.Tgs && it.sticker.file?.canDownload == true }) {
                            kotlinx.coroutines.delay(10)
                        }
                    }
                }
            }
        } finally {
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }
}
