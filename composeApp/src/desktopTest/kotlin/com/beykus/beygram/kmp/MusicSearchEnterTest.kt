package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.ui.BeyGramTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class MusicSearchEnterTest {
    private class MemoryStore(var tokens: YandexTokens? = YandexTokens("access")) : YandexTokensStore {
        override fun read(): YandexTokens? = tokens
        override fun write(tokens: YandexTokens?) { this.tokens = tokens }
    }

    @Test
    fun pressingEnterInMusicSearchRunsSearchAndShowsResults() = runDesktopComposeUiTest(900, 900) {
        val engine = MockEngine { request ->
            fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) = respond(
                body, status, headersOf(HttpHeaders.ContentType, "application/json"),
            )
            val path = request.url.encodedPath
            when {
                request.method == HttpMethod.Get && path == "/account/status" ->
                    json("""{"result":{"account":{"uid":123,"displayName":"Alice"},"plus":{"has_plus":true}}}""")
                request.method == HttpMethod.Get && path == "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[]}}}""")
                request.method == HttpMethod.Get && path == "/users/123/playlists/list" -> json("""{"result":[]}""")
                request.method == HttpMethod.Get && path == "/users/123/likes/playlists" -> json("""{"result":[]}""")
                request.method == HttpMethod.Get && path == "/search" ->
                    json("""{"result":{"tracks":{"results":[{"id":"55","title":"Enter Result","durationMs":120000,"artists":[{"name":"Artist"}]}]}}}""")
                else -> json("""{"result":{}}""")
            }
        }
        val transport = MusicTransport(engine)
        try {
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            val ownerScope = rememberCoroutineScope()
                            val player = remember(ownerScope) { MusicSession(null,ownerScope) }
                            YandexMusicPanel(
                                session = player,
                                transportOverride = transport,
                                configOverride = YandexMusicConfig(clientId = "client", clientSecret = "secret"),
                                tokensStoreOverride = MemoryStore(),
                                openUrlOverride = { true },
                            )
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithTag("yandexSearchField").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexSearchField").performTextInput("enter query")
            onNodeWithTag("yandexSearchField").performKeyInput { pressKey(Key.Enter) }
            waitUntil(timeoutMillis = 3_000) {
                onAllNodesWithText("Enter Result", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexSearchField").assertExists()
        } finally {
            transport.close()
        }
    }
}
