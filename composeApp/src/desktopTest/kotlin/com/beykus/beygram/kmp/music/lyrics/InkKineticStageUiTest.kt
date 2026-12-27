package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.DeckState
import com.beykus.beygram.kmp.MusicDeck
import com.beykus.beygram.kmp.MusicMedia
import com.beykus.beygram.kmp.MusicSession
import com.beykus.beygram.kmp.QueueTrack
import com.beykus.beygram.kmp.music.CatalogVisibility
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.lyrics.*
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.BeyGramStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class InkKineticStageUiTest {
    @Test fun inkStageUsesRealPlayerClockAndRestoresDevicePreference() {
        val directory = Files.createTempDirectory("ink-style-test")
        val file = directory.resolve("lyrics-style.conf")
        try {
            val store = desktopLyricsPresentationStore(file)
            runDesktopComposeUiTest(320,680) {
                val deck = ClockDeck()
                var session: MusicSession? = null
                var controller: LyricsWorkspaceController? = null
                val parsed = LrcParser.parse("[00:01.00]<00:01.00>amber <00:01.50><00:02.00>violet<00:02.50>\n[00:04.00]Plain fixture")
                val document = LyricsDocument(LyricsMode.Synced,parsed.lines,source = LyricsSource.YandexMusic)
                val repository = LyricsRepository(primary = object : LyricsProvider {
                    override suspend fun fetch(track: LyricsTrack) = LyricsFetchResult.Found(document)
                })
                var style by mutableStateOf(BeyGramStyle.Material)
                var mode by mutableStateOf(BeyGramThemeMode.Dark)
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f,1f)) {
                        BeyGramTheme(mode,style) {
                            MaterialTheme {
                                val scope = rememberCoroutineScope()
                                val player = remember { MusicSession(deck,scope) }
                                val lyrics = remember { LyricsWorkspaceController(player,repository,scope) }
                                session = player
                                controller = lyrics
                                DisposableEffect(lyrics,player) {
                                    onDispose { lyrics.close(); player.stop() }
                                }
                                LaunchedEffect(player,lyrics) {
                                    player.playQueue(listOf(QueueTrack(
                                        key = "yandex:fixture:0",title = "Fixture",artist = "Synthetic",
                                        media = MusicMedia.Stream("https://example.invalid/synthetic",hls = false),
                                        durationMs = 8_000L,catalogProvider = Provider.YANDEX,
                                        catalogVisibility = CatalogVisibility.PUBLIC,
                                    )))
                                    lyrics.onTrackChanged()
                                }
                                LyricsWorkspaceContent(player,lyrics,store)
                            }
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) {
                    session?.status?.playing == true && controller?.state is LyricsLoadState.Ready
                }
                onNodeWithTag("lyricsList").assertIsDisplayed()
                onNodeWithTag("lyricsPresentation-Ink").performClick()
                onNodeWithTag("lyricsInkStage").assertIsDisplayed()
                onNodeWithTag("lyricsInkGap").assertIsDisplayed()
                assertEquals(LyricsPresentation.Ink,desktopLyricsPresentationStore(file).mode.value)

                fun progress(index: Int): Float? {
                    val node = onNodeWithTag("lyricsInkWord-$index",useUnmergedTree = true)
                        .assertIsDisplayed().fetchSemanticsNode()
                    return if (node.config.contains(SemanticsProperties.ProgressBarRangeInfo))
                        node.config[SemanticsProperties.ProgressBarRangeInfo].current else null
                }
                fun assertProgress(index: Int, expected: Float) {
                    waitUntil(timeoutMillis = 4_000) {
                        val node = onAllNodesWithTag("lyricsInkWord-$index",useUnmergedTree = true)
                            .fetchSemanticsNodes().singleOrNull() ?: return@waitUntil false
                        node.config.contains(SemanticsProperties.ProgressBarRangeInfo) &&
                            kotlin.math.abs(node.config[SemanticsProperties.ProgressBarRangeInfo].current - expected) < 0.005f
                    }
                    assertEquals(expected,assertNotNull(progress(index)),0.005f)
                }
                fun advance(delta: Long) = runOnIdle { deck.advance(delta); assertNotNull(session).tick() }
                fun seek(at: Long) {
                    runOnIdle { assertNotNull(session).seekTo(at) }
                    waitUntil(timeoutMillis = 4_000) { session?.status?.positionMs == at }
                }
                advance(1_200)
                assertProgress(0,0.4f)
                assertNull(progress(1))
                runOnIdle { assertNotNull(session).toggle() }
                advance(800)
                runOnIdle { assertEquals(1_200L,assertNotNull(session).status.positionMs) }
                assertProgress(0,0.4f)
                // Capture actual rendered underline pixels, not a second model of the timing.
                val early = onNodeWithTag("lyricsInkWord-0",useUnmergedTree = true).captureToImage()
                seek(1_400)
                assertProgress(0,0.8f)
                val late = onNodeWithTag("lyricsInkWord-0",useUnmergedTree = true).captureToImage()
                assertEquals(early.width,late.width)
                assertEquals(early.height,late.height)
                val beforePixels = IntArray(early.width * early.height)
                val afterPixels = IntArray(late.width * late.height)
                early.readPixels(beforePixels)
                late.readPixels(afterPixels)
                assertTrue((maxOf(0,early.height - 4) until early.height).any { y ->
                    (early.width * 6 / 10 until early.width * 7 / 10).any { x ->
                        beforePixels[y * early.width + x] != afterPixels[y * early.width + x]
                    }
                },"Actual Ink underline must extend across the active word when decoder position changes")
                for (candidate in BeyGramStyle.entries) {
                    runOnIdle { style = candidate; mode = BeyGramThemeMode.Light }
                    assertProgress(0,0.8f)
                    runOnIdle { mode = BeyGramThemeMode.Dark }
                    assertProgress(0,0.8f)
                }
                seek(1_700)
                assertNull(progress(0))
                assertNull(progress(1))
                seek(2_200)
                assertNull(progress(0))
                assertProgress(1,0.4f)
                onNodeWithTag("lyricsInkPhrase").performClick()
                waitUntil(timeoutMillis = 4_000) { session?.status?.positionMs == 1_000L }
                assertEquals(1_000L,deck.lastSeek)
                assertProgress(0,0f)
                runOnIdle { assertNotNull(session).toggle() }
                advance(3_200)
                onNodeWithTag("lyricsInkLine").assertIsDisplayed()
                onNodeWithText("Plain fixture").assertIsDisplayed()
                seek(1_200)
                assertProgress(0,0.4f)

                // Preview timing is demoted in the same actual controller entry point.
                // The selected Ink mode stays readable but cannot replay those exact cues.
                runOnIdle {
                    val player = assertNotNull(session)
                    val track = assertNotNull(player.currentTrack)
                    player.playQueue(listOf(track.copy(previewOnly = true,
                        media = MusicMedia.Stream("https://example.invalid/preview",hls = false,previewOnly = true))))
                    assertNotNull(controller).onTrackChanged()
                }
                seek(1_200)
                onNodeWithTag("lyricsInkLine").assertIsDisplayed()
                onNodeWithText("amber violet").assertIsDisplayed()
                onNodeWithTag("lyricsInkWord-0",useUnmergedTree = true).assertDoesNotExist()
                onNodeWithTag("lyricsPresentation-Lines").performClick()
                onNodeWithTag("lyricsList").assertIsDisplayed()
                assertEquals(LyricsPresentation.Lines,desktopLyricsPresentationStore(file).mode.value)
            }
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }

    private class ClockDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        private var position = 0L
        private var playing = false
        var lastSeek: Long? = null
            private set
        override suspend fun load(media: MusicMedia) { position = 0L; playing = false }
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot() = DeckState(position,8_000L,playing)
        override fun clear() { playing = false; position = 0L }
        override suspend fun seekTo(positionMs: Long): Boolean {
            lastSeek = positionMs
            position = positionMs
            return true
        }
        fun advance(delta: Long) { if (playing) position = (position + delta).coerceAtMost(8_000L) }
    }
}
