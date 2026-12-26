package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.YandexSigning
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsCoreTest {
    @Test
    fun lrcParserHandlesMultipleTimestampsOffsetMetadataAndEnhancedTags() {
        val raw = """
            [ar:Artist]
            [ti:Title]
            [offset:100]
            [00:01.10]<00:01.10>Hello <00:01.60>world
            [00:02.5][00:03.250]Again
            [00:04]Last
        """.trimIndent()
        val parsed = LrcParser.parse(raw)
        assertEquals(LyricsMode.Synced, parsed.mode)
        assertEquals(
            listOf(1_000L, 2_400L, 3_150L, 3_900L),
            parsed.lines.map { it.timestampMs },
        )
        assertEquals(listOf("Hello world", "Again", "Again", "Last"), parsed.lines.map { it.text })
        assertNull(parsed.plainText)
    }

    @Test
    fun lrcParserFallsBackToPlainTextWithoutTimestamps() {
        val parsed = LrcParser.parse("\uFEFF[ar:Artist]\nFirst line\n\n\nSecond line\n")
        assertEquals(LyricsMode.Plain, parsed.mode)
        assertEquals(listOf("First line", "Second line"), parsed.lines.map { it.text })
        assertTrue(parsed.lines.all { it.timestampMs == null })
        assertEquals("First line\n\nSecond line", parsed.plainText)
        assertEquals(LyricsMode.Unavailable, LrcParser.parse("   ").mode)
        assertEquals(LyricsMode.Unavailable, LrcParser.parse("[00:01.00]").mode)
    }

    @Test
    fun activeLineBinarySearchHandlesBoundariesAndPlainDocuments() {
        val doc = LyricsDocument(
            mode = LyricsMode.Synced,
            lines = listOf(
                LyricsLine(1_000L, "one"),
                LyricsLine(2_000L, "two"),
                LyricsLine(2_000L, "two-b"),
                LyricsLine(5_000L, "three"),
            ),
        )
        assertEquals(-1, doc.activeLineIndex(-1L))
        assertEquals(-1, doc.activeLineIndex(999L))
        assertEquals(0, doc.activeLineIndex(1_000L))
        assertEquals(2, doc.activeLineIndex(2_000L))
        assertEquals(2, doc.activeLineIndex(4_999L))
        assertEquals(3, doc.activeLineIndex(5_000L))
        assertEquals(3, doc.activeLineIndex(99_000L))
        val plain = LyricsDocument(LyricsMode.Plain, listOf(LyricsLine(null, "plain")))
        assertEquals(-1, plain.activeLineIndex(1_000L))
        assertEquals(-1, activeLyricLineIndex(emptyList(), 1_000L))
    }

    @Test
    fun cachePersistsToDiskAndHonorsTtl() {
        val storage = FakeDiskStorage()
        var now = 1_000L
        val cache = LyricsCache(disk = storage, now = { now })
        val doc = LyricsDocument(
            mode = LyricsMode.Synced,
            lines = listOf(LyricsLine(1_000L, "line")),
            title = "Song",
            artist = "Artist",
            source = LyricsSource.YandexMusic,
        )
        val result = LyricsFetchResult.Found(doc)
        cache.put("track-key", result, now)

        val restarted = LyricsCache(disk = storage, now = { now })
        val restored = assertIs<LyricsFetchResult.Found>(restarted.get("track-key", now))
        assertEquals(doc, restored.document)

        now += LyricsCache.DEFAULT_FOUND_TTL_MS
        assertNull(restarted.get("track-key", now))
        assertTrue(storage.values.isEmpty())

        val notFoundCache = LyricsCache(disk = storage, now = { now })
        notFoundCache.put("missing", LyricsFetchResult.NotFound, now)
        assertEquals(LyricsFetchResult.NotFound, notFoundCache.get("missing", now))
        notFoundCache.put("error", LyricsFetchResult.Error(true), now)
        assertNull(notFoundCache.get("error", now))
    }

    @Test
    fun yandexProviderSignsRequestFetchesLrcAndFallsBackToText() = runTest {
        val requests = mutableListOf<String>()
        val engine = MockEngine { request ->
            requests += request.url.toString()
            when {
                request.url.encodedPath == "/tracks/123/lyrics" -> {
                    assertEquals("OAuth token-1", request.headers[HttpHeaders.Authorization])
                    val format = request.url.parameters["format"]
                    val timeStamp = request.url.parameters["timeStamp"]
                    assertEquals("1000", timeStamp)
                    assertEquals(
                        YandexSigning.hmacSha256Base64("sign-key", "1231000"),
                        request.url.parameters["sign"],
                    )
                    if (format == "LRC") {
                        respond(
                            """{"result":{"downloadUrl":"https://cdn.music.yandex.net/lyrics.lrc","major":{"name":"Label"}}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond(
                            """{"result":{"downloadUrl":"https://cdn.music.yandex.net/lyrics.txt"}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                request.url.host == "cdn.music.yandex.net" && request.url.encodedPath == "/lyrics.lrc" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    respond("[00:01.00]Hello\n[00:02.50]World")
                }
                request.url.host == "cdn.music.yandex.net" && request.url.encodedPath == "/lyrics.txt" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    respond("Plain line one\nPlain line two")
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val provider = YandexLyricsProvider(
                transport = transport,
                token = { "token-1" },
                signKey = { "sign-key" },
                clock = { 1_000_000L },
            )
            val track = LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "123:album")
            val found = assertIs<LyricsFetchResult.Found>(provider.fetch(track))
            assertEquals(LyricsMode.Synced, found.document.mode)
            assertEquals(listOf("Hello", "World"), found.document.lines.map { it.text })
            assertEquals("Label", found.document.copyrightHolder)
            assertEquals(LyricsSource.YandexMusic, found.document.source)

            // LRC 404 -> TEXT fallback.
            val fallbackEngine = MockEngine { request ->
                when {
                    request.url.encodedPath == "/tracks/123/lyrics" &&
                        request.url.parameters["format"] == "LRC" ->
                        respond("", HttpStatusCode.NotFound)
                    request.url.encodedPath == "/tracks/123/lyrics" &&
                        request.url.parameters["format"] == "TEXT" ->
                        respond("""{"result":{"downloadUrl":"https://cdn.music.yandex.net/lyrics.txt"}}""")
                    request.url.encodedPath == "/lyrics.txt" -> respond("Plain line one\nPlain line two")
                    else -> error("Unexpected request ${request.url}")
                }
            }
            val fallbackTransport = MusicTransport(fallbackEngine)
            try {
                val fallbackProvider = YandexLyricsProvider(
                    transport = fallbackTransport,
                    token = { "token-1" },
                    signKey = { "sign-key" },
                    clock = { 1_000_000L },
                )
                val plain = assertIs<LyricsFetchResult.Found>(fallbackProvider.fetch(track))
                assertEquals(LyricsMode.Plain, plain.document.mode)
                assertEquals("Plain line one\nPlain line two", plain.document.plainText)
            } finally {
                fallbackTransport.close()
            }
        } finally {
            transport.close()
        }
        assertTrue(requests.any { "/tracks/123/lyrics" in it })
    }

    @Test
    fun yandexProviderSendsNothingWithoutSignKeyAndHandlesErrors() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls += 1
            when {
                request.url.encodedPath == "/tracks/123/lyrics" -> respond("", HttpStatusCode.InternalServerError)
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val noKey = YandexLyricsProvider(transport, { "token" }, { "" }, { 1_000_000L })
            assertEquals(LyricsFetchResult.NotFound, noKey.fetch(LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "123")))
            assertEquals(0, calls)

            val provider = YandexLyricsProvider(transport, { "token" }, { "key" }, { 1_000_000L })
            val error = assertIs<LyricsFetchResult.Error>(provider.fetch(LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "123")))
            assertTrue(error.retryable)
        } finally {
            transport.close()
        }
    }

    @Test
    fun lrclibProviderNormalizesMetadataAndFallsBackToSearch() = runTest {
        val requested = mutableListOf<String>()
        val engine = MockEngine { request ->
            requested += request.url.toString()
            when {
                request.url.encodedPath == "/api/get" -> respond("", HttpStatusCode.NotFound)
                request.url.encodedPath == "/api/search" -> {
                    assertEquals("Song", request.url.parameters["track_name"])
                    assertEquals("Artist", request.url.parameters["artist_name"])
                    respond(
                        """
                        [
                          {"trackName":"Other","artistName":"Nobody","duration":200,"syncedLyrics":"[00:01.00]Wrong"},
                          {"trackName":"Song","artistName":"Artist","duration":200,"instrumental":false,
                           "syncedLyrics":"[00:01.00]Line one\n[00:02.00]Line two","plainLyrics":"Line one\nLine two"}
                        ]
                        """.trimIndent(),
                    )
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val provider = LrcLibLyricsProvider(transport)
            val track = LyricsTrack(
                title = "Song [320kbps].mp3",
                artist = "Artist",
                durationMs = 200_000L,
            )
            val found = withContext(Dispatchers.Default) {
                assertIs<LyricsFetchResult.Found>(provider.fetch(track))
            }
            assertEquals(LyricsMode.Synced, found.document.mode)
            assertEquals(listOf("Line one", "Line two"), found.document.lines.map { it.text })
            assertEquals(LyricsSource.LrcLib, found.document.source)
            assertTrue(requested.any { "/api/get" in it })
            assertTrue(requested.any { "/api/search" in it })
        } finally {
            transport.close()
        }
    }

    @Test
    fun lrclibProviderHandlesPlainInstrumentalNotFoundAndServerError() = runTest {
        val plainEngine = MockEngine {
            respond(
                """{"trackName":"Song","artistName":"Artist","duration":200,"plainLyrics":"One\nTwo","syncedLyrics":null,"instrumental":false}""",
            )
        }
        val plainTransport = MusicTransport(plainEngine)
        try {
            val provider = LrcLibLyricsProvider(plainTransport)
            val plain = withContext(Dispatchers.Default) {
                assertIs<LyricsFetchResult.Found>(
                    provider.fetch(LyricsTrack("Song", "Artist", durationMs = 200_000L)),
                )
            }
            assertEquals(LyricsMode.Plain, plain.document.mode)
            assertEquals("One\nTwo", plain.document.plainText)
        } finally {
            plainTransport.close()
        }

        val instrumentalEngine = MockEngine {
            respond(
                """{"trackName":"Song","artistName":"Artist","duration":200,"plainLyrics":null,"syncedLyrics":null,"instrumental":true}""",
            )
        }
        val instrumentalTransport = MusicTransport(instrumentalEngine)
        try {
            val provider = LrcLibLyricsProvider(instrumentalTransport)
            val instrumental = withContext(Dispatchers.Default) {
                assertIs<LyricsFetchResult.Found>(
                    provider.fetch(LyricsTrack("Song", "Artist", durationMs = 200_000L)),
                )
            }
            assertEquals(LyricsMode.Instrumental, instrumental.document.mode)
            assertTrue(instrumental.document.instrumental)
        } finally {
            instrumentalTransport.close()
        }

        val missingEngine = MockEngine { respond("", HttpStatusCode.NotFound) }
        val missingTransport = MusicTransport(missingEngine)
        try {
            val provider = LrcLibLyricsProvider(missingTransport)
            assertEquals(
                LyricsFetchResult.NotFound,
                withContext(Dispatchers.Default) { provider.fetch(LyricsTrack("Song", "Artist")) },
            )
        } finally {
            missingTransport.close()
        }

        val errorEngine = MockEngine { respond("", HttpStatusCode.ServiceUnavailable) }
        val errorTransport = MusicTransport(errorEngine)
        try {
            val provider = LrcLibLyricsProvider(errorTransport)
            val error = assertIs<LyricsFetchResult.Error>(provider.fetch(LyricsTrack("Song", "Artist")))
            assertTrue(error.retryable)
        } finally {
            errorTransport.close()
        }
    }

    @Test
    fun lrclibProviderTimesOutSafely() = runTest {
        val engine = MockEngine {
            delay(5_000)
            respond("""{"trackName":"Song","artistName":"Artist","plainLyrics":"Late"}""")
        }
        val transport = MusicTransport(engine)
        try {
            val provider = LrcLibLyricsProvider(transport, timeoutMs = 50L)
            val error = withContext(Dispatchers.Default) {
                assertIs<LyricsFetchResult.Error>(provider.fetch(LyricsTrack("Song", "Artist")))
            }
            assertTrue(error.retryable)
        } finally {
            transport.close()
        }
    }

    @Test
    fun repositoryUsesFallbackDeduplicatesParallelRequestsAndCaches() = runTest {
        var primaryCalls = 0
        var fallbackCalls = 0
        val primary = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
                primaryCalls += 1
                delay(50)
                return LyricsFetchResult.NotFound
            }
        }
        val fallback = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
                fallbackCalls += 1
                delay(50)
                return LyricsFetchResult.Found(
                    LyricsDocument(
                        mode = LyricsMode.Plain,
                        lines = listOf(LyricsLine(null, "Fallback")),
                        plainText = "Fallback",
                        source = LyricsSource.LrcLib,
                    ),
                )
            }
        }
        val repository = LyricsRepository(primary = primary, fallback = fallback)
        val track = LyricsTrack("Song", "Artist", externalLookupPublic = true)
        val results = listOf(
            async { repository.load(track, allowExternalFallback = true) },
            async { repository.load(track, allowExternalFallback = true) },
            async { repository.load(track, allowExternalFallback = true) },
        ).awaitAll()
        assertTrue(results.all { it is LyricsLoadState.Ready })
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)

        // Cached result is returned without another provider call.
        assertIs<LyricsLoadState.Ready>(repository.load(track, allowExternalFallback = true))
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)

        // Force refresh bypasses the cache.
        assertIs<LyricsLoadState.Ready>(repository.load(track, forceRefresh = true, allowExternalFallback = true))
        assertEquals(2, primaryCalls)
        assertEquals(2, fallbackCalls)
    }

    @Test
    fun externalLyricsRequirePublicMetadataAndOptInAndDoNotReuseOldCache() = runTest {
        var calls = 0
        val public = LyricsTrack("fixture song", "fixture artist", externalLookupPublic = true)
        val unknown = public.copy(externalLookupPublic = false)
        val doc = LyricsDocument(mode = LyricsMode.Plain, lines = listOf(LyricsLine(null, "Synthetic line")),
            plainText = "Synthetic line", source = LyricsSource.LrcLib)
        val cache = LyricsCache().apply { put(public.cacheKey, LyricsFetchResult.Found(doc)) }
        val fallback = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
                calls++
                assertTrue(track.externalLookupPublic)
                return LyricsFetchResult.Found(doc)
            }
        }
        val repository = LyricsRepository(fallback = fallback, cache = cache)
        assertEquals(LyricsLoadState.NotFound, repository.load(unknown, allowExternalFallback = true))
        assertEquals(LyricsLoadState.NotFound, repository.load(public))
        assertEquals(0, calls)
        assertIs<LyricsLoadState.Ready>(repository.load(public, allowExternalFallback = true))
        assertEquals(1, calls)
        assertEquals(LyricsLoadState.NotFound, repository.load(public))
        assertEquals(LyricsLoadState.NotFound, repository.load(unknown, forceRefresh = true, allowExternalFallback = true))
        assertEquals(1, calls)
        // A provider's own lyrics lookup remains enabled without third-party metadata permission.
        val primary = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack) = LyricsFetchResult.Found(doc.copy(source = LyricsSource.YandexMusic))
        }
        val firstParty = LyricsRepository(primary = primary, fallback = fallback)
        assertIs<LyricsLoadState.Ready>(firstParty.load(LyricsTrack("fixture", provider = Provider.YANDEX, providerId = "1")))
        assertEquals(1, calls)
    }

    @Test
    fun repositoryReturnsNotFoundAndDoesNotCacheErrors() = runTest {
        var calls = 0
        val provider = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
                calls += 1
                return if (calls == 1) LyricsFetchResult.Error(retryable = true) else LyricsFetchResult.NotFound
            }
        }
        val repository = LyricsRepository(primary = provider)
        val track = LyricsTrack("Song", "Artist")
        val first = assertIs<LyricsLoadState.Error>(repository.load(track))
        assertTrue(first.retryable)
        assertEquals(LyricsLoadState.NotFound, repository.load(track))
        assertEquals(2, calls)
        assertEquals(LyricsLoadState.NotFound, repository.load(track))
        assertEquals(2, calls)
    }

    @Test
    fun yandexLyricsRefreshesTokenOn401AndRetriesWithFreshToken() = runTest {
        var refreshCalls = 0
        val seenAuth = mutableListOf<String?>()
        val engine = MockEngine { request ->
            seenAuth += request.headers[HttpHeaders.Authorization]
            when (request.url.encodedPath) {
                "/tracks/555/lyrics" -> if (request.headers[HttpHeaders.Authorization] == "OAuth new-token") {
                    respond(
                        """{"result":{"downloadUrl":"https://cdn.music.yandex.net/lyrics.lrc"}}""",
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                } else {
                    respond("", HttpStatusCode.Unauthorized)
                }
                "/lyrics.lrc" -> respond("[00:01.00]Refreshed line")
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val provider = YandexLyricsProvider(
                transport = transport,
                token = { "old-token" },
                signKey = { "sign-key" },
                clock = { 1_000_000L },
                refreshToken = { refreshCalls++; "new-token" },
            )
            val result = provider.fetch(LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "555"))
            val found = assertIs<LyricsFetchResult.Found>(result)
            assertTrue(found.document.isSynced)
            assertEquals("Refreshed line", found.document.lines.single().text)
            assertEquals(1, refreshCalls)
            assertTrue(seenAuth.contains("OAuth new-token"))
        } finally {
            transport.close()
        }
    }

    @Test
    fun yandexLyricsFollows302RedirectOnlyToYandexHttps() = runTest {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/tracks/777/lyrics" -> respond(
                    """{"result":{"downloadUrl":"https://cdn.music.yandex.net/redirect"}}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "/redirect" -> respond(
                    "",
                    HttpStatusCode.Found,
                    headersOf(HttpHeaders.Location, "https://cdn.music.yandex.net/final.lrc"),
                )
                "/final.lrc" -> respond("[00:02.00]Redirected line")
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val provider = YandexLyricsProvider(
                transport = transport,
                token = { "token" },
                signKey = { "sign-key" },
                clock = { 1_000_000L },
            )
            val result = provider.fetch(LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "777"))
            val found = assertIs<LyricsFetchResult.Found>(result)
            assertEquals("Redirected line", found.document.lines.single().text)
            assertTrue("/final.lrc" in paths)
        } finally {
            transport.close()
        }
    }

    @Test
    fun yandexLyricsRejectsHttpOrForeignDownloadLinks() = runTest {
        for (link in listOf("http://cdn.music.yandex.net/lyrics.lrc", "https://evil.example/lyrics.lrc")) {
            val engine = MockEngine { request ->
                if (request.url.encodedPath == "/tracks/888/lyrics") {
                    respond(
                        """{"result":{"downloadUrl":"$link"}}""",
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                } else {
                    error("Download link must be rejected before any request: ${request.url}")
                }
            }
            val transport = MusicTransport(engine)
            try {
                val provider = YandexLyricsProvider(
                    transport = transport,
                    token = { "token-1" },
                    signKey = { "sign-key" },
                    clock = { 1_000_000L },
                )
                val result = provider.fetch(LyricsTrack("Song", "Artist", provider = Provider.YANDEX, providerId = "888"))
                assertIs<LyricsFetchResult.Error>(result)
            } finally {
                transport.close()
            }
        }
    }

    @Test
    fun lyricsCacheClearAlsoRemovesDiskEntriesAndStaysConsistent() {
        val disk = FakeDiskStorage()
        val cache = LyricsCache(disk = disk, now = { 1_000L })
        val document = LyricsDocument(
            mode = LyricsMode.Plain,
            lines = listOf(LyricsLine(null, "line")),
            plainText = "line",
        )
        cache.put("key", LyricsFetchResult.Found(document), 1_000L)
        assertEquals(1, disk.values.size)
        cache.clear()
        assertTrue(disk.values.isEmpty(), "clear() must also drop persisted lyrics entries")
        assertEquals(null, cache.get("key", 1_000L))
    }

    private class FakeDiskStorage : LyricsDiskStorage {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) {
            values[key] = value
        }
        override fun remove(key: String) {
            values.remove(key)
        }
    }
}
