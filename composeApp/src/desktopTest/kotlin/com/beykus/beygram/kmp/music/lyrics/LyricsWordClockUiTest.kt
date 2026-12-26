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
import com.beykus.beygram.kmp.music.MusicTransport
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.beykus.beygram.kmp.music.lyrics.*
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlin.test.*

/** The actual LyricsPanel draws spans from the MusicSession backend clock, never a UI timer. */
@OptIn(ExperimentalTestApi::class)
class LyricsWordClockUiTest {
    @Test fun explicitWordSpansFollowMusicSessionPauseSeekGapsAndRecordingChanges() = runDesktopComposeUiTest(460,740) {
        val lrc = "[00:01.00]<00:01.00>amber <00:01.50><00:02.00>violet<00:02.50>\n[00:04.00]Plain fixture"
        val deck = ClockDeck()
        var session: MusicSession? = null
        var controller: LyricsWorkspaceController? = null
        // Actual provider/transport path below: a request is counted only if it reaches MockEngine.
        val requests = MutableStateFlow<List<Triple<String,String,Int>>>(emptyList())
        val transport = MusicTransport(MockEngine { request ->
            assertEquals("lrclib.net",request.url.host)
            assertEquals("/api/get",request.url.encodedPath)
            val title = assertNotNull(request.url.parameters["track_name"])
            val artist = assertNotNull(request.url.parameters["artist_name"])
            val seconds = assertNotNull(request.url.parameters["duration"]).toInt()
            requests.update { it + Triple(title,artist,seconds) }
            respond(buildJsonObject {
                put("trackName",title)
                put("artistName",artist)
                put("duration",seconds)
                put("syncedLyrics",lrc)
            }.toString(),headers = headersOf(HttpHeaders.ContentType,"application/json"))
        })
        val repository = LyricsRepository(fallback = LrcLibLyricsProvider(transport))
        setContent {
            BeyGramTheme {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    val player = remember { MusicSession(deck,scope) }
                    val lyrics = remember { LyricsWorkspaceController(player,repository,scope) }
                    session = player
                    controller = lyrics
                    DisposableEffect(lyrics,player,transport) {
                        onDispose { lyrics.close(); player.stop(); transport.close() }
                    }
                    LaunchedEffect(player,lyrics) {
                        player.playQueue(listOf(QueueTrack(
                            key = "soundcloud:fixture",title = "Fixture",artist = "Artist",
                            media = MusicMedia.Stream("https://example.invalid/synthetic",hls = false),
                            durationMs = 8_000L,catalogProvider = Provider.SOUNDCLOUD,
                            catalogVisibility = CatalogVisibility.PUBLIC,
                        )))
                        lyrics.onTrackChanged()
                    }
                    val visible by remember(lyrics) { derivedStateOf { lyrics.displayedState() } }
                    val position = remember(player) { { player.status.positionMs } }
                    LyricsPanel(state = visible,positionMs = 0L,positionMsProvider = position,onSeekTo = lyrics::seekTo)
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            session?.status?.playing == true && controller?.state == LyricsLoadState.NotFound
        }
        runOnIdle {
            assertEquals(0,requests.value.size,"External lyrics are not loaded before per-recording opt-in")
            assertNotNull(controller).authorizeExternalLyrics()
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("amber violet").fetchSemanticsNodes().isNotEmpty() }

        fun assertSpans(line: String, expected: Pair<Int,Int>?, description: String) {
            val node = onNodeWithText(line).assertIsDisplayed().fetchSemanticsNode()
            val actual = node.config[SemanticsProperties.Text].single()
            assertEquals(line,actual.text)
            val spans = actual.spanStyles
            if (expected == null) assertTrue(spans.isEmpty(),"A gap/plain line must not fabricate a word span")
            else {
                val span = spans.single()
                assertEquals(expected.first,span.start)
                assertEquals(expected.second,span.end)
            }
            assertEquals(description,node.config[SemanticsProperties.StateDescription])
        }
        fun advance(by: Long) = runOnIdle {
            deck.advance(by)
            assertNotNull(session).tick()
        }
        fun seek(to: Long) {
            runOnIdle { assertNotNull(session).seekTo(to) }
            waitUntil(timeoutMillis = 4_000) { session?.status?.positionMs == to }
        }

        advance(1_200L)
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")
        runOnIdle { assertNotNull(session).toggle() }
        advance(800L)
        runOnIdle { assertEquals(1_200L,assertNotNull(session).status.positionMs) }
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")

        // Seeking while paused must immediately use the sampled decoder position, including gaps.
        seek(1_700L)
        assertSpans("amber violet",null,"Текущая строка")
        seek(2_200L)
        assertSpans("amber violet",6 to 12,"Текущая строка, активное слово: violet")
        onNodeWithText("amber violet").performClick() // Real line-click seek action.
        waitUntil(timeoutMillis = 4_000) { session?.status?.positionMs == 1_000L }
        assertEquals(1_000L,deck.lastSeek)
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")

        runOnIdle { assertNotNull(session).toggle() }
        advance(3_200L)
        assertSpans("Plain fixture",null,"Текущая строка")
        seek(1_200L)
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")

        // Actual backend duration changed after loading; exact external timing is no longer
        // verified. Keep the line, clear word spans, do not silently repeat a network lookup.
        runOnIdle {
            deck.duration = 12_000L
            assertNotNull(session).tick()
        }
        assertSpans("amber violet",null,"Текущая строка")
        runOnIdle {
            assertEquals(listOf(Triple("Fixture","Artist",8)),requests.value)
            val lyrics = assertNotNull(controller)
            assertTrue(lyrics.canRequestExternalLyrics)
            lyrics.onTrackChanged()
        }
        assertSpans("amber violet",null,"Текущая строка")
        runOnIdle {
            assertEquals(1,requests.value.size,"Duration drift cannot silently start a request")
            assertNotNull(controller).authorizeExternalLyrics()
        }
        waitUntil(timeoutMillis = 5_000) {
            requests.value.size == 2 && (controller?.state as? LyricsLoadState.Ready)?.document?.hasWordTimings == true
        }
        assertEquals(Triple("Fixture","Artist",12),requests.value.last())
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")

        // Same provider/id/key, different title and artist: old opt-in must not authorize the
        // new metadata, and the previous result must immediately leave the displayed state.
        runOnIdle {
            val player = assertNotNull(session)
            val old = assertNotNull(player.currentTrack)
            player.playQueue(listOf(old.copy(title = "Fixture Part Two",artist = "Different artist")))
            val lyrics = assertNotNull(controller)
            assertFalse(lyrics.displayedState() is LyricsLoadState.Ready)
            lyrics.onTrackChanged()
        }
        waitUntil(timeoutMillis = 5_000) { controller?.state == LyricsLoadState.NotFound }
        runOnIdle {
            val lyrics = assertNotNull(controller)
            assertTrue(lyrics.canRequestExternalLyrics)
            assertEquals(2,requests.value.size)
            lyrics.retry() // Ordinary retry is not consent for changed public metadata.
        }
        waitUntil(timeoutMillis = 5_000) { controller?.state == LyricsLoadState.NotFound }
        runOnIdle {
            assertEquals(2,requests.value.size)
            assertNotNull(controller).authorizeExternalLyrics()
        }
        waitUntil(timeoutMillis = 5_000) {
            requests.value.size == 3 && controller?.state is LyricsLoadState.Ready
        }
        assertEquals(Triple("Fixture Part Two","Different artist",12),requests.value.last())
        seek(1_200L)
        assertSpans("amber violet",0 to 5,"Текущая строка, активное слово: amber")

        // The same authorized metadata can remain visible as line text for a preview, but the
        // preview's unknown starting origin prevents exact word emphasis.
        runOnIdle {
            val player = assertNotNull(session)
            val track = assertNotNull(player.currentTrack)
            player.playQueue(listOf(track.copy(previewOnly = true,
                media = MusicMedia.Stream("https://example.invalid/preview",hls = false,previewOnly = true))))
            assertNotNull(controller).onTrackChanged()
        }
        seek(1_200L)
        assertSpans("amber violet",null,"Текущая строка")
        runOnIdle { assertEquals(3,requests.value.size) }
    }

    private class ClockDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        var duration = 8_000L
        private var position = 0L
        private var playing = false
        var lastSeek: Long? = null
            private set
        override suspend fun load(media: MusicMedia) { position = 0L; playing = false }
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot() = DeckState(position,duration,playing)
        override fun clear() { playing = false; position = 0L }
        override suspend fun seekTo(positionMs: Long): Boolean {
            lastSeek = positionMs
            position = positionMs
            return true
        }
        fun advance(delta: Long) { if (playing) position = (position+delta).coerceAtMost(duration) }
    }
}
