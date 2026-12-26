package com.beykus.beygram.kmp

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.PlaybackStream
import com.beykus.beygram.kmp.music.SoundCloudTrack
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SoundCloudPanelTest {
    @Test fun soundCloudTabSitsNextToYandexAndOpensAnonymousSearch() = runDesktopComposeUiTest(900, 900) {
        var style by mutableStateOf(BeyGramStyle.Material)
        setContent {
            BeyGramTheme(style = style) {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    val session = MusicSession(null, scope)
                    MusicCatalogPanel(session)
                }
            }
        }
        onNodeWithTag("musicTabYandex").assertExists()
        onNodeWithTag("musicTabSoundCloud").performClick()
        onNodeWithText("Музыка SoundCloud").assertExists()
        onNodeWithTag("soundCloudQuery").assertExists()
        onNodeWithText("Найти").assertExists()
        // The actual SoundCloud search card remains available in all workspace styles.
        for (candidate in BeyGramStyle.entries) {
            runOnIdle { style = candidate }
            onNodeWithTag("soundCloudQuery").assertIsDisplayed()
            onNodeWithText("Найти").assertIsDisplayed()
        }
        // No manual token input is offered.
        onNodeWithText("Токен").assertDoesNotExist()
    }

    @Test fun soundCloudQueueAlwaysCarriesResolveAndTrackIdForReconnect() = runBlocking {
        val tracks = listOf(
            SoundCloudTrack(id = "101", title = "First", artist = "Artist", durationMs = 180_000L, playable = true),
            SoundCloudTrack(id = "202", title = "Second", artist = "", durationMs = 90_000L, playable = true),
        )
        val firstStream = PlaybackStream(url = "https://cdn.example/101-v1.mp3", isHls = false, previewOnly = false)
        var resolvedId: String? = null
        val queue = buildSoundCloudQueue(tracks, currentTrackId = "101", start = 0, stream = firstStream) { id ->
            resolvedId = id
            PlaybackStream(
                url = "https://cdn.example/$id-v2.mp3",
                isHls = true,
                previewOnly = true,
                headers = mapOf("Referer" to "https://soundcloud.com/"),
            )
        }
        val current = queue[0]
        assertNotNull(current.resolve, "Current SoundCloud track must keep resolve for reconnect")
        val initial = current.media as MusicMedia.Stream
        assertEquals("101", initial.trackId)
        assertEquals("https://cdn.example/101-v1.mp3", initial.url)

        // A reconnect asks resolve for a fresh signed URL for the SAME track id.
        val fresh = current.resolveMedia(forceFresh = true) as MusicMedia.Stream
        assertEquals("101", resolvedId)
        assertEquals("https://cdn.example/101-v2.mp3", fresh.url)
        assertEquals("101", fresh.trackId)
        assertTrue(fresh.hls)
        assertTrue(fresh.previewOnly)
        assertEquals("https://soundcloud.com/", fresh.headers["Referer"])

        // Upcoming rows also resolve with their own id and carry it into the stream.
        val second = queue[1]
        assertNotNull(second.resolve)
        val secondStream = second.resolveMedia(forceFresh = true) as MusicMedia.Stream
        assertEquals("202", resolvedId)
        assertEquals("202", secondStream.trackId)
        assertEquals("https://cdn.example/202-v2.mp3", secondStream.url)
    }

    @Test fun actualSoundCloudMenuMovesTrackNextWithoutReloadOrProviderRequest() = runDesktopComposeUiTest(900, 900) {
        val streamRequests = AtomicInteger()
        fun row(id: Int, title: String): String =
            """{"id":$id,"title":"$title","sharing":"public","policy":"ALLOW","duration":180000}"""
        val engine = MockEngine { request ->
            val body = when {
                request.url.host == "soundcloud.com" ->
                    """{"hydratable":"apiClient","data":{"id":"FixtureClient_12345"}}"""
                request.url.encodedPath == "/search/tracks" ->
                    """{"collection":[${row(101,"First fixture")},${row(202,"Second fixture")},${row(303,"Third fixture")}]}"""
                request.url.encodedPath == "/search/playlists" -> """{"collection":[]}"""
                request.url.encodedPath == "/tracks/101" -> {
                    streamRequests.incrementAndGet()
                    """{"id":101,"title":"First fixture","sharing":"public","policy":"ALLOW",
                        "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/track/fixture/progressive",
                        "preset":"mp3_1_0","snipped":false,"format":{"protocol":"progressive"}}]}}"""
                }
                request.url.encodedPath == "/media/track/fixture/progressive" -> {
                    streamRequests.incrementAndGet()
                    """{"url":"https://cf-media.sndcdn.com/fixture.mp3"}"""
                }
                else -> error("Unexpected synthetic request ${request.url}")
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val transport = MusicTransport(engine)
        val writes = mutableListOf<String>()
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = true
            var loaded: MusicMedia? = null
            var playing = false
            override suspend fun load(media: MusicMedia) { writes += "load"; loaded = media }
            override fun resume() { writes += "resume"; playing = true }
            override fun pause() { writes += "pause"; playing = false }
            override fun snapshot() = DeckState(4_000L,180_000L,playing)
            override fun clear() { writes += "clear"; loaded = null; playing = false }
        }
        var session: MusicSession? = null
        try {
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        val scope = rememberCoroutineScope()
                        val s = remember(scope) { MusicSession(deck, scope) }
                        session = s
                        SoundCloudPanel(s, transportOverride = transport)
                    }
                }
            }
            onNodeWithTag("soundCloudQuery").performTextInput("fixture")
            onNodeWithText("Найти").performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("First fixture").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("soundCloudNextMenu-303").assertDoesNotExist()
            onNodeWithText("First fixture").performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithTag("soundCloudNextMenu-303").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("soundCloudNextMenu-101").assertDoesNotExist()
            val source = deck.loaded
            onNodeWithTag("soundCloudNextMenu-303").performClick()
            onNodeWithText("Играть следующим").performClick()
            onNodeWithText("Трек добавлен следующим.").assertIsDisplayed()
            runOnIdle {
                val s = assertNotNull(session)
                assertEquals(listOf("101", "303", "202"), s.queue.map { it.catalogTrackId })
                assertEquals("101", s.currentTrack?.catalogTrackId)
                assertEquals(4_000L, s.status.positionMs)
                assertTrue(deck.playing)
                assertTrue(source === deck.loaded)
                assertEquals(listOf("load", "resume"), writes)
                assertEquals(2, streamRequests.get(), "No transport calls for inserting the next item")
                s.stop()
            }
            onNodeWithTag("soundCloudNextMenu-303").assertDoesNotExist()
        } finally { transport.close() }
    }

    @Test fun musicRuntimeTransportSurvivesCatalogPanelDisposal() = runDesktopComposeUiTest(900, 700) {
        val transport = MusicTransport(CIO.create())
        val runtime = MusicRuntime(transport)
        var showPanel by mutableStateOf(true)
        var session: MusicSession? = null
        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val s = MusicSession(null, scope)
                session = s
                androidx.compose.runtime.CompositionLocalProvider(LocalMusicRuntime provides runtime) {
                    if (showPanel) SoundCloudPanel(s)
                }
            }
        }
        onNodeWithTag("soundCloudQuery").assertExists()
        // Leaving the tab/disposing the panel must NOT close the app-lifetime transport.
        runOnIdle { showPanel = false }
        waitForIdle()
        assertFalse(transport.isClosed, "Catalog panel disposal closed the shared transport")
        assertFalse(runtime.isClosed)
        runtime.close()
        assertTrue(transport.isClosed)
    }
}
