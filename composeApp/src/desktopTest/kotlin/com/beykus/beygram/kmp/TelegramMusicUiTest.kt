package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class TelegramMusicUiTest {
    // Use the same public chat entry point as App. The design-ui module owns
    // its internal WorkspaceMediaBubble, which is reached through UiMessage.
    @Composable private fun AudioChat(messages: List<UiMessage>) {
        ChatWorkspace(
            state = ChatWorkspaceState(chats=listOf(UiChat(42,"Audio fixture chat")),
                selectedChatId=42,messages=messages,sendEnabled=false),
            actions = ChatWorkspaceActions(openChat={},closeChat={},sendMessage={ _,_ ->
                error("Audio fixture must not send a message")
            }),
        )
    }

    @Test fun audioBubbleExplicitPlayUsesMusicSessionAndNeverAutoplays() = runDesktopComposeUiTest(430,620) {
        val ownerState = MutableStateFlow<Long?>(99)
        var resolves = 0
        var prepares = 0
        var loads = 0
        var resumes = 0
        val gateway = object : TelegramMusicGateway {
            override val supported = true
            override val identity = ownerState.map { it?.let { TelegramMusicIdentity(it,0,1) } }
            override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
            override val connected = MutableStateFlow(true)
            override val authorityChanges = ownerState.map { Unit }
            override fun currentIdentity() = ownerState.value?.let { TelegramMusicIdentity(it,0,1) }
            override fun validClick(identity: TelegramMusicIdentity,ref: UiMediaRef) = currentIdentity()==identity && ref.musicProbe==identity.probe
            override fun connectedNow() = connected.value
            override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup {
                resolves++
                if (origin != TelegramMusicOrigin(99,42,8) || identity != currentIdentity()) return TelegramMusicLookup.Unavailable
                return TelegramMusicLookup.Found(TelegramMusicTrack(origin,27,"Synthetic fixture","Fixture",4000L,
                    { ownerState.value == 99L },{ prepares++; MusicMedia.Local("synthetic-fixture.wav") }))
            }
        }
        val storage = object : TelegramMusicStorage {
            override suspend fun read(owner: Long): String? = null
            override suspend fun write(owner: Long,value: String) {}
            override suspend fun clear(owner: Long) {}
        }
        val deck = object : MusicDeck {
            private var playing = false
            override val supportsCatalogStreams = false
            override suspend fun load(media: MusicMedia) { loads++ }
            override fun resume() { resumes++; playing = true }
            override fun pause() { playing = false }
            override fun clear() { playing = false }
            override fun snapshot() = DeckState(1000L,4000L,playing)
        }
        setContent {
            val scope = rememberCoroutineScope()
            val session = remember { MusicSession(deck,scope) }
            val action = rememberTelegramMusicAction(session,gateway,storage)
            BeyGramTheme {
                CompositionLocalProvider(LocalTelegramMusicAction provides action,
                    LocalChatMediaLoader provides UiMediaLoader { flowOf(UiMediaState.Unavailable) }) {
                    AudioChat(listOf(
                        UiMessage(8,"",false,media=UiChatMedia(UiMediaKind.Audio,
                            UiMediaRef(42,27,UiMediaKind.Audio,3200L,0,0,true,8,musicProbe=1),
                            null,"Synthetic fixture",4)),
                        UiMessage(9,"",false,media=UiChatMedia(UiMediaKind.Audio,
                            UiMediaRef(42,28,UiMediaKind.Audio,3200L,0,0,false,9),
                            null,"Unavailable",4)),
                    ))
                }
            }
        }
        waitUntil(timeoutMillis=4_000) { onAllNodesWithTag("telegramAudioPlay-8").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Synthetic fixture").assertIsDisplayed()
        onNodeWithText("Unavailable").assertIsDisplayed()
        onNodeWithTag("telegramAudioPlay-9").assertDoesNotExist()
        runOnIdle { assertEquals(0,resolves); assertEquals(0,prepares); assertEquals(0,loads); assertEquals(0,resumes) }
        onNodeWithTag("telegramAudioPlay-8").performClick()
        waitUntil(timeoutMillis=4_000) { resumes == 1 }
        runOnIdle { assertEquals(1,resolves); assertEquals(1,prepares); assertEquals(1,loads); assertTrue(deck.snapshot().playing) }
        runOnIdle { ownerState.value = null }
        waitUntil(timeoutMillis=4_000) { !deck.snapshot().playing }
        onNodeWithTag("telegramAudioPlay-8").assertDoesNotExist()
    }
    @Test fun telegramCatalogSearchIsDefaultAndPlaysOnlyExplicitVerifiedSelection() = runDesktopComposeUiTest(430,760) {
        val token = TelegramMusicIdentity(99,0,1)
        val ownerState = MutableStateFlow<TelegramMusicIdentity?>(token)
        val opened = mutableListOf<String>()
        val origin = TelegramMusicOrigin(99,42,8)
        var denySelection = true
        var resolves = 0
        var prepares = 0
        var resumes = 0
        val gateway = object : TelegramMusicGateway {
            override val supported = true
            override val librarySupported = true
            override val identity = ownerState
            override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
            override val connected = MutableStateFlow(true)
            override val authorityChanges = ownerState.map { Unit }
            override fun currentIdentity() = ownerState.value
            override fun validClick(identity: TelegramMusicIdentity,ref: UiMediaRef) = false
            override fun connectedNow() = connected.value
            override suspend fun openLibrarySearch(query: String,identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? {
                opened.add(query)
                return OwnedTelegramMusicLibrarySearch(identity,query,{ ownerState.value == identity },
                    ownerState.map { it == identity },
                    fetch = { _,_ -> TelegramMusicLibraryRawPage(if (query == "tone") listOf(origin) else emptyList(),"") },
                    validate = { _,_ -> TelegramMusicLibraryValidation.Found(TelegramMusicLibraryMetadata(27,"Synthetic library tone","Fixture",4000)) })
            }
            override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup {
                resolves++
                if (denySelection || identity != token || ownerState.value != token) return TelegramMusicLookup.Denied
                return TelegramMusicLookup.Found(TelegramMusicTrack(origin,27,"Synthetic library tone","Fixture",4000L,
                    { ownerState.value == token },{ prepares++; MusicMedia.Local("synthetic-fixture.wav") }))
            }
        }
        val storage = object : TelegramMusicStorage {
            override suspend fun read(owner: Long): String? = null
            override suspend fun write(owner: Long,value: String) {}
            override suspend fun clear(owner: Long) {}
        }
        val deck = object : MusicDeck {
            private var playing = false
            override val supportsCatalogStreams = false
            override suspend fun load(media: MusicMedia) {}
            override fun resume() { resumes++; playing = true }
            override fun pause() { playing = false }
            override fun clear() { playing = false }
            override fun snapshot() = DeckState(1000L,4000L,playing)
        }
        setContent {
            val scope = rememberCoroutineScope()
            val session = remember { MusicSession(deck,scope) }
            val actions = rememberTelegramMusicActions(session,gateway,storage)
            BeyGramTheme {
                CompositionLocalProvider(LocalTelegramMusicLibrary provides TelegramMusicLibraryBinding(gateway,actions?.playLibrary),
                    LocalCompactMusicLayout provides true) {
                    MusicCatalogPanel(session)
                }
            }
        }
        onNodeWithTag("musicTabTelegram").assertIsSelected()
        onNodeWithTag("telegramMusicQuery").assertIsDisplayed()
        runOnIdle { assertTrue(opened.isEmpty()); assertEquals(0,resolves); assertEquals(0,prepares) }
        onNodeWithTag("telegramMusicQuery").performTextInput("tone")
        waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("telegramMusicRow-0").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Synthetic library tone").assertIsDisplayed()
        runOnIdle { assertEquals(listOf("tone"),opened); assertEquals(0,resolves); assertEquals(0,prepares) }
        onNodeWithTag("telegramMusicRow-0").performClick()
        waitUntil(timeoutMillis=6_000) { resolves == 1 && onAllNodesWithTag("telegramMusicRow-0").fetchSemanticsNodes().isEmpty() }
        runOnIdle { assertEquals(0,prepares); assertEquals(0,resumes); denySelection = false }
        onNodeWithTag("telegramMusicSearch").performClick()
        waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("telegramMusicRow-0").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("telegramMusicRow-0").performClick()
        waitUntil(timeoutMillis=6_000) { resumes == 1 }
        runOnIdle { assertEquals(2,resolves); assertEquals(1,prepares); ownerState.value = null }
        waitUntil(timeoutMillis=6_000) { !deck.snapshot().playing }
        onNodeWithText("Synthetic library tone").assertDoesNotExist()
    }
    @Test fun qualifiedSyntheticPlaybackPopulatesRealRecentStoreAndRecentClickReinspects() = runDesktopComposeUiTest(430,760) {
        val token = TelegramMusicIdentity(99,0,1)
        val ownerState = MutableStateFlow<TelegramMusicIdentity?>(token)
        val origin = TelegramMusicOrigin(99,42,8)
        var resolves = 0
        var prepares = 0
        var resumes = 0
        var opened = 0
        var position = 0L
        var elapsed = 0L
        val clock = { elapsed }
        var observed: TelegramRecentSample? = null
        val observe: (TelegramRecentSample?) -> Unit = { observed = it }
        var playing = false
        val gateway = object : TelegramMusicGateway {
            override val supported = true
            override val librarySupported = true
            override val recentSupported = true
            override val identity = ownerState
            override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
            override val connected = MutableStateFlow(true)
            override val authorityChanges = ownerState.map { Unit }
            override fun currentIdentity() = ownerState.value
            override fun validClick(identity: TelegramMusicIdentity,ref: UiMediaRef) =
                identity == ownerState.value && ref.musicProbe == identity.probe
            override fun connectedNow() = connected.value
            override suspend fun openRecentLibrary(origins: List<TelegramMusicOrigin>,identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? {
                opened++
                if (identity != ownerState.value || origins != listOf(origin)) return null
                return OwnedTelegramMusicLibrarySearch(identity,"",{ ownerState.value == identity },
                    ownerState.map { it == identity },
                    fetch = { _,_ -> TelegramMusicLibraryRawPage(origins,"") },
                    validate = { _,_ -> TelegramMusicLibraryValidation.Found(TelegramMusicLibraryMetadata(27,"Synthetic recent tone","Fixture",4000)) })
            }
            override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup {
                resolves++
                if (identity != token || ownerState.value != token) return TelegramMusicLookup.Denied
                return TelegramMusicLookup.Found(TelegramMusicTrack(origin,27,"Synthetic recent tone","Fixture",4000L,
                    { ownerState.value == token },{ prepares++; MusicMedia.Local("synthetic-fixture.wav") }))
            }
        }
        val resumeStorage = object : TelegramMusicStorage {
            override suspend fun read(owner: Long): String? = null
            override suspend fun write(owner: Long,value: String) {}
            override suspend fun clear(owner: Long) {}
        }
        val recentRecords = mutableMapOf<Long,String>()
        val recentJournals = mutableMapOf<Long,String>()
        val recentStorage = object : TelegramRecentStorage {
            override suspend fun read(owner: Long): String? = recentRecords[owner]
            override suspend fun write(owner: Long,value: String) { recentRecords[owner] = value }
            override suspend fun clear(owner: Long) { recentRecords.remove(owner) }
            override suspend fun readJournal(owner: Long) = recentJournals[owner]
            override suspend fun writeJournal(owner: Long,value: String) { recentJournals[owner] = value }
            override suspend fun clearJournal(owner: Long) { recentJournals.remove(owner) }
        }
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = false
            override suspend fun load(media: MusicMedia) { position = 0L; playing = false }
            override fun resume() { resumes++; playing = true }
            override fun pause() { playing = false }
            override fun clear() { playing = false }
            override fun snapshot() = DeckState(position,4000L,playing)
        }
        lateinit var session: MusicSession
        var chatPlay: ((UiMediaRef) -> Unit)? = null
        setContent {
            val scope = rememberCoroutineScope()
            session = remember { MusicSession(deck,scope) }
            val actions = rememberTelegramMusicActions(session,gateway,resumeStorage)
            chatPlay = actions?.playChat
            val store = rememberTelegramRecentHistory(session,gateway,recentStorage,clock,observe)
            BeyGramTheme {
                CompositionLocalProvider(LocalTelegramMusicLibrary provides TelegramMusicLibraryBinding(gateway,actions?.playLibrary),
                    LocalTelegramRecentStore provides store, LocalCompactMusicLayout provides true) {
                    MusicLibraryScreen(session,onBack={})
                }
            }
        }
        waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("telegramRecentEmpty").fetchSemanticsNodes().isNotEmpty() && chatPlay != null }
        onNodeWithTag("telegramRecentHeading").assertIsDisplayed()
        runOnIdle { assertTrue(recentRecords.isEmpty()); assertEquals(0,opened); assertEquals(0,prepares) }
        runOnIdle { chatPlay!!.invoke(UiMediaRef(42,27,UiMediaKind.Audio,3200L,0,0,true,8,musicProbe=1)) }
        waitUntil(timeoutMillis=6_000) { resumes == 1 && observed?.playing == true && observed?.positionMs == 0L }
        runOnIdle { position = 1000L; elapsed = 1000L; session.tick() }
        waitUntil(timeoutMillis=6_000) { observed?.positionMs == 1000L }
        runOnIdle { assertTrue(recentRecords.isEmpty()) }
        runOnIdle { position = 2000L; elapsed = 2000L; session.tick() }
        waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("telegramRecentRow-0").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("telegramRecentRow-0").assertIsDisplayed()
        runOnIdle {
            assertEquals(1,opened); assertEquals(1,resolves); assertEquals(1,prepares)
            val stored = recentRecords.getValue(99L)
            assertFalse(stored.contains("Synthetic")); assertFalse(stored.contains("file"))
        }
        // Actual compact music screen after the recorder observed native clock progress.
        runOnIdle { assertTrue(session.status.playing); assertEquals(2000L,session.status.positionMs) }
        System.getenv("BEYGRAM_MUSIC_HOME_EVIDENCE_DIR")?.let { path ->
            val directory = java.io.File(path).apply { mkdirs() }
            val frame = onNodeWithTag("compactMusicHome").captureToImage()
            val pixels = IntArray(frame.width * frame.height)
            frame.readPixels(pixels)
            val rgb = java.awt.image.BufferedImage(frame.width,frame.height,java.awt.image.BufferedImage.TYPE_INT_ARGB)
            rgb.setRGB(0,0,frame.width,frame.height,pixels,0,frame.width)
            check(javax.imageio.ImageIO.write(rgb,"png",java.io.File(directory,"compact-music-telegram-recents.png")))
        }
        onNodeWithTag("telegramRecentRow-0").performClick()
        waitUntil(timeoutMillis=6_000) { resumes == 2 }
        runOnIdle { assertEquals(2,resolves); assertEquals(2,prepares); ownerState.value = null }
        waitUntil(timeoutMillis=6_000) { !deck.snapshot().playing }
        onNodeWithTag("telegramRecentRow-0").assertDoesNotExist()
        runOnIdle { recentRecords[99L] = "malformed"; ownerState.value = token.copy(probe=2) }
        waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("telegramRecentError").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("telegramRecentRow-0").assertDoesNotExist()
        runOnIdle { assertEquals(1,opened); assertEquals(2,resolves) }
        Unit
    }

    @Test fun dormantReopenKeepsOriginalTimestampUntilExplicitPlayback() = runDesktopComposeUiTest(430,300) {
        val token = TelegramMusicIdentity(99,0,1)
        val origin = TelegramMusicOrigin(99,42,8)
        val old = System.currentTimeMillis()-60_000
        val initial = """{"version":1,"owner":99,"saved_at":$old,"index":0,"position":500,"shuffle":false,"repeat":"Off","origins":[{"chat":42,"message":8}]}"""
        var raw: String? = initial
        var writes = 0
        var prepares = 0
        var loads = 0
        var resumes = 0
        var playing = false
        var position = 0L
        val gateway = object : TelegramMusicGateway {
            override val supported = true
            override val identity = MutableStateFlow<TelegramMusicIdentity?>(token)
            override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
            override val connected = MutableStateFlow(true)
            override val authorityChanges = identity.map { Unit }
            override fun currentIdentity() = identity.value
            override fun connectedNow() = connected.value
            override fun validClick(identity: TelegramMusicIdentity,ref: UiMediaRef) = false
            override suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup =
                TelegramMusicLookup.Found(TelegramMusicTrack(origin,27,"Synthetic restored","Fixture",4000,
                    { currentIdentity() == token },{ prepares++; MusicMedia.Local("synthetic-restored.wav") }))
        }
        val storage = object : TelegramMusicStorage {
            override suspend fun read(owner: Long) = raw
            override suspend fun write(owner: Long,value: String) { writes++; raw = value }
            override suspend fun clear(owner: Long) { raw = null }
        }
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = false
            override val supportsSeek = true
            override suspend fun load(media: MusicMedia) { loads++; position = 0L }
            override fun resume() { resumes++; playing = true }
            override fun pause() { playing = false }
            override fun clear() { playing = false }
            override suspend fun seekTo(positionMs: Long): Boolean { position = positionMs; return true }
            override fun snapshot() = DeckState(position,4000L,playing)
        }
        setContent {
            val scope = rememberCoroutineScope()
            val session = remember { MusicSession(deck,scope) }
            rememberTelegramMusicAction(session,gateway,storage)
            BeyGramTheme { ChatListMusicDock(session,panelOpen=false,onTogglePanel={}) }
        }
        waitUntil(timeoutMillis=4_000) {
            onAllNodesWithTag("miniPlayPause",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        }
        runOnIdle {
            assertEquals(initial,raw)
            assertEquals(0,writes)
            assertEquals(0,prepares)
            assertEquals(0,loads)
            assertEquals(0,resumes)
        }
        onNode(hasTestTag("miniPlayPause") and hasContentDescription("Воспроизвести"),useUnmergedTree=true).performClick()
        waitUntil(timeoutMillis=4_000) { resumes == 1 && writes > 0 }
        runOnIdle {
            assertEquals(1,prepares)
            assertEquals(1,loads)
            assertEquals(500L,position)
            assertTrue(playing)
            assertNotEquals(initial,raw)
        }
    }

    @Test fun liveAudioBubbleRefreshesAfterSameAccountVerifiedProbe() {
        val root = Files.createTempDirectory("music-ui-probe")
        val fixture = EngineTdFixture(autoReadyOnStart=true)
        val native = TdGateway(root.toString(),fixture)
        try {
            val source = native.telegramMusicGateway
            val initial = runBlocking {
                withTimeout(12_000) {
                    native.start()
                    source.identity.first { it?.owner == 99L }!!
                }
            }
            fixture.chatHistories[42] = mutableListOf(tdMessageBase(8,42,buildJsonObject {
                put("@type","messageAudio")
                put("audio",buildJsonObject {
                    put("@type","audio"); put("duration",4); put("title","Synthetic audio")
                    put("performer","Fixture"); put("file_name","tone.wav"); put("mime_type","audio/wav")
                    put("audio",tdFileJson(27,100))
                })
                put("caption",tdFormattedText())
            }))
            var displayedProbe: Long? by mutableStateOf(null)
            val storage = object : TelegramMusicStorage {
                override suspend fun read(owner: Long): String? = null
                override suspend fun write(owner: Long,value: String) {}
                override suspend fun clear(owner: Long) {}
            }
            val deck = object : MusicDeck {
                override val supportsCatalogStreams = false
                override suspend fun load(media: MusicMedia) { error("Fixture must not load before native download completes") }
                override fun resume() { error("Fixture must not autoplay") }
                override fun pause() {}
                override fun clear() {}
                override fun snapshot() = DeckState(0,4000L,false)
            }
            runDesktopComposeUiTest(430,420) {
                setContent {
                    val scope = rememberCoroutineScope()
                    val session = remember { MusicSession(deck,scope) }
                    val action = rememberTelegramMusicAction(session,source,storage)
                    var rows by remember { mutableStateOf(emptyList<TextRow>()) }
                    LaunchedEffect(native) {
                        native.observeHistory(42).collect { current ->
                            rows = current
                            displayedProbe = current.singleOrNull()?.media?.file?.musicProbe
                        }
                    }
                    BeyGramTheme {
                        CompositionLocalProvider(LocalTelegramMusicAction provides action,LocalChatMediaLoader provides mediaLoader(native)) {
                            AudioChat(rows.map { row -> UiMessage(row.id,row.body,row.outgoing,media=row.media?.workspaceMedia()) })
                        }
                    }
                }
                waitUntil(timeoutMillis=8_000) {
                    displayedProbe == initial.probe &&
                        onAllNodesWithTag("telegramAudioPlay-8").fetchSemanticsNodes().isNotEmpty()
                }
                val histories = fixture.requestsOf("getChatHistory").size
                runOnIdle {
                    fixture.deferNextGetMe = true
                    fixture.emitAuth("authorizationStateReady")
                }
                waitUntil(timeoutMillis=8_000) { fixture.deferredGetMe != null &&
                    onAllNodesWithTag("telegramAudioPlay-8").fetchSemanticsNodes().isEmpty() }
                runOnIdle { fixture.answerDeferredGetMe() }
                waitUntil(timeoutMillis=8_000) {
                    val fresh = source.currentIdentity()
                    fresh != null && fresh.owner == initial.owner && fresh.epoch == initial.epoch &&
                        fresh.probe != initial.probe && displayedProbe == fresh.probe &&
                        onAllNodesWithTag("telegramAudioPlay-8").fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue(fixture.requestsOf("getChatHistory").size > histories)
                val before = fixture.requestsOf("downloadFile").size
                onNodeWithTag("telegramAudioPlay-8").performClick()
                waitUntil(timeoutMillis=8_000) {
                    fixture.requestsOf("downloadFile").drop(before).any { it["file_id"]?.jsonPrimitive?.int == 27 }
                }
            }
        } finally {
            runBlocking { withTimeout(4_000) { native.shutdown() } }
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }
}
