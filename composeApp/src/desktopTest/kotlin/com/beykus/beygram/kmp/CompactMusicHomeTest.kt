package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class CompactMusicHomeTest {
    private class MemoryStore(var tokens: YandexTokens? = YandexTokens("fixture-access")) : YandexTokensStore {
        override fun read(): YandexTokens? = tokens
        override fun write(tokens: YandexTokens?) { this.tokens = tokens }
    }

    private class UiDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        override val supportsVolume = true
        var playing = true
        override suspend fun load(media: MusicMedia) {}
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot() = DeckState(250L, 1_000L, playing)
        override fun clear() { playing = false }
        override suspend fun seekTo(positionMs: Long) = true
        override fun setVolume(volume: Float) {}
    }

    @Test
    fun mobileHomeShowsSearchBeforeWaveAndInvokesRealProviderRoutes() = runDesktopComposeUiTest(320, 640) {
        val paths = CopyOnWriteArrayList<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths.add(path)
            fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
            val track = """{"id":"11","title":"Wave fixture","durationMs":180000,"artists":[{"name":"Fixture Artist"}]}"""
            val found = """{"id":"13","title":"Search fixture","durationMs":120000,"artists":[{"name":"Fixture Artist"}]}"""
            when (path) {
                "/account/status" -> json("""{"result":{"account":{"uid":123,"displayName":"Fixture owner"},"plus":{"has_plus":true}}}""")
                "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[]}}}""")
                "/users/123/playlists/list" -> json("""{"result":[{"kind":"101","title":"Fixture mix","trackCount":1,"owner":{"uid":123}}]}""")
                "/users/123/likes/playlists" -> json("""{"result":[]}""")
                "/rotor/wave/settings" -> json("""{"result":{}}""")
                "/rotor/session/new" -> json("""{"result":{"radioSessionId":"fixture","batchId":"b","sequence":[{"track":$track}]}}""")
                "/search" -> json("""{"result":{"tracks":{"results":[$found]}}}""")
                else -> json("""{"result":{}}""")
            }
        }
        val transport = MusicTransport(engine)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val session = MusicSession(null, scope)
        val tokens = MemoryStore()
        val config = YandexMusicConfig(clientId = "fixture-client", clientSecret = "fixture-secret")
        try {
            var style by mutableStateOf(BeyGramStyle.Material)
            setContent {
                BeyGramTheme(style = style) {
                    MaterialTheme {
                        MusicLibraryScreen(session = session, onBack = {}) {
                            YandexMusicPanel(
                                session, transportOverride = transport,
                                configOverride = config, tokensStoreOverride = tokens,
                                openUrlOverride = { false },
                            )
                        }
                    }
                }
            }
            waitUntil(6_000) {
                onAllNodesWithTag("yandexLikedCard", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("compactMusicHome").assertIsDisplayed()
            onNodeWithTag("compactMusicHeader").assertIsDisplayed()
            onNodeWithTag("yandexSearchField").assertIsDisplayed()
            onNodeWithTag("yandexWavePrimary").assertIsDisplayed()
            val search = onNodeWithTag("yandexSearchField").fetchSemanticsNode().boundsInRoot
            val wave = onNodeWithTag("yandexWavePrimary").fetchSemanticsNode().boundsInRoot
            assertTrue(search.bottom <= wave.top)
            assertTrue(search.width >= 280f)
            capture("compact-music-yandex-material", onRoot().captureToImage())
            runOnIdle { style = BeyGramStyle.LiquidGlass }
            onNodeWithTag("yandexWavePrimary").assertIsDisplayed()
            capture("compact-music-yandex-glass", onRoot().captureToImage())

            onNodeWithTag("yandexWavePrimary").performClick()
            waitUntil(6_000) {
                onAllNodesWithText("Wave fixture").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, paths.count { it == "/rotor/session/new" })
            onNodeWithTag("yandexWaveMore").assertExists()
            onNodeWithTag("yandexWaveSettingsButton").performScrollTo().performClick()
            onNodeWithTag("yandexWaveSettingsCard").assertExists()

            onNodeWithTag("yandexSearchField").performScrollTo().performTextInput("fixture")
            onNodeWithTag("yandexSearchFieldSubmit", useUnmergedTree = true).performClick()
            waitUntil(6_000) {
                onAllNodesWithText("Search fixture").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(paths.contains("/search"))
            onNodeWithTag("yandexSearchFieldClear", useUnmergedTree = true).performScrollTo().performClick()
            waitUntil(6_000) {
                onAllNodesWithText("Search fixture").fetchSemanticsNodes().isEmpty()
            }
        } finally {
            scope.cancel()
            transport.close()
        }
    }

    @Test
    fun compactDockUsesCurrentSessionAndWideKeepsOriginalHeader() = runDesktopComposeUiTest(1000, 900) {
        val deck = UiDeck()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val session = MusicSession(deck, scope)
        session.playQueue(listOf(
            QueueTrack("a", "Synthetic A", "Fixture artist", MusicMedia.Demo, durationMs = 1000L),
            QueueTrack("b", "Synthetic B", "Fixture artist", MusicMedia.Demo, durationMs = 1000L),
        ))
        var width by mutableStateOf(320.dp)
        var expanded by mutableStateOf(false)
        var backCount = 0
        try {
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        Box(Modifier.width(width).fillMaxHeight()) {
                            MusicLibraryScreen(
                                session, onBack = { backCount++ },
                                onOpenPlayer = { expanded = true },
                            ) {}
                        }
                    }
                }
            }
            onNodeWithTag("compactMusicHome").assertExists()
            onNodeWithTag("musicHomeMiniPlayer").assertIsDisplayed()
            onNodeWithTag("musicHomeMiniNext").assertIsDisplayed()
            waitUntil(4_000) { !session.busy && deck.playing }
            onNodeWithTag("musicHomeMiniPlayPause").performClick()
            runOnIdle { assertFalse(deck.playing) }
            onNodeWithTag("musicHomeMiniPlayPause").performClick()
            runOnIdle { assertTrue(deck.playing) }
            onNodeWithTag("musicHomeMiniExpand").performClick()
            runOnIdle { assertTrue(expanded) }
            onNodeWithTag("musicHomeMiniNext").performClick()
            runOnIdle { assertEquals("Synthetic B", session.title) }
            onNodeWithTag("musicHomeMiniNext").assertDoesNotExist()
            capture("compact-music-current-track", onNodeWithTag("compactMusicHome").captureToImage())

            runOnIdle { width = 900.dp }
            onNodeWithTag("compactMusicHome").assertDoesNotExist()
            onNodeWithTag("musicHomeMiniPlayer").assertDoesNotExist()
            onNodeWithText("Библиотека").assertIsDisplayed()
            runOnIdle { assertEquals("Synthetic B", session.title) }
            runOnIdle { width = 320.dp }
            onNodeWithTag("musicHomeMiniPlayer").assertIsDisplayed()
            onNodeWithTag("musicBackToChats").performClick()
            runOnIdle { assertEquals(1, backCount) }
            onNodeWithTag("musicHomeMiniClose").performClick()
            onNodeWithTag("musicHomeMiniPlayer").assertDoesNotExist()
        } finally { session.stop(); scope.cancel() }
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val directory = System.getenv("BEYGRAM_MUSIC_HOME_EVIDENCE_DIR")?.let(::File) ?: return
        directory.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        check(ImageIO.write(rgb, "png", File(directory, "$name.png")))
    }
}
