package com.beykus.beygram.kmp.music

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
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

    @Test fun stableLikedAlbumsAndNativeDiscVolumesUseExactCatalogPaths() = runTest {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("OAuth fixture-token", request.headers[HttpHeaders.Authorization])
            assertEquals("api.music.yandex.net", request.url.host)
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/users/123/likes/albums" -> {
                    assertEquals("true", request.url.parameters["rich"])
                    json("""{"result":[
                        {"album":{"id":100,"title":"Fixture first","artists":[{"name":"Fixture artist"}],"year":2025,"trackCount":3,
                            "coverUri":"avatars.mds.yandex.net/get-mpic/100/%%"}},
                        {"id":"200","title":"Fixture second"},
                        {"album":{"id":"100","title":"Duplicate"}},
                        {"album":{"id":"../x","title":"Invalid path"}}
                    ]}""")
                }
                "/albums/100/with-tracks" -> json("""{"result":{"id":100,"title":"Fixture full","year":2025,
                    "genre":"fixture genre","labels":[{"name":"Fixture label"}],"trackCount":4,
                    "volumes":[[{"id":2,"title":"Disc one B"},{"id":1,"title":"Disc one A"}],
                    [{"id":3,"title":"Blocked","available":false},{"id":2,"title":"Disc two B"},{"id":"../x","title":"Bad ID"}]]}}""")
                "/albums/200/with-tracks" -> json("""{"result":{"id":100,"title":"Wrong album","volumes":[[{"id":9,"title":"Wrong track"}]]}}""")
                "/albums/300/with-tracks" -> json("""{"result":{"id":300,"title":"Malformed","volumes":[{}]}}""")
                "/albums/400/with-tracks" -> respond("{}", HttpStatusCode.Unauthorized)
                "/albums/500/with-tracks" -> respond("{}", HttpStatusCode.ServiceUnavailable)
                "/albums/600/with-tracks" -> json("""{"result":{"id":600,"title":"Malformed rows","volumes":[[{},null,{"id":"../x","title":"Unsafe"},{"id":7,"title":null}]]}}""")
                "/albums/700/with-tracks" -> json("""{"result":{"id":700,"title":"Valid empty","volumes":[[]]}}""")
                "/albums/800/with-tracks" -> json("""{"result":{"id":800,"title":"Unavailable tracks","volumes":[[{"id":7,"available":false},{}]]}}""")
                else -> error("Unexpected synthetic request ${request.url}")
            }
        }
        val net = MusicTransport(engine)
        try {
            val api = YandexMusic(net, YandexMusicConfig(), { "fixture-token" })
            val albums = assertIs<Lookup.Found<List<YandexAlbum>>>(api.likedAlbums("123")).value
            assertEquals(listOf("100","200"), albums.map { it.id })
            assertEquals("Fixture artist", albums.first().artist)
            assertEquals(2025, albums.first().year)
            assertEquals("https://avatars.mds.yandex.net/get-mpic/100/400x400", albums.first().artworkUrl)
            val detail = assertIs<Lookup.Found<YandexAlbumDetails>>(api.albumDetails("100")).value
            assertEquals("Fixture full", detail.album.title)
            assertEquals("fixture genre", detail.genre)
            assertEquals(listOf("Fixture label"), detail.labels)
            assertEquals(listOf(listOf("2","1"),listOf("2")), detail.volumes.map { disc -> disc.map { it.id.id } })
            assertEquals(listOf("100","100","100"), detail.tracks.map { it.albumId })
            assertIs<Lookup.Invalid>(api.albumDetails("200"))
            assertIs<Lookup.Invalid>(api.albumDetails("300"))
            assertEquals(Lookup.Unauthorized, api.albumDetails("400"))
            assertIs<Lookup.Retry>(api.albumDetails("500"))
            assertIs<Lookup.Invalid>(api.albumDetails("600"))
            assertTrue(assertIs<Lookup.Found<YandexAlbumDetails>>(api.albumDetails("700")).value.tracks.isEmpty())
            assertTrue(assertIs<Lookup.Found<YandexAlbumDetails>>(api.albumDetails("800")).value.tracks.isEmpty())
            val count = paths.size
            assertIs<Lookup.Invalid>(api.albumDetails("../100"))
            assertIs<Lookup.Invalid>(api.likedAlbums("123/other"))
            assertEquals(count, paths.size)
            assertTrue(paths.none { it.contains("download-info") })
        } finally { net.close() }
    }

    @Test fun playlistAddressesKeepOwnersDistinctAndAuthoredOrderWithoutViewerFallback() = runTest {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get,request.method)
            assertEquals("OAuth fixture-token",request.headers[HttpHeaders.Authorization])
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/users/123/playlists/list" -> json("""{"result":[{"kind":77,"title":"Synthetic own"},{"kind":88,"title":"Explicit own","owner":{"uid":123}}]}""")
                "/users/123/likes/playlists" -> json("""{"result":[
                    {"playlist":{"kind":77,"title":"Synthetic followed","owner":{"uid":999}}},
                    {"playlist":{"kind":77,"title":"Missing owner"}},
                    {"playlist":{"kind":78,"title":"Conflicting owner","owner":{"uid":999},"uid":888}},
                    {"playlist":{"kind":79,"title":"Malformed owner","owner":{"uid":true}}}
                ]}""")
                "/users/999/playlists/77" -> json("""{"result":{"kind":77,"owner":{"uid":999},"tracks":[
                    {"track":{"id":2,"title":"Synthetic B"}},{"id":1,"title":"Synthetic A"},
                    {"id":4,"title":"Blocked fixture","available":false},{"track":{"id":2,"title":"Synthetic B"}}
                ]}}""")
                "/users/123/playlists/77" -> json("""{"result":{"kind":77,"owner":{"uid":123},"tracks":[{"id":10,"title":"Synthetic own track"}]}}""")
                "/users/999/playlists/78" -> json("""{"result":{"kind":78,"owner":{"uid":123},"tracks":[{"id":99,"title":"Wrong owner"}]}}""")
                else -> error("Unexpected synthetic request " + request.url.encodedPath)
            }
        }
        val transport = MusicTransport(engine)
        try {
            val api = YandexMusic(transport) { "fixture-token" }
            val own = assertIs<Lookup.Found<List<YandexPlaylist>>>(api.playlists("123")).value
            val follows = assertIs<Lookup.Found<List<YandexPlaylist>>>(api.likedPlaylists("123")).value
            assertEquals(YandexPlaylistAddress("123","77"),own.first().address)
            assertTrue(own.first().isOwn)
            assertEquals(YandexPlaylistAddress("999","77"),follows.first().address)
            assertFalse(follows.first().isOwn)
            assertNotEquals(own.first().address,follows.first().address)
            assertNull(follows[1].address)
            assertNull(follows[2].address)
            assertNull(follows[3].address)
            val foreign = assertNotNull(follows.first().address)
            val rows = assertIs<Lookup.Found<List<Track>>>(api.playlistTracks(foreign.ownerUid,foreign.kind)).value
            assertEquals(listOf("2","1","2"),rows.map { it.id.id })
            val mine = assertNotNull(own.first().address)
            assertEquals(listOf("10"),assertIs<Lookup.Found<List<Track>>>(api.playlistTracks(mine.ownerUid,mine.kind)).value.map { it.id.id })
            assertIs<Lookup.Invalid>(api.playlistTracks("999","78"))
            val count = paths.size
            for ((owner,kind) in listOf("" to "77",".." to "77","123" to "..","123/999" to "77")) {
                assertIs<Lookup.Invalid>(api.playlistTracks(owner,kind))
            }
            assertEquals(count,paths.size,"Malformed addresses must not dispatch")
        } finally { transport.close() }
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

    @Test fun presentMalformedPlaylistOwnersNeverFallBackToViewer() = runTest {
        val paths = mutableListOf<String>()
        val net = MusicTransport(MockEngine { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/users/123/playlists/list" -> json("""{"result":[
                    {"kind":1,"title":"Omitted owner"},
                    {"kind":2,"title":"Literal owner","owner":{"uid":"null"}},
                    {"kind":3,"title":"Null owner","owner":null},
                    {"kind":4,"title":"Array owner","owner":[]},
                    {"kind":5,"title":"Missing owner UID","owner":{}},
                    {"kind":6,"title":"Malformed flat UID","uid":null},
                    {"kind":7,"title":"Conflicting owner","owner":{"uid":123},"uid":999},
                    {"kind":"null","title":"Literal kind"}
                ]}""")
                "/users/123/playlists/2" -> json("""{"result":{"kind":2,"owner":"malformed","tracks":[{"id":99,"title":"Wrong owner"}]}}""")
                "/users/123/playlists/3" -> json("""{"result":{"kind":3,"owner":null,"tracks":[]}}""")
                "/users/123/playlists/4" -> json("""{"result":{"kind":4,"owner":{},"tracks":[]}}""")
                "/users/123/playlists/5" -> json("""{"result":{"kind":5,"uid":"null","tracks":[]}}""")
                "/users/123/playlists/6" -> json("""{"result":{"kind":"null","tracks":[]}}""")
                else -> error("Unexpected synthetic request")
            }
        })
        try {
            val api = YandexMusic(net) { "fixture-token" }
            val rows = assertIs<Lookup.Found<List<YandexPlaylist>>>(api.playlists("123")).value
            assertEquals(7,rows.size)
            assertEquals(YandexPlaylistAddress("123","1"),rows.first().address)
            assertTrue(rows.drop(1).all { it.address == null })
            for (kind in 2..6) assertIs<Lookup.Invalid>(api.playlistTracks("123",kind.toString()))
            val count = paths.size
            for ((owner,kind) in listOf("null" to "1","123" to "null","NULL" to "1"))
                assertIs<Lookup.Invalid>(api.playlistTracks(owner,kind))
            assertEquals(count,paths.size)
        } finally { net.close() }
    }
}
