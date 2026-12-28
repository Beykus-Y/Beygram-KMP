package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.BeyGramTheme

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.flow.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class TelegramLocalPlaylistAppTest {
    @Test fun compactMusicEntryRoundTripsVerifiedPlaylist() = exercise(430, true)
    @Test fun wideMusicEntryRoundTripsVerifiedPlaylist() = exercise(1280, false)

    private fun exercise(width: Int, compact: Boolean) {
        val root = Files.createTempDirectory("beygram-playlists-ui")
        try {
            runDesktopComposeUiTest(width, 760) {
                val id = TelegramMusicIdentity(99, 0, 1)
                val origin = TelegramMusicOrigin(99,42,19)
                val ownerState = MutableStateFlow<TelegramMusicIdentity?>(id)
                val opens = AtomicInteger()
                val inspected = AtomicInteger()
                val prepared = AtomicInteger()
                val plays = AtomicInteger()
                val fixture = object : TelegramMusicGateway {
                    override val supported = true
                    override val librarySupported = true
                    override val recentSupported = true
                    override val identity = ownerState
                    override val connected = MutableStateFlow(true)
                    override val denials = MutableStateFlow<Set<TelegramMusicDenial>>(emptySet())
                    override val authorityChanges = ownerState.map { Unit }
                    override fun currentIdentity() = ownerState.value
                    override fun validClick(identity: TelegramMusicIdentity, ref: com.beykus.beygram.kmp.ui.UiMediaRef) = false
                    override fun connectedNow() = connected.value
                    private fun search(query: String, captured: TelegramMusicIdentity, origins: List<TelegramMusicOrigin>) =
                        OwnedTelegramMusicLibrarySearch(captured, query, { captured == ownerState.value }, ownerState.map { it == captured },
                            fetch = { _, _ -> TelegramMusicLibraryRawPage(origins, "") },
                            validate = { from, _ ->
                                if (from != origin || captured != id) TelegramMusicLibraryValidation.Denied()
                                else TelegramMusicLibraryValidation.Found(TelegramMusicLibraryMetadata(27,"Synthetic library tone","Fixture only",4000))
                            })
                    override suspend fun openLibrarySearch(query: String, identity: TelegramMusicIdentity) =
                        search(query, identity, if (query == "tone" && identity == id) listOf(origin) else emptyList())
                    override suspend fun openRecentLibrary(origins: List<TelegramMusicOrigin>, identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? {
                        if (this.identity.value != identity || origins.any { it.owner != identity.owner }) return null
                        opens.incrementAndGet()
                        return search("", identity, origins)
                    }
                    override suspend fun inspect(origin: TelegramMusicOrigin, identity: TelegramMusicIdentity): TelegramMusicLookup {
                        inspected.incrementAndGet()
                        if (origin != TelegramMusicOrigin(99,42,19) || identity != id || ownerState.value != id)
                            return TelegramMusicLookup.Denied
                        return TelegramMusicLookup.Found(TelegramMusicTrack(origin,27,"Synthetic library tone","Fixture only",4000L,
                            { ownerState.value == id }, { prepared.incrementAndGet(); MusicMedia.Local("synthetic-fixture.wav") }))
                    }
                }
                val deck = object : MusicDeck {
                    private var playing = false
                    override val supportsCatalogStreams = false
                    override suspend fun load(media: MusicMedia) { assertIs<MusicMedia.Local>(media) }
                    override fun resume() { playing = true; plays.incrementAndGet() }
                    override fun pause() { playing = false }
                    override fun clear() { playing = false }
                    override fun snapshot() = DeckState(1000L,4000L,playing)
                }
                val emptyResume = object : TelegramMusicStorage {
                    override suspend fun read(owner: Long): String? = null
                    override suspend fun write(owner: Long, value: String) {}
                    override suspend fun clear(owner: Long) {}
                }
                var generation by mutableIntStateOf(0)
                setContent {
                    val scope = rememberCoroutineScope()
                    val session = remember { MusicSession(deck, scope) }
                    val actions = rememberTelegramMusicActions(session, fixture, emptyResume)
                    key(generation) {
                        val store = remember { TelegramLocalPlaylistStore(DesktopTelegramRecentStorage(root.resolve("playlists"))) }
                        BeyGramTheme {
                            CompositionLocalProvider(
                                LocalTelegramMusicLibrary provides TelegramMusicLibraryBinding(fixture, actions?.playLibrary),
                                LocalTelegramPlaylistStore provides store, LocalCompactMusicLayout provides compact,
                            ) { MusicCatalogPanel(session) }
                        }
                    }
                }
                fun awaitTag(tag: String) = waitUntil(timeoutMillis = 6_000) {
                    onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                }
                awaitTag("telegramPlaylistBrowse")
                onNodeWithTag("telegramMusicQuery").performTextInput("tone")
                awaitTag("telegramPlaylistAdd-0")
                // Original AddToPlaylistSheet creates and adds in one step, even
                // with no prior playlist. The live search stays open afterwards.
                onNodeWithTag("telegramPlaylistAdd-0").performClick()
                awaitTag("telegramPlaylistAddCreate")
                onNodeWithTag("telegramPlaylistAddCreate").performClick()
                onNodeWithTag("telegramPlaylistAddTitle").performTextReplacement("Evening")
                onNodeWithTag("telegramPlaylistAddSave").performClick()
                waitUntil(timeoutMillis = 6_000) {
                    onAllNodesWithText("Добавлено в плейлист.").fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithTag("telegramMusicQuery").assertTextContains("tone")
                onNodeWithTag("telegramMusicRow-0").assertIsDisplayed()

                // The same create action remains available alongside existing
                // lists. Do not lose or replace the first membership.
                onNodeWithTag("telegramPlaylistAdd-0").performClick()
                awaitTag("telegramPlaylistAddTo-1")
                onNodeWithTag("telegramPlaylistAddCreate").performClick()
                val supplementaryTitle = "😀".repeat(41)
                onNodeWithTag("telegramPlaylistAddTitle").performTextReplacement(supplementaryTitle)
                onNodeWithTag("telegramPlaylistAddTitle").assertTextContains(supplementaryTitle)
                onNodeWithTag("telegramPlaylistAddSave").performClick()
                waitUntil(timeoutMillis = 6_000) {
                    onAllNodesWithText("Добавлено в плейлист.").fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithTag("telegramMusicQuery").assertTextContains("tone")
                onNodeWithTag("telegramMusicRow-0").assertIsDisplayed()
                assertEquals(0, inspected.get())
                assertEquals(0, prepared.get())
                assertEquals(0, plays.get())

                // Remount the whole catalog with a new canonical disk store, not
                // remembered Compose state. Discovery is still metadata only.
                runOnIdle { generation++ }
                awaitTag("telegramPlaylistBrowse")
                onNodeWithTag("telegramPlaylistBrowse").performClick()
                awaitTag("telegramPlaylistOpen-1")
                onNodeWithTag("telegramPlaylistOpen-2").assertExists()
                onNodeWithTag("telegramPlaylistOpen-1").performClick()
                awaitTag("telegramPlaylistTrack-0")
                onNodeWithText("Synthetic library tone").assertIsDisplayed()
                assertTrue(opens.get() >= 1)
                assertEquals(0, inspected.get())
                onNodeWithTag("telegramPlaylistRename").performClick()
                onNodeWithTag("telegramPlaylistTitle").performTextReplacement("Evening renamed")
                onNodeWithTag("telegramPlaylistSave").performClick()
                waitUntil(timeoutMillis = 6_000) {
                    onAllNodesWithText("Evening renamed").fetchSemanticsNodes().isNotEmpty() &&
                        onAllNodesWithTag("telegramPlaylistTrack-0").fetchSemanticsNodes().isNotEmpty() &&
                        onAllNodesWithTag("telegramPlaylistTitle").fetchSemanticsNodes().isEmpty() &&
                        onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().size == 1
                }
                // The title can appear in the still-mounted rename dialog before its
                // native window has been disposed. Capture only the settled main root.
                onNodeWithTag("telegramPlaylistTitle").assertDoesNotExist()
                val proof = File("build/reports/chat-media-frames/music-playlist-${if (compact) "compact" else "wide"}.png")
                proof.parentFile.mkdirs()
                onNodeWithTag("telegramPlaylistTrack-0").assertIsDisplayed()
                org.jetbrains.skia.Image.makeFromBitmap(onRoot(useUnmergedTree = true).captureToImage().asSkiaBitmap()).use { image ->
                    checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { proof.writeBytes(it.bytes) }
                }
                onNodeWithTag("telegramPlaylistTrack-0").performClick()
                waitUntil(timeoutMillis = 6_000) { plays.get() == 1 }
                assertEquals(1, inspected.get())
                assertEquals(1, prepared.get())
                onNodeWithTag("telegramPlaylistRemove-0").performClick()
                waitUntil(timeoutMillis = 6_000) {
                    onAllNodesWithText("Нет треков. Добавьте аудио из поиска или недавних.").fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithText("Synthetic library tone").assertDoesNotExist()
                onNodeWithTag("telegramPlaylistBack").performClick()
                awaitTag("telegramPlaylistOpen-2")
                onNodeWithTag("telegramPlaylistOpen-2").performClick()
                awaitTag("telegramPlaylistTrack-0")
                onNodeWithText("Synthetic library tone").assertIsDisplayed()
                onNodeWithText(supplementaryTitle).assertExists()
                runOnIdle { ownerState.value = TelegramMusicIdentity(100, 1, 2) }
                awaitTag("telegramPlaylistBrowse")
                onNodeWithTag("telegramPlaylistBrowse").performClick()
                awaitTag("telegramPlaylistCreate")
                onNodeWithTag("telegramPlaylistOpen-1").assertDoesNotExist()
                onNodeWithText("Evening renamed").assertDoesNotExist()
            }
        } finally { root.toFile().deleteRecursively() }
    }
}
