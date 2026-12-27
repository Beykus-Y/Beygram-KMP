package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexDeviceCode
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexPollOutcome
import com.beykus.beygram.kmp.music.YandexTokens
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class YandexMusicControllerTest {
    private class MemoryTokensStore(initial: YandexTokens?) : YandexTokensStore {
        var stored: YandexTokens? = initial
        var writes = 0
        override fun read(): YandexTokens? = stored
        override fun write(tokens: YandexTokens?) { stored = tokens; writes++ }
    }

    private class FakeAuth : YandexAuthApi {
        var refreshCalls = 0
        var refreshResult: Lookup<YandexTokens> = Lookup.Unauthorized
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun requestDeviceCode(config: YandexMusicConfig, deviceId: String): Lookup<YandexDeviceCode> =
            Lookup.Missing
        override suspend fun pollToken(config: YandexMusicConfig, deviceCode: String): YandexPollOutcome =
            YandexPollOutcome.Pending
        override suspend fun refresh(config: YandexMusicConfig, refreshToken: String): Lookup<YandexTokens> {
            refreshCalls++
            gate?.await()
            return refreshResult
        }
    }

    private fun transport(): MusicTransport = MusicTransport(
        MockEngine { _ -> respond(content = "{}", status = HttpStatusCode.OK) },
    )

    private val config = YandexMusicConfig(clientId = "id", clientSecret = "secret", mp3Salt = "salt", signKey = "key")
    private val initial = YandexTokens(accessToken = "old-access", refreshToken = "refresh-1", expiresAtMs = 1L)

    @Test fun concurrentRefreshCallsAreSerializedAndOnlyRefreshOnce() = runTest {
        val store = MemoryTokensStore(initial)
        val auth = FakeAuth().apply {
            gate = CompletableDeferred()
            refreshResult = Lookup.Found(YandexTokens(accessToken = "new-access", refreshToken = "refresh-2", expiresAtMs = 2L))
        }
        val controller = YandexMusicController(transport(), config, store, backgroundScope, auth)
        val first = async { controller.refreshSession("old-access") }
        val second = async { controller.refreshSession("old-access") }
        runCurrent()
        // Second caller waits on the mutex instead of firing another OAuth rotation.
        assertEquals(1, auth.refreshCalls)
        auth.gate!!.complete(Unit)
        val results = awaitAll(first, second)
        assertEquals(listOf(true, true), results)
        assertEquals(1, auth.refreshCalls)
        assertEquals("new-access", controller.tokens?.accessToken)
        assertEquals("new-access", store.stored?.accessToken)
    }

    @Test fun unauthorizedRefreshDoesNotClobberNewerTokens() = runTest {
        val store = MemoryTokensStore(initial)
        val auth = FakeAuth().apply { refreshResult = Lookup.Unauthorized }
        val controller = YandexMusicController(transport(), config, store, backgroundScope, auth)
        // While refresh is in flight another writer stores a fresh token.
        val result = async {
            auth.gate = CompletableDeferred()
            val job = async { controller.refreshSession("old-access") }
            runCurrent()
            controller.updateTokens(YandexTokens(accessToken = "newer-access", refreshToken = "refresh-3"))
            auth.gate!!.complete(Unit)
            job.await()
        }
        assertTrue(result.await())
        assertEquals("newer-access", controller.tokens?.accessToken)
        assertEquals("newer-access", store.stored?.accessToken)
    }

    @Test fun unauthorizedRefreshClearsTokenOnlyWhenStillCurrent() = runTest {
        val store = MemoryTokensStore(initial)
        val auth = FakeAuth().apply { refreshResult = Lookup.Unauthorized }
        val controller = YandexMusicController(transport(), config, store, backgroundScope, auth)
        assertFalse(controller.refreshSession("old-access"))
        assertNull(controller.tokens)
        assertNull(store.stored)
    }

    @Test fun authorizedRetriesOnceAfterRefreshWithNewToken() = runTest {
        val store = MemoryTokensStore(initial)
        val auth = FakeAuth().apply {
            refreshResult = Lookup.Found(YandexTokens(accessToken = "new-access", refreshToken = "refresh-2"))
        }
        val controller = YandexMusicController(transport(), config, store, backgroundScope, auth)
        val seenTokens = mutableListOf<String?>()
        val result = controller.authorized<String> {
            seenTokens += controller.tokens?.accessToken
            if (seenTokens.size == 1) Lookup.Unauthorized else Lookup.Found("ok")
        }
        assertEquals(Lookup.Found("ok"), result)
        assertEquals(listOf<String?>("old-access", "new-access"), seenTokens)
        assertEquals(1, auth.refreshCalls)
    }

    @Test fun logoutCancelsInFlightJobsClearsTokensAndStopsPlayer() = runTest {
        val store = MemoryTokensStore(initial)
        var stopped = 0
        val controller = YandexMusicController(
            transport(), config, store, backgroundScope, FakeAuth(), onLogout = { stopped++ },
        )
        var cancelled = false
        val started = CompletableDeferred<Unit>()
        controller.launch("playlist") {
            try {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        runCurrent()
        started.await()
        val generationBefore = controller.signInGeneration
        controller.logout()
        runCurrent()
        assertTrue(cancelled)
        assertEquals(1, stopped)
        assertNull(controller.tokens)
        assertNull(store.stored)
        assertEquals(generationBefore + 1, controller.signInGeneration)
    }

    @Test fun delayedCatalog401NeverRetriesOldPlaylistWithReplacementOAuth() = runTest {
        withContext(Dispatchers.Default) {
            coroutineScope {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val requests = mutableListOf<Pair<String,String?>>()
                val engine = MockEngine { request ->
                    val path = request.url.encodedPath
                    val token = request.headers[HttpHeaders.Authorization]
                    requests += path to token
                    if (path == "/users/999/playlists/77" && token == "OAuth old-access") {
                        started.complete(Unit)
                        release.await()
                        respond("{}",HttpStatusCode.Unauthorized)
                    } else if (path == "/users/555/playlists/77" && token == "OAuth replacement") {
                        respond("""{"result":{"tracks":[]}}""",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                    } else error("Unexpected synthetic catalog path or session")
                }
                val net = MusicTransport(engine)
                try {
                    val auth = FakeAuth()
                    val controller = YandexMusicController(net,config,MemoryTokensStore(initial),this,auth)
                    val old = controller.signInGeneration
                    val pending = async { controller.authorizedCatalogRead(old) { it.playlistTracks("999","77") } }
                    started.await()
                    controller.updateTokens(YandexTokens("replacement",refreshToken="fixture-replacement"),newSignIn=true)
                    release.complete(Unit)
                    assertEquals(Lookup.Unauthorized,pending.await())
                    assertEquals(0,auth.refreshCalls)
                    assertEquals<List<Pair<String,String?>>>(listOf("/users/999/playlists/77" to "OAuth old-access"),requests)
                    assertEquals(Lookup.Unauthorized,controller.authorizedCatalogRead(old) { it.playlistTracks("999","77") })
                    assertTrue(controller.authorizedCatalogRead(controller.signInGeneration) { it.playlistTracks("555","77") } is Lookup.Found)
                    assertEquals(2,requests.size)
                } finally { net.close() }
            }
        }
    }

    @Test fun refreshedCatalogTokenMustProveSameViewerBeforePlaylistRetry() = runTest {
        // Ktor MockEngine uses an actual dispatcher; keep the controller's request
        // deadline on a real clock instead of advancing virtual time past the reply.
        withContext(Dispatchers.Default) {
            for (afterUid in listOf("123","555")) {
                val requests = mutableListOf<Pair<String,String?>>()
                val engine = MockEngine { request ->
                    val path = request.url.encodedPath
                    val token = request.headers[HttpHeaders.Authorization]
                    requests += path to token
                    when {
                        path == "/account/status" -> {
                            val uid = if (token == "OAuth old-access") "123" else afterUid
                            respond("""{"result":{"account":{"uid":$uid,"displayName":"Fixture"},"plus":{"has_plus":true}}}""",
                                HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                        }
                        path == "/users/999/playlists/77" && token == "OAuth old-access" ->
                            respond("{}",HttpStatusCode.Unauthorized)
                        path == "/users/999/playlists/77" && token == "OAuth new-access" && afterUid == "123" ->
                            respond("""{"result":{"tracks":[]}}""",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                        else -> error("Unexpected synthetic request")
                    }
                }
                val net = MusicTransport(engine)
                try {
                    val auth = FakeAuth().apply { refreshResult = Lookup.Found(YandexTokens("new-access",refreshToken="fixture-new")) }
                    val controller = YandexMusicController(net,config,MemoryTokensStore(initial),this,auth)
                    val generation = controller.signInGeneration
                    assertTrue(controller.catalogAccountStatus(generation) { true } is Lookup.Found)
                    val result = controller.authorizedCatalogRead(generation,expectedUid="123") {
                        it.playlistTracks("999","77")
                    }
                    val expected = listOf("/account/status" to "OAuth old-access",
                        "/users/999/playlists/77" to "OAuth old-access","/account/status" to "OAuth new-access")
                    if (afterUid == "123") {
                        assertTrue(result is Lookup.Found)
                        assertEquals<List<Pair<String,String?>>>(expected + ("/users/999/playlists/77" to "OAuth new-access"),requests)
                    } else {
                        assertEquals(Lookup.Unauthorized,result)
                        assertNull(controller.tokens,"A contradictory positive identity revokes the old workspace")
                        assertEquals(Lookup.Unauthorized,controller.authorizedCatalogRead(generation,expectedUid="123") { it.playlistTracks("999","77") })
                        assertEquals<List<Pair<String,String?>>>(expected,requests,"Mismatched refreshed viewer must never fetch the playlist")
                    }
                    assertEquals(1,auth.refreshCalls)
                    assertEquals(generation + if (afterUid == "123") 0 else 1,controller.signInGeneration)
                } finally { net.close() }
            }
        }
    }

    @Test fun lateRefreshCannotReviveLogoutOrClobberNewSignIn() = runTest {
        for (replacement in listOf<YandexTokens?>(null,YandexTokens("replacement",refreshToken="fixture-replacement"))) {
            val store = MemoryTokensStore(initial)
            val auth = FakeAuth().apply {
                gate = CompletableDeferred()
                refreshResult = Lookup.Found(YandexTokens("late-refresh",refreshToken="late"))
            }
            val net = transport()
            try {
                val controller = YandexMusicController(net,config,store,backgroundScope,auth)
                val old = async { controller.refreshSession("old-access") }
                runCurrent()
                assertEquals(1,auth.refreshCalls)
                if (replacement == null) controller.logout() else controller.updateTokens(replacement,newSignIn=true)
                auth.gate!!.complete(Unit)
                assertFalse(old.await())
                assertEquals(replacement,controller.tokens)
                assertEquals(replacement,store.stored)
            } finally { net.close() }
        }
    }

    @Test fun tokenRefreshDoesNotIncrementSignInGeneration() = runTest {
        val store = MemoryTokensStore(initial)
        val auth = FakeAuth().apply {
            refreshResult = Lookup.Found(YandexTokens(accessToken = "new-access", refreshToken = "refresh-2"))
        }
        val controller = YandexMusicController(transport(), config, store, backgroundScope, auth)
        val generation = controller.signInGeneration
        assertTrue(controller.refreshSession("old-access"))
        // Silent refresh must not reset openPage / wave UI keyed on signInGeneration.
        assertEquals(generation, controller.signInGeneration)
    }

    @Test fun delayedCollectionLikeAndResolveCannotCommitAfterReplacement() = runTest {
        // Ktor MockEngine uses an actual dispatcher; keep the controller's request
        // deadline on a real clock instead of advancing virtual time past the reply.
        withContext(Dispatchers.Default) {
            for (like in listOf(true,false)) {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val requests = mutableListOf<String>()
                val net = MusicTransport(MockEngine { request ->
                    val path = request.url.encodedPath
                    requests += path
                    assertEquals("OAuth old-access",request.headers[HttpHeaders.Authorization])
                    when {
                        path == "/account/status" -> respond(
                            """{"result":{"account":{"uid":123,"displayName":"Fixture"},"plus":{"has_plus":true}}}""",
                            HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                        like && path == "/users/123/likes/tracks/add-multiple" -> {
                            entered.complete(Unit); release.await(); respond("{}",HttpStatusCode.OK)
                        }
                        !like && path == "/tracks/10/download-info" -> {
                            entered.complete(Unit); release.await(); respond("""{"result":[{"codec":"mp3","bitrateInKbps":192,"direct":true,"url":"https://storage.music.yandex.net/fixture.mp3"}]}""",HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                        }
                        else -> error("Unexpected synthetic request")
                    }
                })
                try {
                    val controller = YandexMusicController(net,config,MemoryTokensStore(initial),this,FakeAuth())
                    val generation = controller.signInGeneration
                    assertTrue(controller.catalogAccountStatus(generation) { true } is Lookup.Found)
                    var commits = 0
                    val result = async {
                        if (like) controller.authorizedCatalogRead(generation,expectedUid="123",onFound={ commits++ }) {
                            it.setLiked("123","10",true)
                        } else controller.authorizedCatalogRead(generation,expectedUid="123",onFound={ commits++ }) {
                            it.resolve(com.beykus.beygram.kmp.music.TrackId(com.beykus.beygram.kmp.music.Provider.YANDEX,"10"))
                        }
                    }
                    entered.await()
                    controller.updateTokens(YandexTokens("replacement"),newSignIn=true)
                    release.complete(Unit)
                    assertEquals(Lookup.Unauthorized,result.await())
                    assertEquals(0,commits)
                    assertEquals(2,requests.size)
                    assertEquals(Lookup.Unauthorized,controller.authorizedCatalogRead(generation,expectedUid="123",onFound={ commits++ }) {
                        Lookup.Found(Unit)
                    })
                    assertEquals(0,commits)
                } finally { release.complete(Unit); net.close() }
            }
        }
    }

    @Test fun closedCollectionTicketCannotCommitAnOtherwiseSuccessfulLike() = runTest {
        // Ktor MockEngine uses an actual dispatcher; keep the controller's request
        // deadline on a real clock instead of advancing virtual time past the reply.
        withContext(Dispatchers.Default) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val net = MusicTransport(MockEngine { request ->
                when (request.url.encodedPath) {
                    "/account/status" -> respond("""{"result":{"account":{"uid":123,"displayName":"Fixture"}}}""",
                        HttpStatusCode.OK,headersOf(HttpHeaders.ContentType,"application/json"))
                    "/users/123/likes/tracks/add-multiple" -> {
                        entered.complete(Unit); release.await(); respond("{}",HttpStatusCode.OK)
                    }
                    else -> error("Unexpected synthetic request")
                }
            })
            try {
                val controller = YandexMusicController(net,config,MemoryTokensStore(initial),this,FakeAuth())
                val generation = controller.signInGeneration
                assertTrue(controller.catalogAccountStatus(generation) { true } is Lookup.Found)
                var wanted = true
                var committed = false
                val call = async {
                    controller.authorizedCatalogRead(generation,{ wanted },"123",onFound={ committed=true }) {
                        it.setLiked("123","10",true)
                    }
                }
                entered.await()
                wanted = false
                release.complete(Unit)
                assertEquals(Lookup.Unauthorized,call.await())
                assertFalse(committed)
            } finally { release.complete(Unit); net.close() }
        }
    }
}
