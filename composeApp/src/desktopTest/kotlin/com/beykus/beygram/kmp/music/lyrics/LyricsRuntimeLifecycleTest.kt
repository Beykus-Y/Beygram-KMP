package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.LocalMusicRuntime
import com.beykus.beygram.kmp.MusicRuntime
import com.beykus.beygram.kmp.YandexTokensStore
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.music.lyrics.*
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class LyricsRuntimeLifecycleTest {
    @Test fun epochRemountUsesNewOpenRuntimeForDifferentTrack() = runDesktopComposeUiTest(430, 300) {
        var epoch by mutableStateOf(0)
        val calls = List(2) { AtomicInteger() }
        val runtimes = List(2) { n ->
            MusicRuntime(MusicTransport(MockEngine { request ->
                assertEquals("lrclib.net", request.url.host)
                assertEquals("/api/get", request.url.encodedPath)
                assertEquals("Fixture $n", request.url.parameters["track_name"])
                calls[n].incrementAndGet()
                respond("""{"trackName":"Fixture $n","artistName":"Artist","duration":180,"plainLyrics":"Synthetic line $n"}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }))
        }
        val tokens = object : YandexTokensStore {
            override fun read(): YandexTokens? = null
            override fun write(tokens: YandexTokens?) = Unit
        }
        val disk = object : LyricsDiskStorage {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val config = YandexMusicConfig()
        setContent {
            key(epoch) {
                val n = epoch
                val runtime = runtimes[n]
                DisposableEffect(runtime) { onDispose { runtime.close() } }
                CompositionLocalProvider(LocalMusicRuntime provides runtime) {
                    val repo = rememberLyricsRepository(config, tokens, disk)
                    var state by remember { mutableStateOf<LyricsLoadState>(LyricsLoadState.Loading) }
                    LaunchedEffect(repo) {
                        state = repo.load(LyricsTrack("Fixture $n", "Artist", durationMs = 180_000, externalLookupPublic = true),
                            allowExternalFallback = true)
                    }
                    Text((state as? LyricsLoadState.Ready)?.document?.plainText ?: "Loading")
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Synthetic line 0").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, calls[0].get())
        onNodeWithText("Synthetic line 0").assertIsDisplayed()
        runOnIdle { epoch = 1 }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Synthetic line 1").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Synthetic line 1").assertIsDisplayed()
        assertTrue(runtimes[0].isClosed)
        assertFalse(runtimes[1].isClosed)
        assertEquals(listOf(1,1), calls.map { it.get() })
    }
}
