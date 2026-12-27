package com.beykus.beygram.kmp.music

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoundCloudApiTest {
    private val homeHtml = """<html><script>{"hydratable" : "apiClient", "data" : { "id" : "ClientId_12345" }}</script></html>"""

    private fun MockRequestHandleScope.htmlResponse(body: String = homeHtml) = respond(
        content = body,
        status = HttpStatusCode.OK,
        headers = headersOf(HttpHeaders.ContentType, "text/html"),
    )

    private fun MockRequestHandleScope.jsonResponse(body: String, status: HttpStatusCode = HttpStatusCode.OK) = respond(
        content = body,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private fun trackJson(
        id: Long,
        title: String = "Track $id",
        policy: String = "ALLOW",
        streamable: Boolean = true,
        state: String = "finished",
        duration: Long = 200_000,
    ) = """{"id":$id,"urn":"soundcloud:tracks:$id","title":"$title","policy":"$policy","streamable":$streamable,"state":"$state","duration":$duration,"genre":"Electronic","artwork_url":"https://i1.sndcdn.com/artworks-$id-large.jpg","permalink_url":"https://soundcloud.com/artist/track-$id","user":{"id":7,"username":"Artist"}}"""

    @Test fun clientIdFallsBackToHostHeaderWorkaroundAndIsCached() = runTest {
        var homeCalls = 0
        var wwwHostHeader: String? = null
        val engine = MockEngine { request ->
            when (request.url.host) {
                "soundcloud.com" -> {
                    homeCalls++
                    throw IOException("Connection reset")
                }
                "www.soundcloud.com" -> {
                    homeCalls++
                    wwwHostHeader = request.headers[HttpHeaders.Host]
                    assertEquals("/", request.url.encodedPath)
                    htmlResponse()
                }
                "api-v2.soundcloud.com" -> {
                    assertEquals("ClientId_12345", request.url.parameters["client_id"])
                    assertEquals("/search/tracks", request.url.encodedPath)
                    if (request.url.parameters["q"] == "daft punk") {
                        assertEquals("10", request.url.parameters["limit"])
                        jsonResponse(
                            """{"collection":[${trackJson(1, "Allowed")},${trackJson(2, "Snip", policy = "SNIP")},${trackJson(3, "Blocked", policy = "BLOCK")}],"total_results":3}""",
                        )
                    } else {
                        jsonResponse("""{"collection":[]}""")
                    }
                }
                else -> error("Unexpected host ${request.url.host}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { 1_000_000L }
            val tracks = assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.searchTracks(" daft punk ", limit = 10)).value
            assertEquals(listOf("1"), tracks.map { it.id })
            assertEquals("Allowed", tracks.single().title)
            assertEquals("Artist", tracks.single().artist)
            assertEquals("ALLOW", tracks.single().policy)
            assertTrue(tracks.single().playable)
            assertEquals(200_000L, tracks.single().durationMs)
            assertEquals("https://i1.sndcdn.com/artworks-1-large.jpg", tracks.single().artworkUrl)
            assertEquals("soundcloud.com", wwwHostHeader?.lowercase())
            assertEquals(2, homeCalls)

            // A second search reuses the cached client_id (no new HTML request).
            client.searchTracks("another")
            assertEquals(2, homeCalls)
        } finally {
            transport.close()
        }
    }

    @Test fun anonymousCatalogueVisibilityMustBeExplicit() = runTest {
        fun withSharing(id: Long, sharing: String): String = trackJson(id).dropLast(1) + ",\"sharing\":\"$sharing\"}"
        val engine = MockEngine { request ->
            when (request.url.host) {
                "soundcloud.com" -> htmlResponse()
                "api-v2.soundcloud.com" -> jsonResponse("""{"collection":[${withSharing(1, "public")},${withSharing(2, "private")},${trackJson(3)}]}""")
                else -> error("unexpected host")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val tracks = assertIs<Lookup.Found<List<SoundCloudTrack>>>(SoundCloudClient(transport).searchTracks("fixture")).value
            assertEquals(listOf(CatalogVisibility.PUBLIC, CatalogVisibility.PRIVATE, CatalogVisibility.UNKNOWN), tracks.map { it.visibility })
        } finally { transport.close() }
    }

    @Test fun unauthorizedApiCallRefreshesClientIdAfterCooldown() = runTest {
        var clock = 5_000_000L
        var htmlIndex = 0
        val apiClientIds = mutableListOf<String>()
        val engine = MockEngine { request ->
            when (request.url.host) {
                "soundcloud.com" -> {
                    htmlIndex++
                    htmlResponse(homeHtml.replace("ClientId_12345", "Client_$htmlIndex" + "_padded"))
                }
                "api-v2.soundcloud.com" -> {
                    val cid = request.url.parameters["client_id"].orEmpty()
                    apiClientIds += cid
                    when {
                        cid == "Client_1_padded" && apiClientIds.size == 1 ->
                            jsonResponse("""{"collection":[]}""")
                        cid == "Client_1_padded" -> jsonResponse("", HttpStatusCode.Unauthorized)
                        cid == "Client_2_padded" -> jsonResponse("""{"collection":[${trackJson(9)}]}""")
                        else -> jsonResponse("", HttpStatusCode.Unauthorized)
                    }
                }
                else -> error("Unexpected host ${request.url.host}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { clock }
            assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.searchTracks("ok"))
            assertEquals(1, htmlIndex)
            clock += 31_000L
            val refreshed = assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.searchTracks("again"))
            assertEquals("9", refreshed.value.single().id)
            assertEquals(2, htmlIndex)
            assertEquals(listOf("Client_1_padded", "Client_1_padded", "Client_2_padded"), apiClientIds)
        } finally {
            transport.close()
        }
    }

    @Test fun resolveStreamPrefersAac160HlsAndValidatesSignedHost() = runTest { withContext(Dispatchers.Default) {
        var transcodingPath = ""
        val engine = MockEngine { request ->
            when {
                request.url.host == "soundcloud.com" -> htmlResponse()
                request.url.encodedPath == "/tracks/88335161" -> jsonResponse(
                    """{"id":88335161,"urn":"soundcloud:tracks:88335161","title":"T","policy":"ALLOW","streamable":true,"track_authorization":"track-auth","media":{"transcodings":[
                        {"url":"https://api-v2.soundcloud.com/media/track/abr/progressive","preset":"abr_sq","snipped":false,"format":{"protocol":"progressive"}},
                        {"url":"https://api-v2.soundcloud.com/media/track/96/hls","preset":"aac_96k","snipped":false,"format":{"protocol":"hls"}},
                        {"url":"https://api-v2.soundcloud.com/media/track/160/hls","preset":"aac_160k","snipped":false,"format":{"protocol":"hls"}}
                    ]}}""",
                )
                request.url.encodedPath == "/tracks/254112221" -> jsonResponse(
                    """{"id":254112221,"title":"Preview","policy":"SNIP","streamable":true,"duration":30000,"media":{"transcodings":[
                        {"url":"https://api-v2.soundcloud.com/media/track/preview/progressive","preset":"mp3_1_0","snipped":true,"format":{"protocol":"progressive"}}
                    ]}}""",
                )
                request.url.encodedPath == "/tracks/404" -> jsonResponse("{}", HttpStatusCode.NotFound)
                request.url.encodedPath == "/tracks/666" -> jsonResponse(
                    """{"id":666,"title":"Blocked","policy":"BLOCK","streamable":true,"media":{"transcodings":[]}}""",
                )
                request.url.encodedPath == "/tracks/777" -> jsonResponse(
                    """{"id":777,"title":"Evil","policy":"ALLOW","streamable":true,"media":{"transcodings":[
                        {"url":"https://api-v2.soundcloud.com/media/track/evil/hls","preset":"aac_160k","snipped":false,"format":{"protocol":"hls"}}
                    ]}}""",
                )
                request.url.host == "api-v2.soundcloud.com" && request.url.encodedPath.startsWith("/media/track/160/hls") -> {
                    transcodingPath = request.url.encodedPath
                    assertEquals("track-auth", request.url.parameters["track_authorization"])
                    jsonResponse("""{"url":"https://playback.media-streaming.soundcloud.cloud/token/aac_160k/uuid/playlist.m3u8?expires=1&Policy=x&Signature=y&Key-Pair-Id=z"}""")
                }
                request.url.encodedPath.startsWith("/media/track/preview/progressive") ->
                    jsonResponse("""{"url":"https://cf-preview-media.sndcdn.com/preview/0/30/token.128.mp3?Policy=x&Signature=y"}""")
                request.url.encodedPath.startsWith("/media/track/evil/hls") ->
                    jsonResponse("""{"url":"https://evil.invalid/stream.m3u8"}""")
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { 1L }
            val stream = assertIs<Lookup.Found<PlaybackStream>>(
                client.resolveStream(TrackId(Provider.SOUNDCLOUD, "soundcloud:tracks:88335161")),
            ).value
            assertTrue(stream.isHls)
            assertFalse(stream.previewOnly)
            assertEquals(
                "https://playback.media-streaming.soundcloud.cloud/token/aac_160k/uuid/playlist.m3u8?expires=1&Policy=x&Signature=y&Key-Pair-Id=z",
                stream.url,
            )
            assertEquals("https://soundcloud.com/", stream.headers["Referer"])
            assertFalse(stream.toString().contains("Signature"))
            assertTrue(transcodingPath.startsWith("/media/track/160/hls"))

            val preview = assertIs<Lookup.Found<PlaybackStream>>(client.resolveStream("254112221")).value
            assertTrue(preview.previewOnly)
            assertFalse(preview.isHls)
            assertTrue(preview.url.startsWith("https://cf-preview-media.sndcdn.com/"))
            assertEquals(Lookup.Missing, client.resolveStream("666"))
            assertEquals(Lookup.Missing, client.resolveStream("404"))
            assertIs<Lookup.Invalid>(client.resolveStream("777"))
            assertIs<Lookup.Invalid>(client.resolveStream("../evil"))
        } finally {
            transport.close()
        }
    } }

    @Test fun mixedPlaylistRowsPreserveAuthoredOrderWithoutDuplicateOrUnrequestedTracks() = runTest {
        val batches = mutableListOf<String>()
        val rows = """[
            11, ${trackJson(11, title = "First")}, {"id":18,"title":""}, 12,
            {"track":${trackJson(13, title = "Third")}}, {"track":{"id":19,"title":"  "}},
            {"id":14,"kind":"track"}, {"track":{"id":15,"kind":"track"}},
            {"id":16,"kind":"track"}, 20, null, {"track":{"id":17,"kind":"track"}}, 12
        ]"""
        val normal = """{"kind":"playlist","id":123,"title":"Fixture","tracks":$rows}"""
        val systemUrn = "soundcloud:system-playlists:trending-by-genre:all-genres"
        val system = """{"kind":"system-playlist","urn":"$systemUrn","title":"Fixture","tracks":$rows}"""
        val engine = MockEngine { request ->
            when {
                request.url.host == "soundcloud.com" -> htmlResponse()
                request.url.encodedPath == "/playlists/123" -> jsonResponse(normal)
                request.url.encodedPath == "/system-playlists/$systemUrn" -> jsonResponse(system)
                request.url.encodedPath == "/resolve" -> jsonResponse(system)
                request.url.encodedPath == "/tracks" -> {
                    batches += requireNotNull(request.url.parameters["ids"])
                    jsonResponse("""[${trackJson(17)},${trackJson(20, title = " ")},${trackJson(16, policy = "BLOCK")},
                        ${trackJson(14)},${trackJson(19)},${trackJson(12)},${trackJson(18)},${trackJson(99)}]""")
                }
                else -> error("Unexpected fixture request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { 1L }
            val playlists = listOf(
                assertIs<Lookup.Found<SoundCloudPlaylist>>(client.playlist("123")).value,
                assertIs<Lookup.Found<SoundCloudPlaylist>>(client.playlist(systemUrn)).value,
                assertIs<SoundCloudResolved.SystemPlaylist>(
                    assertIs<Lookup.Found<SoundCloudResolved>>(
                        client.resolveUrl("https://soundcloud.com/artist/sets/mix"),
                    ).value,
                ).playlist,
            )
            for (p in playlists) {
                assertEquals(listOf("11", "18", "12", "13", "19", "14", "17"), p.tracks.map { it.id })
                assertEquals(listOf("First", "Track 18", "Track 12", "Third", "Track 19", "Track 14", "Track 17"), p.tracks.map { it.title })
            }
            assertEquals(List(3) { "18,12,19,14,15,16,20,17" }, batches)
        } finally { transport.close() }
    }

    @Test fun playlistHydrationPreservesTemporaryFailureInsteadOfReturningMissingTracks() = runTest {
        val engine = MockEngine { request ->
            when {
                request.url.host == "soundcloud.com" -> htmlResponse()
                request.url.encodedPath == "/playlists/123" ->
                    jsonResponse("""{"id":123,"title":"Fixture","tracks":[${trackJson(11)},12]}""")
                request.url.encodedPath == "/tracks" -> jsonResponse("{}", HttpStatusCode.ServiceUnavailable)
                else -> error("Unexpected fixture request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val failure = assertIs<Lookup.Retry>(SoundCloudClient(transport) { 1L }.playlist("123"))
            assertEquals(503, failure.status)
        } finally { transport.close() }
    }

    @Test fun playlistHydratesReferencesAndPublicLikesFollowNextHref() = runTest {
        var nextHrefCalls = 0
        val engine = MockEngine { request ->
            when {
                request.url.host == "soundcloud.com" -> htmlResponse()
                request.url.encodedPath == "/playlists/352480527" -> jsonResponse(
                    """{"id":352480527,"title":"LoFi","track_count":2,"user":{"username":"Curator"},"tracks":[${trackJson(11)},{"id":12,"kind":"track","policy":"ALLOW"}]}""",
                )
                request.url.encodedPath == "/tracks" -> {
                    assertEquals("12", request.url.parameters["ids"])
                    jsonResponse("[${trackJson(12)}]")
                }
                request.url.encodedPath == "/search/playlists" -> jsonResponse(
                    """{"collection":[{"id":55,"title":"Mix","track_count":9,"duration":1000,"user":{"username":"DJ"},"artwork_url":"https://i1.sndcdn.com/artworks-55-large.jpg"}]}""",
                )
                request.url.encodedPath == "/users/99/likes" && request.url.parameters["offset"] == null -> {
                    assertEquals("ClientId_12345", request.url.parameters["client_id"])
                    jsonResponse(
                        """{"collection":[{"kind":"like","track":${trackJson(13)}},{"kind":"like","track":${trackJson(14, policy = "SNIP")}}],"next_href":"https://api-v2.soundcloud.com/users/99/likes?offset=1&limit=20"}""",
                    )
                }
                request.url.encodedPath == "/users/99/likes" && request.url.parameters["offset"] == "1" -> {
                    nextHrefCalls++
                    assertEquals("ClientId_12345", request.url.parameters["client_id"])
                    assertEquals("20", request.url.parameters["limit"])
                    jsonResponse("""{"collection":[{"kind":"like","track":${trackJson(15)}}],"next_href":null}""")
                }
                request.url.encodedPath == "/tracks/11/related" -> jsonResponse(
                    """{"collection":[${trackJson(21)},${trackJson(22, policy = "BLOCK")}],"next_href":null}""",
                )
                request.url.encodedPath == "/charts" -> {
                    assertEquals("trending", request.url.parameters["kind"])
                    jsonResponse("""{"collection":[{"track":${trackJson(31)},"score":1.0}]}""")
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { 1L }
            val playlist = assertIs<Lookup.Found<SoundCloudPlaylist>>(client.playlist("352480527")).value
            assertEquals("LoFi", playlist.title)
            assertEquals("Curator", playlist.artist)
            assertEquals(listOf("11", "12"), playlist.tracks.map { it.id })
            assertEquals(2, playlist.trackCount)

            val searchPlaylists = assertIs<Lookup.Found<List<SoundCloudPlaylist>>>(
                client.searchPlaylists("mix", limit = 5),
            ).value
            assertEquals("55", searchPlaylists.single().id)
            assertEquals(false, searchPlaylists.single().isAlbum)
            assertEquals(9, searchPlaylists.single().trackCount)

            val firstLikes = assertIs<Lookup.Found<SoundCloudPage<SoundCloudTrack>>>(
                client.userLikes(99, limit = 20),
            ).value
            assertEquals(listOf("13"), firstLikes.items.map { it.id })
            assertNotNull(firstLikes.nextHref)
            val secondLikes = assertIs<Lookup.Found<SoundCloudPage<SoundCloudTrack>>>(
                client.userLikes(99, nextHref = firstLikes.nextHref),
            ).value
            assertEquals(listOf("15"), secondLikes.items.map { it.id })
            assertEquals(1, nextHrefCalls)

            val related = assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.related("11")).value
            assertEquals(listOf("21"), related.map { it.id })
            val charts = assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.charts()).value
            assertEquals(listOf("31"), charts.map { it.id })
        } finally {
            transport.close()
        }
    }

    @Test fun resolveUrlNormalizesSoundCloudLinksAndParsesKinds() = runTest {
        assertEquals(
            "https://soundcloud.com/lofi_chill/sets/lofi-chill",
            normalizeSoundCloudUrl("http://m.soundcloud.com/lofi_chill/sets/lofi-chill?utm_source=clipboard"),
        )
        assertNull(normalizeSoundCloudUrl("soundcloud.com/artist/track"))
        assertNull(normalizeSoundCloudUrl("https://on.soundcloud.com/abc"))
        assertNull(normalizeSoundCloudUrl("https://example.com/artist/track"))
        assertNull(normalizeSoundCloudUrl("https://soundcloud.com/"))
        assertFalse(isAllowedSoundCloudMediaUrl("http://playback.media-streaming.soundcloud.cloud/x.m3u8"))
        assertFalse(isAllowedSoundCloudMediaUrl("https://evil.invalid/x.m3u8"))
        assertTrue(isAllowedSoundCloudMediaUrl("https://cf-hls-media.sndcdn.com/playlist/0/30/x.128.mp3/playlist.m3u8?Policy=x"))

        val engine = MockEngine { request ->
            when {
                request.url.host == "soundcloud.com" -> htmlResponse()
                request.url.encodedPath == "/resolve" -> {
                    val target = request.url.parameters["url"]
                    when (target) {
                        "https://soundcloud.com/artist/track" ->
                            jsonResponse("""{"kind":"track",${trackJson(71).removePrefix("{")}""")
                        "https://soundcloud.com/artist" ->
                            jsonResponse("""{"kind":"user","id":88,"username":"Artist","track_count":12,"permalink_url":"https://soundcloud.com/artist"}""")
                        "https://soundcloud.com/artist/sets/mix" ->
                            jsonResponse("""{"kind":"playlist","id":99,"title":"Mix","user":{"username":"Artist"},"track_count":0,"tracks":[]}""")
                        else -> jsonResponse("{}", HttpStatusCode.NotFound)
                    }
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val client = SoundCloudClient(transport) { 1L }
            val track = assertIs<Lookup.Found<SoundCloudResolved>>(
                client.resolveUrl("https://m.soundcloud.com/artist/track?x=1"),
            ).value
            assertEquals("71", assertIs<SoundCloudResolved.Track>(track).track.id)
            val user = assertIs<Lookup.Found<SoundCloudResolved>>(
                client.resolveUrl("https://soundcloud.com/artist"),
            ).value
            assertEquals(88L, assertIs<SoundCloudResolved.User>(user).user.id)
            val playlist = assertIs<Lookup.Found<SoundCloudResolved>>(
                client.resolveUrl("http://soundcloud.com/artist/sets/mix"),
            ).value
            assertEquals("99", assertIs<SoundCloudResolved.Playlist>(playlist).playlist.id)
            assertEquals(Lookup.Invalid(null), client.resolveUrl("https://on.soundcloud.com/abc"))
            assertEquals(Lookup.Missing, client.resolveUrl("https://soundcloud.com/missing"))
        } finally {
            transport.close()
        }
    }
    private fun resolutionTrack(id: String, rendition: String, policy: String = "ALLOW") =
        """{"id":$id,"title":"Fixture","policy":"$policy","streamable":true,"media":{"transcodings":[
            {"url":"https://api-v2.soundcloud.com/media/track/$rendition/progressive","preset":"mp3_1_0","snipped":false,"format":{"protocol":"progressive"}}
        ]}}"""

    @Test fun playbackRetriesWholeResolutionOnlyOnceOnTransientFailure() = runTest { withContext(Dispatchers.Default) {
        val calls = mutableListOf<String>()
        val counts = mutableMapOf<String,Int>()
        val engine = MockEngine { request ->
            if (request.url.host == "soundcloud.com") htmlResponse()
            else {
                val path = request.url.encodedPath
                calls += path
                val count = (counts[path] ?: 0)+1
                counts[path] = count
                when (path) {
                    "/tracks/1" -> if (count == 1) jsonResponse("{}",HttpStatusCode.ServiceUnavailable)
                        else jsonResponse(resolutionTrack("1","one"))
                    "/media/track/one/progressive" -> jsonResponse("""{"url":"https://fixture.sndcdn.com/fresh-one.mp3"}""")
                    "/tracks/2" -> jsonResponse(resolutionTrack("2",if (count == 1) "old-two" else "new-two"))
                    "/media/track/old-two/progressive" -> throw IOException("Synthetic network failure")
                    "/media/track/new-two/progressive" -> jsonResponse("""{"url":"https://fixture.sndcdn.com/fresh-two.mp3"}""")
                    "/tracks/3" -> jsonResponse("{}",HttpStatusCode.ServiceUnavailable)
                    "/tracks/4" -> if (count == 1) jsonResponse("{}",HttpStatusCode.fromValue(425))
                        else jsonResponse(resolutionTrack("4","four"))
                    "/media/track/four/progressive" -> jsonResponse("""{"url":"https://fixture.sndcdn.com/fresh-four.mp3"}""")
                    else -> error("Unexpected synthetic request")
                }
            }
        }
        val net = MusicTransport(engine)
        try {
            val client = SoundCloudClient(net) { 1_000L }
            assertEquals("https://fixture.sndcdn.com/fresh-one.mp3",
                assertIs<Lookup.Found<PlaybackStream>>(client.resolveStream("1")).value.url)
            assertEquals(listOf("/tracks/1","/tracks/1","/media/track/one/progressive"),calls.toList())
            calls.clear()
            assertEquals("https://fixture.sndcdn.com/fresh-two.mp3",
                assertIs<Lookup.Found<PlaybackStream>>(client.resolveStream("2")).value.url)
            assertEquals(listOf("/tracks/2","/media/track/old-two/progressive","/tracks/2","/media/track/new-two/progressive"),calls.toList())
            calls.clear()
            assertEquals(Lookup.Retry(503),client.resolveStream("3"))
            assertEquals(listOf("/tracks/3","/tracks/3"),calls.toList(),"No third full resolver attempt")
            calls.clear()
            assertIs<Lookup.Found<PlaybackStream>>(client.resolveStream("4"))
            assertEquals(listOf("/tracks/4","/tracks/4","/media/track/four/progressive"),calls.toList())
        } finally { net.close() }
    } }

    @Test fun explicitTrackMissingRenditionMissingBlockAuthAndInvalidDoNotRetry() = runTest { withContext(Dispatchers.Default) {
        val calls = mutableListOf<String>()
        val engine = MockEngine { request ->
            if (request.url.host == "soundcloud.com") htmlResponse()
            else {
                val path = request.url.encodedPath
                calls += path
                when (path) {
                    "/tracks/1" -> jsonResponse("{}",HttpStatusCode.NotFound)
                    "/tracks/2" -> jsonResponse(resolutionTrack("2","missing"))
                    "/media/track/missing/progressive" -> jsonResponse("{}",HttpStatusCode.NotFound)
                    "/tracks/3" -> jsonResponse(resolutionTrack("3","blocked","BLOCK"))
                    "/tracks/4" -> jsonResponse("{}",HttpStatusCode.Forbidden)
                    "/tracks/5" -> jsonResponse(resolutionTrack("5","invalid"))
                    "/media/track/invalid/progressive" -> jsonResponse("""{"url":"https://invalid.example/stream"}""")
                    "/tracks/6" -> jsonResponse("{}",HttpStatusCode.Gone)
                    "/tracks/7" -> jsonResponse(resolutionTrack("7","gone"))
                    "/media/track/gone/progressive" -> jsonResponse("{}",HttpStatusCode.Gone)
                    "/search/tracks" -> jsonResponse("{}",HttpStatusCode.Gone)
                    else -> error("Unexpected synthetic request")
                }
            }
        }
        val net = MusicTransport(engine)
        try {
            val client = SoundCloudClient(net) { 1L }
            assertEquals(Lookup.Missing,client.resolveStream("1"))
            assertEquals(Lookup.Retry(404),client.resolveStream("2"),"Missing rendition is not absent track")
            assertEquals(Lookup.Missing,client.resolveStream("3"))
            assertEquals(Lookup.Unauthorized,client.resolveStream("4"))
            assertIs<Lookup.Invalid>(client.resolveStream("5"))
            assertEquals(Lookup.Missing,client.resolveStream("6"),"Track 410 is explicit absence")
            assertEquals(Lookup.Retry(404),client.resolveStream("7"),"Gone selected rendition is not absent track")
            assertEquals(Lookup.Invalid(410),client.searchTracks("fixture"),"Catalog classification is unchanged")
            assertEquals(listOf("/tracks/1","/tracks/2","/media/track/missing/progressive","/tracks/3","/tracks/4",
                "/tracks/5","/media/track/invalid/progressive","/tracks/6","/tracks/7","/media/track/gone/progressive",
                "/search/tracks"),calls.toList())
        } finally { net.close() }
    } }

    @Test fun rateLimitIsMonotonicAndSharedAcrossPlaybackTracksButNotCatalogOrYandex() = runTest { withContext(Dispatchers.Default) {
        var clock = 0L
        var wall = 784111775000L
        var limited = true
        val calls = mutableListOf<String>()
        val engine = MockEngine { request ->
            if (request.url.host == "soundcloud.com") htmlResponse()
            else {
                val path = request.url.encodedPath
                calls += path
                when (path) {
                    "/tracks/1" -> jsonResponse(resolutionTrack("1","rate"))
                    "/media/track/rate/progressive" -> if (limited) respond(
                        "{}",HttpStatusCode.TooManyRequests,headersOf(HttpHeaders.RetryAfter,"120"))
                        else jsonResponse("""{"url":"https://fixture.sndcdn.com/fresh.mp3"}""")
                    "/tracks/2" -> jsonResponse(resolutionTrack("2","two"))
                    "/media/track/two/progressive" -> jsonResponse("""{"url":"https://fixture.sndcdn.com/two.mp3"}""")
                    "/search/tracks" -> jsonResponse("""{"collection":[]}""")
                    "/search" -> jsonResponse("""{"result":{"tracks":{"results":[]}}}""")
                    else -> error("Unexpected synthetic request")
                }
            }
        }
        val net = MusicTransport(engine)
        try {
            val shared = SoundCloudPlaybackRateLimit { clock }
            val client = SoundCloudClient(net,{ wall },shared)
            val anotherClient = SoundCloudClient(net,{ wall },shared)
            assertEquals(Lookup.Retry(429,"120"),client.resolveStream("1"))
            assertEquals(listOf("/tracks/1","/media/track/rate/progressive"),calls.toList())
            clock = 119_001; wall -= 86_400_000L // wall clock rollback does not prolong the monotonic cooldown
            assertEquals(Lookup.Retry(429,"1"),anotherClient.resolveStream("2"))
            assertEquals(2,calls.size)
            assertIs<Lookup.Found<List<SoundCloudTrack>>>(client.searchTracks("fixture"))
            assertIs<Lookup.Found<List<Track>>>(YandexMusic(net) { "fixture-token" }.search("fixture"))
            assertEquals(listOf("/search/tracks","/search"),calls.takeLast(2))
            clock = 120_000L; limited = false
            assertIs<Lookup.Found<PlaybackStream>>(anotherClient.resolveStream("2"))
            assertEquals(listOf("/tracks/2","/media/track/two/progressive"),calls.takeLast(2))
        } finally { net.close() }
    } }

    @Test fun playbackClientIdFetch429DoesNotTryAlternateHostsOrRetry() = runTest { withContext(Dispatchers.Default) {
        var requests = 0
        val net = MusicTransport(MockEngine {
            requests++
            respond("{}",HttpStatusCode.TooManyRequests,headersOf(HttpHeaders.RetryAfter,"3"))
        })
        try {
            val client = SoundCloudClient(net,{ 1L },{ 0L })
            assertEquals(Lookup.Retry(429,"3"),client.resolveStream("1"))
            assertEquals(Lookup.Retry(429,"3"),client.resolveStream("2"))
            assertEquals(1,requests)
        } finally { net.close() }
    } }

    @Test fun cancellationDuringNativeLookupDoesNotResolveAgain() = runTest { withContext(Dispatchers.Default) {
        var trackCalls = 0
        val entered = CompletableDeferred<Unit>()
        val net = MusicTransport(MockEngine { request ->
            if (request.url.host == "soundcloud.com") htmlResponse()
            else {
                trackCalls++
                entered.complete(Unit)
                awaitCancellation()
            }
        })
        try {
            val client = SoundCloudClient(net)
            val operation = launch { client.resolveStream("1") }
            entered.await()
            operation.cancelAndJoin()
            assertEquals(1,trackCalls)
        } finally { net.close() }
    } }

    @Test fun retryAfterParsingIsBoundedAndSupportsHttpDate() {
        assertEquals(120_000L,soundCloudRetryAfterMs("120",0))
        assertEquals(2_000L,soundCloudRetryAfterMs("Sun, 06 Nov 1994 08:49:37 GMT",784111775000L))
        assertEquals(0L,soundCloudRetryAfterMs("0",0))
        assertEquals(86_400_000L,soundCloudRetryAfterMs("9999999999999999999999",0))
        assertEquals(86_400_000L,soundCloudRetryAfterMs("Sun, 06 Nov 1994 08:49:37 GMT",Long.MIN_VALUE))
        assertNull(soundCloudRetryAfterMs("-2",0))
        assertNull(soundCloudRetryAfterMs("invalid",0))
    }

}
