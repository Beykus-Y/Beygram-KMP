package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramStyle
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class YandexMusicPanelTest {
    private class MemoryTokensStore(var tokens: YandexTokens? = null) : YandexTokensStore {
        override fun read(): YandexTokens? = tokens
        override fun write(tokens: YandexTokens?) { this.tokens = tokens }
    }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) = respond(
        content = body,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private fun trackJson(id: Int, title: String) =
        """{"id":"$id","title":"$title","durationMs":180000,"artists":[{"name":"Artist"}],"albums":[{"id":"a$id","title":"Album"}]}"""

    @Test
    fun oauthDeviceCodeHasProminentCopyButtonWithCopiedIndicatorAndOpenLoginAction() = runDesktopComposeUiTest(520, 900) {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/device/code" -> json(
                    """{"device_code":"device-secret","user_code":"ABCD-1234","verification_url":"https://oauth.yandex.ru/device","expires_in":300,"interval":5}""",
                )
                else -> error("Unexpected request ${request.method.value} ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val opened = mutableListOf<String>()
            val store = MemoryTokensStore()
            var style by mutableStateOf(BeyGramStyle.Material)
            setContent {
                BeyGramTheme(style = style) {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(
                                session = MusicSession(null, rememberCoroutineScope()),
                                transportOverride = transport,
                                configOverride = YandexMusicConfig(clientId = "client", clientSecret = "secret"),
                                tokensStoreOverride = store,
                                openUrlOverride = { url -> opened += url; true },
                            )
                        }
                    }
                }
            }
            for (candidate in BeyGramStyle.entries) {
                runOnIdle { style = candidate }
                onNodeWithTag("yandexSignInStart").assertIsDisplayed()
            }
            onNodeWithTag("yandexSignInStart").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("ABCD-1234").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexAuthCode").assertExists()
            onNodeWithText("Скопировать код").assertExists()
            onNodeWithText("Открыть страницу входа").assertExists()
            onNodeWithTag("yandexCopyCode").performClick()
            onNodeWithText("Скопировано ✓").assertExists()
            onNodeWithTag("yandexCopiedIndicator").assertExists()
            onNodeWithTag("yandexOpenLogin").performClick()
            runOnIdle { assertEquals(listOf("https://oauth.yandex.ru/device"), opened) }
            onNodeWithTag("yandexCancelLogin").performClick()
            onNodeWithTag("yandexSignInStart").assertExists()
        } finally {
            transport.close()
        }
    }

    @Test
    fun authenticatedPanelShowsWaveLibraryPlaylistsSmoothSearchAndSettings() = runDesktopComposeUiTest(900, 1800) {
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            when {
                request.method == HttpMethod.Get && path == "/account/status" -> json(
                    """{"result":{"account":{"uid":123,"displayName":"Alice"},"plus":{"has_plus":true}}}""",
                )
                request.method == HttpMethod.Get && path == "/users/123/likes/tracks" -> json(
                    """{"result":{"library":{"tracks":[{"id":"10"}]}}}""",
                )
                request.method == HttpMethod.Post && path == "/tracks" -> json("""{"result":[${trackJson(10, "Liked Track")}]}""")
                request.method == HttpMethod.Get && path == "/users/123/playlists/list" -> json(
                    """{"result":[{"kind":"1001","title":"My Mix","trackCount":2,"owner":{"uid":123,"name":"Alice"}}]}""",
                )
                request.method == HttpMethod.Get && path == "/users/123/likes/playlists" -> json("""{"result":[]}""")
                request.method == HttpMethod.Get && path == "/users/123/playlists/1001" -> json(
                    """{"result":{"tracks":[{"track":${trackJson(12, "Playlist Track")}}]}}""",
                )
                request.method == HttpMethod.Get && path == "/search" -> json(
                    """{"result":{"tracks":{"results":[${trackJson(13, "Search Track")}]}}}""",
                )
                request.method == HttpMethod.Get && path == "/rotor/wave/settings" -> json("""{"result":{}}""")
                request.method == HttpMethod.Post && path == "/rotor/session/new" -> json(
                    """{"result":{"radioSessionId":"sess-1","batchId":"b-1","sequence":[{"track":${trackJson(11, "Wave Track")}}]}}""",
                )
                path == "/tracks/11/download-info" -> json("{}", HttpStatusCode.NotFound)
                else -> json("""{"result":{}}""")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val store = MemoryTokensStore(YandexTokens("access-token"))
            var style by mutableStateOf(BeyGramStyle.Material)
            setContent {
                BeyGramTheme(style = style) {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(
                                session = MusicSession(null, rememberCoroutineScope()),
                                transportOverride = transport,
                                configOverride = YandexMusicConfig(clientId = "client", clientSecret = "secret"),
                                tokensStoreOverride = store,
                                openUrlOverride = { true },
                            )
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("Мне нравится").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithText("My Mix").fetchSemanticsNodes().isNotEmpty()
            }
            for (candidate in BeyGramStyle.entries) {
                runOnIdle { style = candidate }
                onNodeWithText("Моя волна").assertExists()
                onNodeWithText("Liked Track", substring = true).assertExists()
                onNodeWithTag("yandexLikedCard").assertIsDisplayed()
                onNodeWithTag("yandexPlaylist-1001").assertExists()
            }
            onNodeWithTag("yandexWaveSettingsButton").performScrollTo().performClick()
            onNodeWithTag("yandexWaveSettingsCard").assertExists()
            onNodeWithTag("waveMood-ENERGETIC").performClick()
            onNodeWithTag("yandexWaveApply").performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("Wave Track").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexWaveMore").assertExists()

            onNodeWithTag("yandexPlaylist-1001").performScrollTo().performClick()
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("Playlist Track").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexCollectionBack").performClick()
            onNodeWithTag("yandexLikedCard").assertExists()

            onNodeWithTag("yandexSearchField").performScrollTo().performTextInput("daft")
            waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText("Search Track").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("yandexSearchField").performTextClearance()
            onNodeWithTag("yandexSearchField").performTextInput("punk")
            onNodeWithTag("yandexSearchField").assertExists()
        } finally {
            transport.close()
        }
    }
}
