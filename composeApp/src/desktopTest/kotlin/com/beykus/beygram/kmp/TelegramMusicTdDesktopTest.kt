package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

class TelegramMusicTdDesktopTest {
    private fun audioMessage(id: Long, chat: Long, file: Int, size: Int, path: String = "",
                             fileName: String = "tone.wav", mimeType: String = "audio/wav") =
        tdMessageBase(id,chat,buildJsonObject {
            put("@type","messageAudio")
            put("audio",buildJsonObject {
                put("@type","audio"); put("duration",4); put("title","Synthetic tone")
                put("performer","Fixture"); put("file_name",fileName); put("mime_type",mimeType)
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

    @Test fun exactPreparedNativeGrantSuppliesArtworkWithoutExtraFileRequests() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-artwork")
        val fixture = EngineTdFixture()
        // Synthetic ID3-only file: the native request/permission path is real;
        // the deck accepts it as a fixture, not evidence of audible MP3 decoding.
        val bytes = embeddedId3Fixture(syntheticArtworkPng())
        val path = Files.write(root.resolve("tag.mp3"),bytes).toString()
        val gateway = TdGateway(root.toString(),fixture)
        val deck = ArtworkFixtureDeck()
        val session = MusicSession(deck,this)
        try {
            withTimeout(12_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                source.owner.first { it == 99L }
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                fixture.chatHistories[42] = mutableListOf(audioMessage(8,42,27,bytes.size,path,"tag.mp3","audio/mpeg"))
                fixture.emitCompleteFile(27,path,bytes.size)
                val beforeFiles = fixture.requestsOf("getFile").size
                val beforeDownloads = fixture.requestsOf("downloadFile").size
                val origin = TelegramMusicOrigin(99,42,8)
                val track = assertNotNull(source.resolve(origin))
                assertEquals(beforeFiles,fixture.requestsOf("getFile").size)
                assertEquals(beforeDownloads,fixture.requestsOf("downloadFile").size)
                assertNull(session.embeddedArtwork)
                session.playQueue(listOf(track.queueTrack()))
                while (session.embeddedArtwork == null && session.error.isEmpty()) delay(10)
                assertEquals("",session.error)
                assertSyntheticCover(assertNotNull(session.embeddedArtwork))
                assertEquals(1,deck.loads)
                assertEquals(beforeFiles + 1,fixture.requestsOf("getFile").size)
                assertEquals(beforeDownloads,fixture.requestsOf("downloadFile").size)
                fixture.emitChatHasProtectedContent(42,true)
                while (track.allowed()) delay(10)
                assertNull(session.embeddedArtwork)
                assertFalse(session.enforceTelegramMusicAuthority())
                assertFalse(deck.playing)
                assertNull(track.prepare())
                assertEquals(beforeFiles + 1,fixture.requestsOf("getFile").size)
            }
        } finally {
            session.stop()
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

    @Test fun audioSearchPaginatesOnlyVerifiedMetadataAndInvalidatesOnPrivacyChange() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-search")
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                val good = audioMessage(8,42,27,100)
                val next = audioMessage(9,42,28,100)
                val secret = audioMessage(10,43,29,100)
                val protected = audioMessage(11,44,30,100)
                val expiry = audioMessage(12,45,31,100)
                // Raw search may be stale in either direction. A timer in either snapshot denies.
                val freshTimer = audioMessage(13,42,32,100)
                val rawTimer = audioMessage(14,42,33,100)
                val negativeTimer = audioMessage(15,42,34,100)
                val freshTimerValue = JsonObject(freshTimer + ("auto_delete_in" to JsonPrimitive(15.0)))
                val rawTimerValue = JsonObject(rawTimer + ("self_destruct_in" to JsonPrimitive(5.0)))
                val negativeTimerValue = JsonObject(negativeTimer + ("self_destruct_in" to JsonPrimitive(-1.0)))
                fixture.chatSecret.add(43)
                fixture.chatProtected.add(44)
                fixture.chatAutoDelete[45] = 3600
                fixture.chatHistories[42] = mutableListOf(good,next,freshTimerValue,rawTimer,negativeTimerValue)
                fixture.chatHistories[43] = mutableListOf(secret)
                fixture.chatHistories[44] = mutableListOf(protected)
                fixture.chatHistories[45] = mutableListOf(expiry)
                fixture.musicSearchPages["tone" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(good,secret,protected,expiry,freshTimer,rawTimerValue,negativeTimer),"cursor")
                fixture.musicSearchPages["tone" to "cursor"] = EngineTdFixture.MusicSearchFixturePage(listOf(good,next))
                assertNull(source.openLibrarySearch("",identity))
                assertNull(source.openLibrarySearch("tone",identity.copy(owner=100)))
                val search = assertNotNull(source.openLibrarySearch(" tone ",identity))
                val first = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext())
                assertEquals(listOf(TelegramMusicOrigin(99,42,8)),first.rows.map { it.origin })
                assertTrue(first.hasMore)
                val row = first.rows.single()
                assertEquals("Synthetic tone",row.metadata.title)
                assertFalse(search.validRow(TelegramMusicLibraryRow(row.origin,row.metadata)))
                assertTrue(search.validRow(row))
                val request = fixture.requestsOf("searchMessages").single()
                assertEquals("searchMessagesFilterAudio",(request["filter"] as JsonObject)["@type"]?.jsonPrimitive?.content)
                assertEquals(TELEGRAM_LIBRARY_PAGE_SIZE,request["limit"]?.jsonPrimitive?.int)
                val second = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext())
                assertEquals(listOf(TelegramMusicOrigin(99,42,9)),second.rows.map { it.origin })
                assertFalse(second.hasMore)
                assertEquals("cursor",fixture.requestsOf("searchMessages").last()["offset"]?.jsonPrimitive?.content)
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                assertFalse(fixture.requestsOf("getMessage").any { it["message_id"]?.jsonPrimitive?.long == 14L })
                assertEquals(TelegramMusicLookup.Denied,source.inspect(TelegramMusicOrigin(99,42,13),identity))
                assertEquals(TelegramMusicLookup.Denied,source.inspect(TelegramMusicOrigin(99,42,15),identity))
                // Metadata must not make a chat audio click grant available.
                val notGranted = com.beykus.beygram.kmp.ui.UiMediaRef(42,27,
                    com.beykus.beygram.kmp.ui.UiMediaKind.Audio,100L,0,0,true,8,musicProbe=identity.probe)
                assertFalse(source.validClick(identity,notGranted))
                // Explicit selection still requires the existing fresh inspected authority.
                val explicit = assertIs<TelegramMusicLookup.Found>(source.inspect(row.origin,identity)).track
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                // A late duplicate UpdateNewMessage with a message timer revokes the existing
                // row and grant even though this chat's TTL is still zero.
                val timed = JsonObject(good + ("auto_delete_in" to JsonPrimitive(7.0)))
                fixture.chatHistories[42] = mutableListOf(timed,next,freshTimerValue,rawTimer,negativeTimerValue)
                // Observe invalidation without a scheduling delay that might hide
                // a grant which was revoked only after the validity signal.
                val allowedWhenSearchInvalidated = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    search.validity.first { !it }
                    explicit.allowed()
                }
                fixture.emitUpdate(buildJsonObject { put("@type","updateNewMessage"); put("message",timed) })
                assertFalse(allowedWhenSearchInvalidated.await())
                search.validity.first { !it }
                assertFalse(search.validRow(row))
                assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
                assertFalse(explicit.allowed())
                assertNull(explicit.prepare())
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                search.close()
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun freshChatDenialRetractsEarlierAndConcurrentRowsWithoutNativeUpdate() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-search-denial")
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                val a = audioMessage(101,42,27,100)
                val b = audioMessage(102,42,28,100)
                val c = audioMessage(103,46,29,100)
                fixture.chatHistories[42] = mutableListOf(a,b)
                fixture.chatHistories[46] = mutableListOf(c)
                fixture.musicSearchPages["earlier" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(a),"next")
                fixture.musicSearchPages["earlier" to "next"] = EngineTdFixture.MusicSearchFixturePage(listOf(b))
                val search = assertNotNull(source.openLibrarySearch("earlier",identity))
                val earlier = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext()).rows.single()
                val track = assertIs<TelegramMusicLookup.Found>(source.inspect(earlier.origin,identity)).track
                assertTrue(track.allowed())
                fixture.chatProtected.add(42) // Fresh GetChat learns denial before any update.
                assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
                assertFalse(search.validRow(earlier))
                assertFalse(track.allowed())
                assertNull(track.prepare())
                fixture.chatProtected.remove(42)
                val before = fixture.requestsOf("getMessage").size
                fixture.musicSearchPages["parallel" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(a,b,c))
                val parallel = assertNotNull(source.openLibrarySearch("parallel",identity))
                fixture.deferredGetChatIds.add(42)
                val pending = async { parallel.loadNext() }
                fixture.awaitDeferredGetChat(42)
                // Let the other same-chat candidate get a fresh positive answer before
                // the held candidate discovers a contradictory protected chat.
                while (fixture.requestsOf("getMessage").drop(before).none {
                    it["chat_id"]?.jsonPrimitive?.long == 42L
                }) delay(10)
                fixture.answerDeferredGetChat(42,JsonObject(fixture.chatJson(42) + ("has_protected_content" to JsonPrimitive(true))))
                val page = assertIs<TelegramMusicLibraryResult.Page>(pending.await())
                assertEquals(listOf(TelegramMusicOrigin(99,46,103)),page.rows.map { it.origin })
                assertTrue(parallel.validRow(page.rows.single()))
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                parallel.close()
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun freshDenialFromOtherSecureCallerRetractsRowsIncludingRepeatedRestoreDenial() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-search-crosscaller")
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(),fixture)
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = false
            override suspend fun load(media: MusicMedia) { error("Denied restore must not load") }
            override fun resume() { error("Denied restore must not resume") }
            override fun pause() {}
            override fun clear() {}
            override fun snapshot() = DeckState(0L,0L,false)
        }
        val playback = MusicSession(deck,this)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                val a = audioMessage(201,42,27,100)
                val b = audioMessage(202,42,28,100)
                fixture.chatHistories[42] = mutableListOf(a,b)
                fixture.musicSearchPages["tone" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(a))
                val search = assertNotNull(source.openLibrarySearch("tone",identity))
                val row = assertIs<TelegramMusicLibraryResult.Page>(search.loadNext()).rows.single()
                val explicit = assertIs<TelegramMusicLookup.Found>(source.inspect(row.origin,identity)).track
                assertTrue(explicit.allowed())
                val receipts = assertNotNull(source.denialReceipts)
                val previousReceipt = receipts.first().sequence
                val allowedWhenDenied = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    receipts.first { it.sequence > previousReceipt }
                    explicit.allowed()
                }
                fixture.chatProtected.add(42) // No native privacy update.
                val other = TelegramMusicOrigin(99,42,202)
                assertEquals(TelegramMusicLookup.Denied,source.inspect(other,identity))
                assertFalse(allowedWhenDenied.await())
                assertFalse(explicit.allowed())
                assertFalse(search.validRow(row))
                search.validity.first { !it }
                assertEquals(TelegramMusicLibraryResult.Invalidated,search.loadNext())
                search.close()

                // A fresh search begins after the prior denial sequence and may accept
                // clean fresh facts. Repeating the exact same scoped denial through
                // startup restore must advance the proof even if denials is a Set.
                fixture.chatProtected.remove(42)
                val reopened = assertNotNull(source.openLibrarySearch("tone",identity))
                val current = assertIs<TelegramMusicLibraryResult.Page>(reopened.loadNext()).rows.single()
                assertTrue(reopened.validRow(current))
                fixture.chatProtected.add(42)
                assertFalse(restoreTelegramMusic(SavedTelegramMusicSession(99,listOf(other),0,0,false,
                    PlaybackRepeatMode.Off),playback,source) { true })
                assertFalse(reopened.validRow(current))
                reopened.validity.first { !it }
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                reopened.close()
            }
        } finally {
            playback.stop()
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun recentOriginsUseSharedMetadataProofAndNeverSearchOrDownloadUntilExplicitSelection() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-recent-source")
        val fixture = EngineTdFixture()
        val gateway = TdGateway(root.toString(),fixture)
        try {
            withTimeout(30_000) {
                loginEngineGatewayToReady(gateway)
                val source = gateway.telegramMusicGateway
                val identity = source.identity.first { it?.owner == 99L }!!
                fixture.emitConnectionState("connectionStateReady")
                source.connected.first { it }
                val good = audioMessage(301,42,27,100)
                val second = audioMessage(302,46,28,100)
                val secret = audioMessage(303,43,29,100)
                val protected = audioMessage(304,44,30,100)
                val timer = JsonObject(audioMessage(305,45,31,100) + ("auto_delete_in" to JsonPrimitive(5.0)))
                fixture.chatHistories[42] = mutableListOf(good,audioMessage(306,42,32,100))
                fixture.chatHistories[46] = mutableListOf(second)
                fixture.chatHistories[43] = mutableListOf(secret)
                fixture.chatHistories[44] = mutableListOf(protected)
                fixture.chatHistories[45] = mutableListOf(timer)
                fixture.chatSecret.add(43)
                fixture.chatProtected.add(44)
                val allowedA = TelegramMusicOrigin(99,42,301)
                val allowedB = TelegramMusicOrigin(99,46,302)
                val origins = listOf(allowedB,TelegramMusicOrigin(99,43,303),
                    allowedA,TelegramMusicOrigin(99,44,304),TelegramMusicOrigin(99,45,305))
                assertNull(source.openRecentLibrary(origins + allowedA.copy(owner=100),identity))
                assertNull(source.openRecentLibrary(origins + allowedA,identity))
                assertNull(source.openRecentLibrary(origins,identity.copy(owner=100)))
                val recent = assertNotNull(source.openRecentLibrary(origins,identity))
                val page = assertIs<TelegramMusicLibraryResult.Page>(recent.loadNext())
                assertEquals(listOf(allowedB,allowedA),page.rows.map { it.origin })
                assertFalse(page.hasMore)
                assertTrue(fixture.requestsOf("searchMessages").isEmpty())
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                val row = page.rows.last()
                assertTrue(recent.validRow(row))
                val noGrant = com.beykus.beygram.kmp.ui.UiMediaRef(42,27,
                    com.beykus.beygram.kmp.ui.UiMediaKind.Audio,100L,0,0,true,301,musicProbe=identity.probe)
                assertFalse(source.validClick(identity,noGrant))
                val explicit = assertIs<TelegramMusicLookup.Found>(source.inspect(row.origin,identity)).track
                assertTrue(explicit.allowed())
                fixture.chatProtected.add(42) // Other caller's fresh denial, no update.
                assertEquals(TelegramMusicLookup.Denied,source.inspect(TelegramMusicOrigin(99,42,306),identity))
                assertFalse(recent.validRow(row))
                recent.validity.first { !it }
                assertFalse(explicit.allowed())
                assertNull(explicit.prepare())
                assertTrue(fixture.requestsOf("downloadFile").isEmpty())
                assertTrue(fixture.requestsOf("getFile").isEmpty())
                recent.close()
            }
        } finally {
            withTimeout(4_000) { gateway.shutdown() }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun recentOriginStoreReopensPrivateFileWithoutPlaybackMetadataOrForeignOwner() = runBlocking {
        val root = Files.createTempDirectory("telegram-music-recent-storage")
        try {
            val storage = DesktopTelegramRecentStorage(root.resolve("recent"))
            val origin = TelegramMusicOrigin(99,42,8)
            val store = TelegramRecentStore(storage)
            assertTrue(store.record(origin,10_000L) { true })
            val reopened = TelegramRecentStore(DesktopTelegramRecentStorage(root.resolve("recent")))
            assertEquals(listOf(TelegramRecentEntry(origin,10_000L)),
                assertIs<TelegramRecentRead.Ready>(reopened.load(99) { true }).entries)
            assertTrue(assertIs<TelegramRecentRead.Ready>(reopened.load(100) { true }).entries.isEmpty())
            val raw = Files.readString(root.resolve("recent").resolve("99.json"))
            assertFalse(raw.contains("title")); assertFalse(raw.contains("artist"))
            assertFalse(raw.contains("file")); assertFalse(raw.contains("path"))
            // Simulate process death after candidate replacement but before
            // marker finalization. A fresh storage instance must recover the
            // journal, never expose the candidate as a committed listen.
            storage.writeJournal(99,raw)
            storage.write(99,raw.replace("\"message\":8","\"message\":9"))
            val afterRestart = TelegramRecentStore(DesktopTelegramRecentStorage(root.resolve("recent")))
            assertEquals(listOf(TelegramRecentEntry(origin,10_000L)),
                assertIs<TelegramRecentRead.Ready>(afterRestart.load(99) { true }).entries)
            assertNull(storage.readJournal(99))
            assertTrue(reopened.removeDenied(TelegramMusicDenial(TelegramMusicIdentity(99,1,1),42)) { true })
            assertTrue(assertIs<TelegramRecentRead.Ready>(store.load(99) { true }).entries.isEmpty())
        } finally { root.toFile().deleteRecursively() }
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
