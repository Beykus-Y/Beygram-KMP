package com.beykus.beygram.kmp.music

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YandexLibraryTest {
    private fun MockRequestHandleScope.json(body: String) = respond(
        content = body,
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private val track10 = """
        {"id":"10","title":"Harder","durationMs":200000,"coverUri":"avatars.mds.yandex.net/get-mpic/10/%%",
         "artists":[{"name":"Daft Punk"}],"albums":[{"id":"500","title":"Discovery","coverUri":"avatars.mds.yandex.net/get-mpic/500/%%"}]}
    """.trimIndent()

    @Test fun likesTracksByIdsAndPlaylistsUseExpectedPathsAndParsing() = runTest {
        val requests = mutableListOf<Triple<String, String, String>>()
        val engine = MockEngine { request ->
            val method = request.method.value
            val path = request.url.encodedPath
            requests += Triple(method, path, request.url.parameters["text"].orEmpty())
            when {
                method == "GET" && path == "/users/123/likes/tracks" -> json(
                    """{"result":{"library":{"tracks":[{"id":"10"},{"id":11}]}}}""",
                )
                method == "POST" && path == "/tracks" -> json("""{"result":[$track10]}""")
                method == "GET" && path == "/users/123/playlists/list" -> json(
                    """{"result":[{"kind":"1001","title":"Мой плейлист","trackCount":3,"owner":{"uid":123,"name":"Alice"},"cover":{"uri":"avatars.mds.yandex.net/get-mpic/1/%%"},"playlistUuid":"uuid-1"}]}""",
                )
                method == "GET" && path == "/users/123/likes/playlists" -> json(
                    """{"result":[{"playlist":{"kind":"1002","title":"Чужой плейлист","trackCount":5,"owner":{"uid":999,"name":"Bob"}}}]}""",
                )
                method == "GET" && path == "/users/123/playlists/1001" -> json(
                    """{"result":{"tracks":[{"track":$track10},{"id":"11","title":"One More Time","artists":[{"name":"Daft Punk"}],"durationMs":300000}]}}""",
                )
                method == "POST" && path == "/users/123/likes/tracks/add-multiple" -> json("""{"result":{"revision":1}}""")
                method == "POST" && path == "/users/123/likes/tracks/remove" -> json("""{"result":{"revision":2}}""")
                else -> error("Unexpected request $method $path")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val api = YandexMusic(transport, YandexMusicConfig(), { "token" })
            val ids = assertIs<Lookup.Found<List<String>>>(api.likedTrackIds("123")).value
            assertEquals(listOf("10", "11"), ids)
            val byIds = assertIs<Lookup.Found<List<Track>>>(api.tracksByIds(listOf("10", "10", "11"))).value
            assertEquals(1, byIds.size)
            val track = byIds.single()
            assertEquals("10", track.id.id)
            assertEquals("Daft Punk", track.artist)
            assertEquals("https://avatars.mds.yandex.net/get-mpic/10/400x400", track.artworkUrl)
            assertEquals("500", track.albumId)

            val liked = assertIs<Lookup.Found<List<Track>>>(api.likedTracks("123", limit = 5)).value
            assertEquals(listOf("10"), liked.map { it.id.id })
            // order follows liked ids and missing ids are skipped
            val orderedTrack = assertNotNull(parseYandexTrack(Json.parseToJsonElement(track10) as kotlinx.serialization.json.JsonObject))
            assertEquals("Harder", orderedTrack.title)

            val own = assertIs<Lookup.Found<List<YandexPlaylist>>>(api.playlists("123")).value.single()
            assertEquals("1001", own.kind)
            assertEquals("Мой плейлист", own.title)
            assertTrue(own.isOwn)
            assertEquals("Alice", own.ownerName)
            assertEquals(3, own.trackCount)
            assertEquals("https://avatars.mds.yandex.net/get-mpic/1/400x400", own.artworkUrl)

            val followed = assertIs<Lookup.Found<List<YandexPlaylist>>>(api.likedPlaylists("123")).value.single()
            assertEquals("1002", followed.kind)
            assertFalse(followed.isOwn)
            assertEquals("Bob", followed.ownerName)

            val playlistTracks = assertIs<Lookup.Found<List<Track>>>(api.playlistTracks("123", "1001")).value
            assertEquals(listOf("10", "11"), playlistTracks.map { it.id.id })
            assertEquals("One More Time", playlistTracks[1].title)

            assertEquals(Lookup.Found(Unit), api.setLiked("123", "10", liked = true))
            assertEquals(Lookup.Found(Unit), api.setLiked("123", "10", liked = false))
            assertTrue(requests.any { it.first == "POST" && it.second == "/tracks" })
            assertTrue(requests.any { it.second == "/users/123/likes/tracks/add-multiple" })
            assertTrue(requests.any { it.second == "/users/123/likes/tracks/remove" })
        } finally {
            transport.close()
        }
    }

    @Test fun searchParsesCoversAndAlbumFallback() = runTest {
        val engine = MockEngine { request ->
            assertEquals("api.music.yandex.net", request.url.host)
            assertEquals("q", request.url.parameters["text"])
            json(
                """{"result":{"tracks":{"results":[
                    {"id":1,"title":"With cover","durationMs":1000,"coverUri":"avatars.mds.yandex.net/get/a/%%","artists":[{"name":"A"}]},
                    {"id":2,"title":"Album cover","durationMs":2000,"artists":[{"name":"B"}],"albums":[{"id":"9","coverUri":"avatars.mds.yandex.net/get/b/100x100"}]},
                    {"id":3,"title":"No cover","durationMs":3000,"artists":[{"name":"C"}]}
                ]}}}""",
            )
        }
        val transport = MusicTransport(engine)
        try {
            val result = assertIs<Lookup.Found<List<Track>>>(
                YandexMusic(transport, YandexMusicConfig(), { "token" }).search("q"),
            ).value
            assertEquals("https://avatars.mds.yandex.net/get/a/400x400", result[0].artworkUrl)
            assertEquals("https://avatars.mds.yandex.net/get/b/100x100", result[1].artworkUrl)
            assertNull(result[2].artworkUrl)
        } finally {
            transport.close()
        }
    }

    @Test fun waveSettingsEncodeSeedsAndParseServerCatalog() {
        val settings = YandexWaveSettings(
            activity = YandexWaveSettings.Activity.FOCUS,
            mood = YandexWaveSettings.Mood.CALM,
            character = YandexWaveSettings.Character.DISCOVER,
            language = YandexWaveSettings.Language.RUSSIAN,
        )
        assertEquals(
            listOf(
                "user:onyourwave",
                "activity:focus",
                "settingMoodEnergy:calm",
                "settingDiversity:discover",
                "settingLanguage:russian",
            ),
            settings.seeds("user:onyourwave"),
        )
        assertEquals(settings, YandexWaveSettings.decode(settings.encode()))
        assertEquals(YandexWaveSettings.DEFAULTS, YandexWaveSettings.decode("broken"))
        assertEquals(listOf("user:onyourwave"), YandexWaveSettings.DEFAULTS.seeds())

        val raw = Json.parseToJsonElement(
            """
            {"result":{
              "serializedSeed":"abc",
              "blocks":[{"type":"contexts","title":"Настроение","items":[
                {"name":"Уют","id":{"type":"context","tag":"cozy"}}
              ]}],
              "settingRestrictions":{
                "moodEnergy":{"name":"Настроение","possibleValues":[
                  {"id":"any","name":"Любое","unspecified":true},
                  {"id":"calm","name":"Спокойное","serializedSeed":"settingMoodEnergy:calm"}
                ]},
                "language":{"name":"Язык","possibleValues":[
                  {"value":"ru","name":"Русский","seed":"settingLanguage:russian"}
                ]}
              }
            }}
            """.trimIndent(),
        )
        val catalog = assertNotNull(parseYandexWaveCatalog(raw))
        assertEquals(3, catalog.groups.size)
        assertEquals("abc", catalog.serializedSeed)
        val contexts = catalog.groups.first { it.id == "contexts" }
        assertEquals("context:cozy", contexts.values.single().seed)
        assertEquals("Уют", contexts.values.single().title)
        assertEquals(
            listOf("context:cozy", "settingLanguage:russian"),
            catalog.seedsFor(mapOf("contexts" to "context:cozy", "moodEnergy" to "any", "language" to "ru")),
        )
        assertEquals(
            listOf("Уют", "Русский"),
            catalog.titlesFor(mapOf("contexts" to "context:cozy", "moodEnergy" to "any", "language" to "ru")),
        )
        assertNull(parseYandexWaveCatalog(Json.parseToJsonElement("{}")))
    }

    @Test fun waveSettingsEndpointReadsCatalog() = runTest {
        val engine = MockEngine { request ->
            assertEquals("/rotor/wave/settings", request.url.encodedPath)
            assertEquals("token", request.headers[HttpHeaders.Authorization]?.removePrefix("OAuth "))
            json(
                """{"result":{"settingRestrictions":{"language":{"name":"Язык","possibleValues":[{"value":"ru","name":"Русский","seed":"settingLanguage:russian"}]}}}}""",
            )
        }
        val transport = MusicTransport(engine)
        try {
            val res = assertIs<Lookup.Found<YandexWaveCatalog>>(
                YandexMusic(transport, YandexMusicConfig(), { "token" }).waveSettings(),
            ).value
            assertEquals("Язык", res.groups.single().title)
            assertEquals(listOf("settingLanguage:russian"), res.seedsFor(mapOf("language" to "ru")))
        } finally {
            transport.close()
        }
    }
}
