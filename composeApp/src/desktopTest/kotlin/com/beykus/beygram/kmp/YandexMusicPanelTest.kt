package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.TrackId
import com.beykus.beygram.kmp.music.Provider
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalTestApi::class,kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class YandexMusicPanelTest {
    @Composable private fun rememberPanelPlayer(): MusicSession {
        val scope = rememberCoroutineScope()
        return remember(scope) { MusicSession(null,scope) }
    }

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
                                session = rememberPanelPlayer(),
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
                request.method == HttpMethod.Get && path in setOf("/users/123/likes/playlists", "/users/123/likes/albums") -> json("""{"result":[]}""")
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
                                session = rememberPanelPlayer(),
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

    @Test
    fun followedPlaylistUsesItsOwnerKindAndLateOrAmbiguousRowsNeverReplaceCurrentPage() = runDesktopComposeUiTest(900,1800) {
        val paths = CopyOnWriteArrayList<String>()
        val ownReads = AtomicInteger()
        val staleStarted = CompletableDeferred<Unit>()
        val staleRelease = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths.add(path)
            assertEquals("OAuth fixture-access",request.headers[HttpHeaders.Authorization])
            when (path) {
                "/account/status" -> json("""{"result":{"account":{"uid":123,"displayName":"Fixture owner"},"plus":{"has_plus":true}}}""")
                "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[]}}}""")
                "/users/123/playlists/list" -> json("""{"result":[{"kind":77,"title":"Synthetic own","trackCount":1}]}""")
                "/users/123/likes/albums" -> json("""{"result":[]}""")
                "/users/123/likes/playlists" -> json("""{"result":[
                    {"playlist":{"kind":77,"title":"Synthetic followed","trackCount":2,"owner":{"uid":999}}},
                    {"playlist":{"kind":77,"title":"Synthetic unresolved","trackCount":1}},
                    {"playlist":{"kind":78,"title":"Synthetic unauthorized","trackCount":1,"owner":{"uid":999}}}
                ]}""")
                "/users/123/playlists/77" -> {
                    if (ownReads.incrementAndGet() == 2) {
                        staleStarted.complete(Unit)
                        withContext(NonCancellable) { staleRelease.await() }
                        json("""{"result":{"kind":77,"owner":{"uid":123},"tracks":[{"track":${trackJson(18,"Stale own track")}}]}}""")
                    } else json("""{"result":{"kind":77,"owner":{"uid":123},"tracks":[{"track":${trackJson(10,"Synthetic own track")}}]}}""")
                }
                "/users/999/playlists/77" -> json("""{"result":{"kind":77,"owner":{"uid":999},"tracks":[
                    {"track":${trackJson(12,"Synthetic followed B")}},{"track":${trackJson(11,"Synthetic followed A")}}
                ]}}""")
                "/users/999/playlists/78" -> json("{}",HttpStatusCode.Unauthorized)
                else -> error("Unexpected synthetic request $path")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val store = MemoryTokensStore(YandexTokens("fixture-access"))
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(rememberPanelPlayer(),transportOverride=transport,
                                configOverride=YandexMusicConfig(clientId="fixture",clientSecret="fixture"),
                                tokensStoreOverride=store,openUrlOverride={ false })
                        }
                    }
                }
            }
            fun waitText(title: String) = waitUntil(timeoutMillis=6_000) {
                onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
            }
            fun openCard(title: String) = onNodeWithText(title).performScrollTo().performClick()
            fun back() = onNodeWithTag("yandexCollectionBack").performClick()
            waitText("Synthetic followed")
            onNodeWithText("Synthetic own").assertExists()
            openCard("Synthetic followed")
            waitText("Synthetic followed B")
            onNodeWithText("Synthetic followed A").assertExists()
            assertTrue(onNodeWithText("Synthetic followed B").fetchSemanticsNode().boundsInRoot.top <
                onNodeWithText("Synthetic followed A").fetchSemanticsNode().boundsInRoot.top,"Authored track order")
            assertEquals(listOf("/users/999/playlists/77"),paths.filter { it.endsWith("/playlists/77") })
            back()
            openCard("Synthetic own")
            waitText("Synthetic own track")
            assertEquals(listOf("/users/999/playlists/77","/users/123/playlists/77"),paths.filter { it.endsWith("/playlists/77") })
            back()
            openCard("Synthetic own")
            waitUntil(timeoutMillis=6_000) { staleStarted.isCompleted }
            back()
            openCard("Synthetic followed")
            waitText("Synthetic followed B")
            staleRelease.complete(Unit)
            waitForIdle()
            onNodeWithText("Synthetic followed B").assertExists()
            onNodeWithText("Stale own track").assertDoesNotExist()
            back()
            waitUntil(timeoutMillis=6_000) { "/users/123/likes/albums" in paths }
            val beforeUnknown = paths.size
            openCard("Synthetic unresolved")
            onNodeWithText("Не удалось определить владельца плейлиста. Обновите библиотеку.").assertExists()
            runOnIdle { assertEquals(beforeUnknown,paths.size) }
            back()
            openCard("Synthetic unauthorized")
            waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("yandexSignInStart").fetchSemanticsNodes().isNotEmpty() }
            runOnIdle { assertEquals(null,store.tokens) }
            assertEquals(1,paths.count { it == "/users/999/playlists/78" })
            assertTrue(paths.none { it == "/users/123/playlists/78" })
        } finally {
            staleRelease.complete(Unit)
            transport.close()
        }
    }

    @Test
    fun likedAlbumsAndSearchTrackOpenExactCollectionsWithoutLatePageReplacement() = runDesktopComposeUiTest(900, 1800) {
        val paths = CopyOnWriteArrayList<String>()
        val staleStarted = CompletableDeferred<Unit>()
        val staleRelease = CompletableDeferred<Unit>()
        val net = MusicTransport(MockEngine { request ->
            val path = request.url.encodedPath
            paths += path
            assertEquals("OAuth fixture-access", request.headers[HttpHeaders.Authorization])
            when (path) {
                "/account/status" -> json("""{"result":{"account":{"uid":123,"displayName":"Fixture"},"plus":{"has_plus":true}}}""")
                "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[]}}}""")
                "/users/123/playlists/list", "/users/123/likes/playlists" -> json("""{"result":[]}""")
                "/users/123/likes/albums" -> {
                    assertEquals("true", request.url.parameters["rich"])
                    json("""{"result":[{"album":{"id":"a1","title":"Fixture shelf A","year":2024}},{"id":"a2","title":"Fixture shelf B"}]}""")
                }
                "/albums/a1/with-tracks" -> {
                    staleStarted.complete(Unit)
                    withContext(NonCancellable) { staleRelease.await() }
                    json("""{"result":{"id":"a1","title":"Late album A","volumes":[[${trackJson(18,"Late A track")}]]}}""")
                }
                "/albums/a2/with-tracks" -> json("""{"result":{"id":"a2","title":"Native album B","year":2026,"genre":"fixture genre","volumes":[[${trackJson(21,"Disc one")}],[${trackJson(22,"Disc two")}]]}}""")
                "/search" -> json("""{"result":{"tracks":{"results":[${trackJson(13,"Fixture search result")}]}}}""")
                "/albums/a13/with-tracks" -> json("""{"result":{"id":"a13","title":"Search result album","volumes":[[${trackJson(33,"Search album track")}]]}}""")
                else -> error("Unexpected synthetic request $path")
            }
        })
        try {
            val store = MemoryTokensStore(YandexTokens("fixture-access"))
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(rememberPanelPlayer(), transportOverride = net,
                                configOverride = YandexMusicConfig(clientId = "fixture", clientSecret = "fixture"),
                                tokensStoreOverride = store, openUrlOverride = { false })
                        }
                    }
                }
            }
            fun waitText(title: String) = waitUntil(timeoutMillis = 6_000) {
                onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
            }
            fun album(id: String) = onNodeWithTag("yandexAlbum-$id").performScrollTo().performClick()
            fun back() = onNodeWithTag("yandexCollectionBack").performScrollTo().performClick()
            waitText("Fixture shelf B")
            album("a1")
            waitUntil(timeoutMillis = 6_000) { staleStarted.isCompleted }
            back()
            album("a2")
            waitText("Disc two")
            onNodeWithText("Native album B").assertExists()
            onNodeWithText("2026", substring = true).assertExists()
            assertTrue(onNodeWithText("Disc one").fetchSemanticsNode().boundsInRoot.top <
                onNodeWithText("Disc two").fetchSemanticsNode().boundsInRoot.top)
            staleRelease.complete(Unit)
            waitForIdle()
            onNodeWithText("Disc two").assertExists()
            onNodeWithText("Late A track").assertDoesNotExist()
            back()
            onNodeWithTag("yandexSearchField").performScrollTo().performTextInput("fixture")
            waitText("Fixture search result")
            onNodeWithTag("yandexOpenAlbum-13", useUnmergedTree = true).performScrollTo().performClick()
            waitText("Search album track")
            onNodeWithText("Search result album").assertExists()
            onNodeWithText("← К поиску").assertExists()
            back()
            onNodeWithText("Fixture search result").assertExists()
            assertEquals(listOf("/albums/a1/with-tracks", "/albums/a2/with-tracks", "/albums/a13/with-tracks"),
                paths.filter { it.startsWith("/albums/") })
            assertTrue(paths.none { it.contains("download-info") })
        } finally { staleRelease.complete(Unit); net.close() }
    }

    @Test
    fun contradictoryRefreshedAccountRemovesOldLibraryAndRequiresExplicitLogin() = runDesktopComposeUiTest(900,1800) {
        val requests = CopyOnWriteArrayList<String>()
        val net = MusicTransport(MockEngine { request ->
            val path = request.url.encodedPath
            val auth = request.headers[HttpHeaders.Authorization]
            requests += "$path:$auth"
            when {
                path == "/account/status" && auth == "OAuth fixture-old" ->
                    json("""{"result":{"account":{"uid":123,"displayName":"Old fixture"},"plus":{"has_plus":true}}}""")
                path == "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[{"id":"10"}]}}}""")
                path == "/tracks" -> json("""{"result":[${trackJson(10,"Old liked fixture")}]}""")
                path == "/users/123/playlists/list" -> json("""{"result":[{"kind":7,"title":"Old own fixture"}]}""")
                path in setOf("/users/123/likes/playlists", "/users/123/likes/albums") -> json("""{"result":[]}""")
                path == "/users/123/playlists/7" && auth == "OAuth fixture-old" -> json("{}",HttpStatusCode.Unauthorized)
                path == "/token" -> json("""{"access_token":"fixture-new","refresh_token":"fixture-new-refresh","expires_in":3600}""")
                path == "/account/status" && auth == "OAuth fixture-new" ->
                    json("""{"result":{"account":{"uid":999,"displayName":"Replacement fixture"},"plus":{"has_plus":true}}}""")
                else -> error("Unexpected synthetic request $path")
            }
        })
        try {
            val store = MemoryTokensStore(YandexTokens("fixture-old",refreshToken="fixture-refresh"))
            setContent {
                BeyGramTheme {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(rememberPanelPlayer(),transportOverride=net,
                                configOverride=YandexMusicConfig(clientId="fixture",clientSecret="fixture"),
                                tokensStoreOverride=store,openUrlOverride={ false })
                        }
                    }
                }
            }
            waitUntil(timeoutMillis=6_000) { onAllNodesWithText("Old own fixture").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Old own fixture").performScrollTo().performClick()
            waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("yandexSignInStart").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("yandexLikedCard").assertDoesNotExist()
            onNodeWithText("Old own fixture").assertDoesNotExist()
            onNodeWithText("Old liked fixture",substring=true).assertDoesNotExist()
            onNodeWithTag("yandexCollectionBack").assertDoesNotExist()
            runOnIdle { assertEquals(null,store.tokens) }
            assertEquals(1,requests.count { it.startsWith("/users/123/playlists/7:") })
            assertTrue(requests.none { it.startsWith("/users/999/") })
        } finally { net.close() }
    }

    @Test
    fun tokenStoreWritesAndLogoutOrReplacementAreOneSerializedTransaction() = kotlinx.coroutines.runBlocking {
        for (replacement in listOf<YandexTokens?>(null,YandexTokens("replacement"))) {
            val writeEntered = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            val writes = CopyOnWriteArrayList<String?>()
            val old = YandexTokens("fixture-old",refreshToken="fixture-refresh")
            val rotated = YandexTokens("fixture-rotated",refreshToken="fixture-next")
            val store = object : YandexTokensStore {
                @Volatile var stored: YandexTokens? = old
                override fun read() = stored
                override fun write(tokens: YandexTokens?) {
                    if (tokens == rotated) {
                        writeEntered.complete(Unit)
                        check(release.await(5,java.util.concurrent.TimeUnit.SECONDS)) { "Fixture write gate timed out" }
                    }
                    stored = tokens
                    writes.add(tokens?.accessToken)
                }
            }
            val net = MusicTransport(MockEngine { error("No network needed") })
            try {
                kotlinx.coroutines.coroutineScope {
                    val auth = object : YandexAuthApi {
                        override suspend fun requestDeviceCode(config: YandexMusicConfig,deviceId: String) = com.beykus.beygram.kmp.music.Lookup.Missing
                        override suspend fun pollToken(config: YandexMusicConfig,deviceCode: String) = com.beykus.beygram.kmp.music.YandexPollOutcome.Pending
                        override suspend fun refresh(config: YandexMusicConfig,refreshToken: String) =
                            com.beykus.beygram.kmp.music.Lookup.Found(rotated)
                    }
                    val owner = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Dispatchers.Default.limitedParallelism(1))
                    val controller = YandexMusicController(net,YandexMusicConfig(),store,owner,auth)
                    val inWrite = async(kotlinx.coroutines.Dispatchers.Default) { controller.refreshSession("fixture-old") }
                    kotlinx.coroutines.withTimeout(5_000) { writeEntered.await() }
                    try {
                        // UNDISPATCHED runs synchronously up to the mutex. The old code
                        // could complete this clear/write while the rotation write was blocked.
                        val next = async(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            if (replacement == null) controller.logout() else controller.updateTokens(replacement,newSignIn=true)
                        }
                        assertTrue(!next.isCompleted,"A second durable write must wait for rotation")
                        release.countDown()
                        inWrite.await()
                        next.await()
                        assertEquals(listOf(rotated.accessToken,replacement?.accessToken),writes.toList())
                        assertEquals(replacement,controller.tokens)
                        assertEquals(replacement,store.stored)
                    } finally { release.countDown() }
                }
            } finally { release.countDown(); net.close() }
        }
    }

    @Test
    fun leavingAndRemountingPanelCannotGiveOldQueueResolverASecondOAuthOwner() = runDesktopComposeUiTest(900,1800) {
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val oldResult = CompletableDeferred<Lookup<*>>()
        val requests = CopyOnWriteArrayList<String>()
        val net = MusicTransport(MockEngine { request ->
            val path = request.url.encodedPath
            val auth = request.headers[HttpHeaders.Authorization]
            requests += "$path:$auth"
            when {
                path == "/account/status" && auth == "OAuth fixture-old" ->
                    json("""{"result":{"account":{"uid":123,"displayName":"Fixture"},"plus":{"has_plus":true}}}""")
                path == "/users/123/likes/tracks" -> json("""{"result":{"library":{"tracks":[]}}}""")
                path == "/users/123/playlists/list" -> json("""{"result":[{"kind":7,"title":"Fixture shelf"}]}""")
                path in setOf("/users/123/likes/playlists", "/users/123/likes/albums") -> json("""{"result":[]}""")
                path == "/tracks/10/download-info" && auth == "OAuth fixture-old" -> json("{}",HttpStatusCode.Unauthorized)
                path == "/token" -> {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                    json("""{"access_token":"late-rotated","refresh_token":"late-refresh","expires_in":3600}""")
                }
                else -> error("Unexpected synthetic request $path")
            }
        })
        try {
            val store = MemoryTokensStore(YandexTokens("fixture-old",refreshToken="fixture-refresh"))
            val config = YandexMusicConfig(clientId="fixture",clientSecret="fixture")
            var shown by mutableStateOf(true)
            lateinit var owner: MusicSession
            lateinit var ownerScope: CoroutineScope
            setContent {
                val playerScope = rememberCoroutineScope()
                val player = remember(playerScope) { MusicSession(null,playerScope) }
                SideEffect { owner = player; ownerScope = playerScope }
                BeyGramTheme {
                    MaterialTheme {
                        if (shown) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            YandexMusicPanel(player,transportOverride=net,configOverride=config,tokensStoreOverride=store,
                                openUrlOverride={ false })
                        }
                    }
                }
            }
            fun waitShelf() = waitUntil(timeoutMillis=6_000) {
                onAllNodesWithText("Fixture shelf").fetchSemanticsNodes().isNotEmpty()
            }
            waitShelf()
            lateinit var old: YandexMusicController
            runOnIdle {
                old = owner.yandexController(net,config,store)
                val generation = old.signInGeneration
                ownerScope.launch {
                    oldResult.complete(old.authorizedCatalogRead(generation,expectedUid="123") {
                        it.resolve(TrackId(Provider.YANDEX,"10"))
                    })
                }
            }
            waitUntil(timeoutMillis=6_000) { refreshEntered.isCompleted }
            runOnIdle { shown = false }
            waitForIdle()
            onNodeWithText("Fixture shelf").assertDoesNotExist()
            runOnIdle { shown = true }
            waitShelf()
            runOnIdle { assertTrue(old === owner.yandexController(net,config,store)) }
            onNodeWithTag("yandexLogout").performScrollTo().performClick()
            // The user's logout must complete even though the panel leaves immediately.
            runOnIdle { shown = false }
            waitUntil(timeoutMillis=6_000) { old.tokens == null }
            runOnIdle { assertEquals(null,store.tokens); shown = true }
            waitUntil(timeoutMillis=6_000) { onAllNodesWithTag("yandexSignInStart").fetchSemanticsNodes().isNotEmpty() }
            refreshRelease.complete(Unit)
            waitUntil(timeoutMillis=6_000) { oldResult.isCompleted }
            runOnIdle {
                assertEquals(Lookup.Unauthorized,oldResult.getCompleted())
                assertEquals(null,store.tokens)
                assertEquals(null,old.tokens)
            }
            onNodeWithTag("yandexSignInStart").assertExists()
            assertEquals(1,requests.count { it.startsWith("/tracks/10/download-info:") })
            assertTrue(requests.none { it.endsWith(":OAuth late-rotated") })
        } finally { refreshRelease.complete(Unit); net.close() }
    }
}
