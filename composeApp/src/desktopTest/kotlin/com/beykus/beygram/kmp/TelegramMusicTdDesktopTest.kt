package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

class TelegramMusicTdDesktopTest {
    private fun audioMessage(id: Long, chat: Long, file: Int, size: Int, path: String = "") =
        tdMessageBase(id,chat,buildJsonObject {
            put("@type","messageAudio")
            put("audio",buildJsonObject {
                put("@type","audio"); put("duration",4); put("title","Synthetic tone")
                put("performer","Fixture"); put("file_name","tone.wav"); put("mime_type","audio/wav")
                put("audio",tdFileJson(file,size,downloaded=if(path.isEmpty()) 0 else size,
                    complete=path.isNotEmpty(), path=path))
            })
            put("caption",tdFormattedText())
        })
    private fun tone(): ByteArray {
        val n = 16_000*4
        val b = java.nio.ByteBuffer.allocate(44+n*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".encodeToByteArray()); b.putInt(36+n*2); b.put("WAVEfmt ".encodeToByteArray())
        b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(16_000); b.putInt(32_000)
        b.putShort(2); b.putShort(16); b.put("data".encodeToByteArray()); b.putInt(n*2)
        repeat(n) { b.putShort((kotlin.math.sin(it * 2.0 * kotlin.math.PI * 440.0/16_000)*1800).toInt().toShort()) }
        return b.array()
    }

    @Test fun restoredTdOriginDownloadsAndDecodesOnlyOnExplicitPlayAndRevokes() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-owner")
        val fixture = EngineTdFixture()
        val wave = tone()
        val path = Files.write(root.resolve("tone.wav"),wave).toString()
        val gateway = TdGateway(root.toString(),fixture)
        val pcm = AtomicLong()
        val deck = checkNotNull(DesktopAudioDeck.open(PcmTap { samples,_,_ ->
            pcm.addAndGet(samples.count { it.toInt() != 0 }.toLong())
        }, AudioSinkProvider { PacedAudioSink() }))
        val session = MusicSession(deck,this)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                source.owner.first { it == 99L }
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,wave.size))
                val origin = TelegramMusicOrigin(99,42,8)
                val before = fixture.requestsOf("downloadFile").size
                assertTrue(restoreTelegramMusic(SavedTelegramMusicSession(99,listOf(origin),0,500,false,
                    PlaybackRepeatMode.Off),session,source) { true })
                assertFalse(session.status.playing)
                assertEquals(500L,session.status.positionMs)
                assertEquals(before,fixture.requestsOf("downloadFile").size)
                assertEquals(0L,pcm.get())
                session.toggle()
                fixture.awaitRequest("downloadFile",predicate={ it["file_id"]?.jsonPrimitive?.int == 27 })
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,wave.size,path))
                fixture.emitCompleteFile(27,path,wave.size)
                while ((!session.status.playing || pcm.get() == 0L || session.status.positionMs <= 500L) && session.error.isEmpty()) {
                    delay(30); session.tick()
                }
                assertEquals("",session.error)
                assertTrue(session.status.playing)
                assertTrue(pcm.get() > 0L)
                assertTrue(session.status.positionMs > 500L)
                fixture.emitChatHasProtectedContent(42,true)
                val track = assertNotNull(session.currentTrack?.telegramMusic)
                while (track.allowed()) delay(10)
                assertFalse(session.enforceTelegramMusicAuthority())
                assertFalse(deck.snapshot().playing)
                assertNull(source.resolve(origin))
                val queries = fixture.requestsOf("getChat").size
                assertNull(source.resolve(origin.copy(owner=100)))
                assertEquals(queries,fixture.requestsOf("getChat").size)
            }
        } finally {
            session.stop()
            deck.shutdown()
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun delayedNativeRequestsCannotCrossSameOwnerProbeOrDifferentAccount() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-probe")
        val fixture = EngineTdFixture()
        val wave = tone()
        val path = Files.write(root.resolve("tone.wav"),wave).toString()
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val initial = source.identity.first { it?.owner == 99L }!!
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,wave.size))
                val origin = TelegramMusicOrigin(99,42,8)
                val initialTrack = assertIs<TelegramMusicLookup.Found>(source.inspect(origin,initial)).track
                val oldUi = assertNotNull(gateway.history(42).single().media?.file).workspaceRef()
                assertTrue(source.validClick(initial,oldUi))

                // GetChat is already dispatched, but its delayed old-probe response cannot
                // dispatch GetMessage under the same numeric owner after duplicate Ready.
                fixture.deferredGetChatIds += 42L
                val staleChat = async { source.inspect(origin,initial) }
                fixture.awaitDeferredGetChat(42)
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                assertFalse(initialTrack.allowed())
                assertFalse(source.validClick(initial,oldUi))
                val messages = fixture.requestsOf("getMessage").size
                fixture.answerDeferredGetMe()
                val second = source.identity.first { it?.owner == 99L && it != initial }!!
                fixture.deferredGetChatIds.remove(42L)
                fixture.answerDeferredGetChat(42)
                assertEquals(TelegramMusicLookup.Unavailable,staleChat.await())
                assertEquals(messages,fixture.requestsOf("getMessage").size)
                assertFalse(initialTrack.allowed(), "Retired grants never revive for the same owner")
                assertFalse(source.validClick(second,oldUi),"Old rendered ref cannot be restamped by a new click")

                // Delay GetMessage itself across a second same-owner probe.
                fixture.deferNextGetMessage = true
                val staleMessage = async { source.inspect(origin,second) }
                while (fixture.deferredGetMessage == null) delay(10)
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                fixture.answerDeferredGetMe()
                val third = source.identity.first { it?.owner == 99L && it != second }!!
                fixture.answerDeferredGetMessage()
                assertEquals(TelegramMusicLookup.Unavailable,staleMessage.await())
                val current = assertIs<TelegramMusicLookup.Found>(source.inspect(origin,third)).track
                val currentUi = assertNotNull(gateway.history(42).single().media?.file).workspaceRef()
                assertTrue(source.validClick(third,currentUi))
                fixture.deferNextMusicDownload = true
                val staleDownload = async { current.prepare() }
                while (fixture.deferredMusicDownload == null) delay(10)
                fixture.selfUserId = 555
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                while (fixture.deferredGetMe == null) delay(10)
                assertFalse(current.allowed())
                fixture.answerDeferredGetMe()
                val different = source.identity.first { it?.owner == 555L }!!
                val fileRequests = fixture.requestsOf("getFile").size
                val cancelRequests = fixture.requestsOf("cancelDownloadFile").size
                fixture.answerDeferredMusicDownload()
                fixture.emitCompleteFile(27,path,wave.size)
                assertNull(staleDownload.await())
                assertEquals(fileRequests,fixture.requestsOf("getFile").size)
                assertEquals(cancelRequests,fixture.requestsOf("cancelDownloadFile").size)
                assertFalse(source.validClick(different,currentUi))
                assertEquals(TelegramMusicLookup.Unavailable,source.inspect(origin,different))
                assertFalse(current.allowed())
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun oldNativeSourceEventsCannotRevokeOrWakeReplacementSameIds() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-source")
        val fixture = EngineTdFixture(autoReadyOnStart=true)
        val gateway = TdGateway(root.toString(),fixture)
        val wave = tone()
        val path = Files.write(root.resolve("tone.wav"),wave).toString()
        try {
            withTimeout(30_000) {
                gateway.start()
                val source = gateway.telegramMusicGateway
                val initial = source.identity.first { it?.owner == 99L }!!
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,wave.size))
                val oldOrigin = TelegramMusicOrigin(99,42,8)
                val old = assertIs<TelegramMusicLookup.Found>(source.inspect(oldOrigin,initial)).track
                val oldClient = fixture.currentClientId
                fixture.selfUserId = 555
                fixture.emitAuth("authorizationStateClosed",oldClient)
                val fresh = source.identity.first { it?.owner == 555L }!!
                assertNotEquals(oldClient,fixture.currentClientId)
                assertFalse(old.allowed())
                val newOrigin = oldOrigin.copy(owner=555)
                val newTrack = assertIs<TelegramMusicLookup.Found>(source.inspect(newOrigin,fresh)).track
                val prepare = async { newTrack.prepare() }
                fixture.awaitRequest("downloadFile",predicate={ it["file_id"]?.jsonPrimitive?.int == 27 })
                // Old source events carry exactly the replacement chat/message/file IDs.
                // Neither a privacy denial nor an old complete file may affect the new grant.
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateChatHasProtectedContent"); put("chat_id",42); put("has_protected_content",true)
                },oldClient)
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateDeleteMessages"); put("chat_id",42)
                    put("message_ids",buildJsonArray { add(JsonPrimitive(8L)) })
                    put("is_permanent",true); put("from_cache",false)
                },oldClient)
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateFile"); put("file",tdFileJson(27,wave.size,wave.size,complete=true,path=path))
                },oldClient)
                // A subsequent current-source update gives the receiver an observable barrier.
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                assertTrue(newTrack.allowed())
                assertFalse(prepare.isCompleted)
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                assertTrue(source.denials.first().none { it.identity == fresh })
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,wave.size,path))
                fixture.emitCompleteFile(27,path,wave.size)
                assertNotNull(prepare.await())
                assertTrue(newTrack.allowed())
                assertFalse(old.allowed())
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun authoritativeMissingScheduledAndProtectedDenyWithoutDownload() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-denied")
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(20_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                val origin = TelegramMusicOrigin(99,42,8)
                val message = audioMessage(8,42,27,100)
                fixture.chatHistories[42] = mutableListOf(JsonObject(message + ("scheduling_state" to buildJsonObject {
                    put("@type","messageSchedulingStateSendAtDate"); put("send_date",1_800_000_000)
                })))
                assertEquals(TelegramMusicLookup.Denied,source.inspect(origin,identity))
                fixture.chatHistories[42] = mutableListOf(message)
                fixture.chatSecret.add(42)
                assertEquals(TelegramMusicLookup.Denied,source.inspect(origin,identity))
                fixture.chatSecret.remove(42)
                fixture.chatAutoDelete[42] = 3600
                assertEquals(TelegramMusicLookup.Denied,source.inspect(origin,identity))
                fixture.chatAutoDelete.remove(42)
                fixture.chatHistories[42] = mutableListOf()
                assertEquals(TelegramMusicLookup.Denied,source.inspect(origin,identity))
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun durableStoreRejectsCrossOwnerAndDoesNotPersistMetadata() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-storage")
        try {
            val store = TelegramMusicSessionStore(DesktopTelegramMusicStorage(root)) { 10_000 }
            val saved = SavedTelegramMusicSession(99,listOf(TelegramMusicOrigin(99,42,8)),0,500,false,
                PlaybackRepeatMode.Off)
            store.save(saved)
            val reopened = TelegramMusicSessionStore(DesktopTelegramMusicStorage(root)) { 10_001 }
            assertEquals(saved,reopened.load(99))
            assertNull(reopened.load(100))
            reopened.clear(100)
            assertEquals(saved,reopened.load(99))
            reopened.clear(99)
            assertNull(reopened.load(99))
        } finally { root.toFile().deleteRecursively() }
    }
}
