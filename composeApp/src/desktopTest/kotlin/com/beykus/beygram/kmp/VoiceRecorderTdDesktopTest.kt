package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.voicerecorder.RecordedVoiceNote
import com.beykus.beygram.kmp.voicerecorder.encodePcmToVoiceFile
import com.beykus.beygram.kmp.voicerecorder.packTdLibWaveform
import com.beykus.beygram.kmp.voicerecorder.peakAmplitude16Bit
import com.beykus.beygram.kmp.voicerecorder.unpackTdLibWaveform
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration

private class VoiceRecorderTdFixture : TdLib {
    val requests = mutableListOf<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)

    private fun emitAuth(type: String) {
        events.trySend(
            """{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}"""
        )
    }

    override fun createClientId() = 1

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json.getValue("@type").jsonPrimitive.content
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> {
                    put("@type", "optionValueString")
                    put("value", "1.8.71")
                }
                "sendMessage" -> {
                    put("@type", "message")
                    put("id", 777L)
                    put("chat_id", json.getValue("chat_id"))
                    put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 1L) })
                    put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 2L) })
                    put(
                        "content",
                        buildJsonObject {
                            put("@type", "messageText")
                            put("text", buildJsonObject { put("@type", "formattedText"); put("text", "voice") })
                        }
                    )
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

class VoiceRecorderTdDesktopTest {

    @Test
    fun waveformPackingMatchesTdLibFiveBitSpec() {
        val amps = List(50) { i -> (i + 1) * 600 }
        val packed = packTdLibWaveform(amps)
        assertEquals(63, packed.size)
        val unpacked = unpackTdLibWaveform(packed)
        assertEquals(100, unpacked.size)
        assertTrue(unpacked.last() > unpacked.first())
    }

    @Test
    fun desktopEncoderWritesValidVoiceFileFromPcmSamples() {
        val sampleRate = 48_000
        val samples = sampleRate // 1 second
        val pcm = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = (sin(2.0 * PI * 440.0 * i / sampleRate) * 16000.0).toInt().toShort()
            pcm[i * 2] = (v.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((v.toInt() ushr 8) and 0xFF).toByte()
        }
        assertTrue(peakAmplitude16Bit(pcm, pcm.size) >= 15_000)

        val dir = Files.createTempDirectory("voice-encode-test").toFile()
        try {
            val encoded = assertNotNull(encodePcmToVoiceFile(pcm, sampleRate, dir))
            assertTrue(encoded.file.isFile && encoded.file.length() > 0L)
            assertEquals("audio/ogg", encoded.mimeType)
            val bytes = encoded.file.readBytes()
            assertEquals("OggS", bytes.copyOfRange(0, 4).decodeToString())
            assertEquals("OpusHead", bytes.copyOfRange(28, 36).decodeToString())
            val decoder = io.github.jaredmdobson.concentus.OpusDecoder(48_000, 1)
            var cursor = 0
            var page = 0
            var nonZero = false
            var lastGranule = 0L
            var preSkip = 0
            while (cursor < bytes.size) {
                val buf = java.nio.ByteBuffer.wrap(bytes, cursor, bytes.size - cursor).slice().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                assertEquals(page, buf.getInt(18))
                lastGranule = buf.getLong(6)
                val count = buf.get(26).toInt() and 255
                val size = (0 until count).sumOf { buf.get(27 + it).toInt() and 255 }
                val start = cursor + 27 + count
                if (page == 0) preSkip = buf.getShort(27 + count + 10).toInt() and 65535
                if (page >= 2) {
                    val decoded = ShortArray(960)
                    assertEquals(960, decoder.decode(bytes, start, size, decoded, 0, decoded.size, false))
                    if (decoded.any { it.toInt() != 0 }) nonZero = true
                }
                cursor = start + size
                if (cursor == bytes.size) assertEquals(4, buf.get(5).toInt())
                page++
            }
            assertTrue(nonZero)
            assertEquals(samples.toLong(), lastGranule - preSkip)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tdGatewaySendsInputMessageVoiceNoteWithDurationAndWaveform(): Unit = runBlocking {
        val fixture = VoiceRecorderTdFixture()
        val root = Files.createTempDirectory("voice-send-fixture").toFile()
        val gateway = TdGateway(root.absolutePath, fixture)
        val tempFile = assertNotNull(encodePcmToVoiceFile(ByteArray(48_000 * 2), 48_000, root.resolve("voice-routes/42/voice-drafts"))).file
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    val waveform = packTdLibWaveform(listOf(1000, 12000, 30000, 4000))
                    val note = RecordedVoiceNote(
                        path = tempFile.absolutePath,
                        durationSeconds = 4,
                        waveform = waveform,
                    )
                    assertTrue(gateway.sendVoiceNote(43L, note).isFailure)
                    val other = Files.createTempFile("foreign-voice", ".ogg").toFile()
                    try {
                        tempFile.copyTo(other, overwrite = true)
                        assertTrue(gateway.sendVoiceNote(42L, note.copy(path = other.absolutePath)).isFailure)
                        assertTrue(fixture.requests.none { it["@type"]?.jsonPrimitive?.content == "sendMessage" })
                    } finally { other.delete() }
                    gateway.sendVoiceNote(42L, note, caption = "Voice caption").getOrThrow()

                    assertTrue(!tempFile.exists()) // fixture replied with an immediately terminal Message
                    val req = fixture.requests.last { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
                    assertEquals(42, req.getValue("chat_id").jsonPrimitive.int)
                    val content = req.getValue("input_message_content").jsonObject
                    assertEquals("inputMessageVoiceNote", content.getValue("@type").jsonPrimitive.content)
                    val vn = content.getValue("voice_note").jsonObject
                    assertEquals(4, vn.getValue("duration").jsonPrimitive.int)
                    assertEquals(tempFile.absolutePath, vn.getValue("voice_note").jsonObject.getValue("path").jsonPrimitive.content)
                }
            }
        } finally {
            gateway.shutdown()
            root.deleteRecursively()
        }
    }
}
