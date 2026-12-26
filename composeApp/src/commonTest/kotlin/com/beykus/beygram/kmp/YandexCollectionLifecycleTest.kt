package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.*
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class YandexCollectionLifecycleTest {
    private class Store(var value: YandexTokens?) : YandexTokensStore {
        override fun read() = value
        override fun write(tokens: YandexTokens?) { value = tokens }
    }

    private class Deck : MusicDeck {
        override val supportsCatalogStreams = true
        var loads = 0
        var clears = 0
        var playing = false
        var position = 0L
        override suspend fun load(media: MusicMedia) { loads++; position = 0; playing = false }
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot() = DeckState(position,180_000L,playing)
        override fun clear() { clears++; playing = false; position = 0 }
    }

    @Test fun terminalRefreshOrReplacementStopsOwnedCollectionWhileSameOwnerRotationDoesNot() = runTest {
        for (mode in listOf("denied","no-refresh","replacement","rotate")) {
            val requests = mutableListOf<String>()
            val net = MusicTransport(MockEngine { request ->
                val path = request.url.encodedPath
                requests += path
                val headers = headersOf(HttpHeaders.ContentType,"application/json")
                when (path) {
                    "/account/status" -> respond("""{"result":{"account":{"uid":123,"displayName":"Fixture"}}}""",HttpStatusCode.OK,headers)
                    "/tracks/10/download-info","/tracks/11/download-info" -> respond(
                        """{"result":[{"codec":"mp3","direct":true,"url":"https://storage.music.yandex.net/fixture.mp3"}]}""",
                        HttpStatusCode.OK,headers)
                    "/token" -> if (mode == "denied") respond("{}",HttpStatusCode.Unauthorized)
                        else respond("""{"access_token":"rotated","refresh_token":"rotated-refresh","expires_in":3600}""",HttpStatusCode.OK,headers)
                    else -> error("Unexpected synthetic request")
                }
            })
            try {
                val deck = Deck()
                val player = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
                val store = Store(YandexTokens("fixture-old",refreshToken=if (mode == "no-refresh") null else "fixture-refresh"))
                val authority = player.yandexController(net,YandexMusicConfig(clientId="fixture",clientSecret="fixture"),store)
                val generation = authority.signInGeneration
                // MockEngine replies run on an actual dispatcher. Keep HTTP deadlines
                // on a real clock, while the player and its scheduler stay deterministic.
                assertIs<Lookup.Found<YandexAccountStatus>>(withContext(Dispatchers.Default) {
                    authority.catalogAccountStatus(generation) { true }
                })
                suspend fun resolve(id: String): MusicMedia? = withContext(Dispatchers.Default) {
                    val result = authority.authorizedCatalogRead(generation,expectedUid="123") {
                        it.resolve(TrackId(Provider.YANDEX,id))
                    }
                    (result as? Lookup.Found)?.value?.let { MusicMedia.Stream(it.url,it.isHls,trackId=id) }
                }
                val first = assertNotNull(resolve("10"))
                val queued = QueueTrack(key="yandex:11:1",title="Fixture B",artist="Fixture",
                    catalogProvider=Provider.YANDEX,resolve={ resolve("11") })
                player.playQueue(listOf(QueueTrack(key="yandex:10:0",title="Fixture A",artist="Fixture",
                    catalogProvider=Provider.YANDEX,media=first),queued))
                runCurrent()
                assertTrue(deck.playing)
                assertEquals(1,deck.loads)
                deck.position = 12_345
                player.tick()
                val playbackGeneration = player.playbackGeneration
                if (mode == "replacement") authority.updateTokens(YandexTokens("replacement"),newSignIn=true)
                else assertEquals(mode == "rotate",withContext(Dispatchers.Default) {
                    authority.refreshSession("fixture-old")
                })
                runCurrent()
                if (mode == "rotate") {
                    assertEquals(generation,authority.signInGeneration)
                    assertEquals(playbackGeneration,player.playbackGeneration)
                    assertEquals(12_345L,deck.position)
                    assertTrue(deck.playing)
                    assertEquals(1,deck.loads)
                    assertNotNull(queued.resolveMedia())
                    assertEquals(2,requests.count { it == "/account/status" })
                } else {
                    assertEquals(generation+1,authority.signInGeneration)
                    assertTrue(player.queue.isEmpty())
                    assertFalse(deck.playing)
                    assertTrue(deck.clears > 0)
                    assertEquals(1,deck.loads)
                    val before = requests.size
                    assertNull(queued.resolveMedia(),"Revoked queue cannot resolve a replacement account")
                    assertEquals(before,requests.size)
                    assertEquals(if (mode == "replacement") "replacement" else null,store.value?.accessToken)
                    if (mode == "no-refresh") assertFalse("/token" in requests)
                }
                player.stop()
            } finally { net.close() }
        }
    }

    @Test fun revokedYandexAccountDoesNotStopAnUnrelatedCurrentProvider() = runTest {
        val net = MusicTransport(MockEngine { error("No network") })
        try {
            val deck = Deck()
            val player = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
            val store = Store(YandexTokens("fixture-old"))
            val controller = player.yandexController(net,YandexMusicConfig(),store)
            player.playQueue(listOf(
                QueueTrack(key="soundcloud:10",title="Other fixture",artist="",catalogProvider=Provider.SOUNDCLOUD,media=MusicMedia.Demo),
                QueueTrack(key="yandex:11",title="Inactive fixture",artist="",catalogProvider=Provider.YANDEX)
            ))
            runCurrent()
            assertTrue(deck.playing)
            val generation = player.playbackGeneration
            controller.logout()
            runCurrent()
            assertEquals(generation,player.playbackGeneration)
            assertEquals("soundcloud:10",player.currentTrack?.key)
            assertTrue(deck.playing)
            assertEquals(0,deck.clears)
            player.stop()
        } finally { net.close() }
    }
}
