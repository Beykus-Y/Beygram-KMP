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
}
