package com.beykus.beygram.kmp.music

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class MusicCoreTest {
    private val a = Track(TrackId(Provider.YANDEX, "1"), "First", "Artist")
    private val b = Track(TrackId(Provider.SOUNDCLOUD, "1"), "Second", "Artist")

    @Test fun mixRequiresMeasuredAlignmentAndNativeAvailability() {
        assertFalse(BgMixAlignmentResult(false, emptyList()).safeToHandOver)
        assertFalse(BgMixAlignmentResult(false, listOf(Long.MIN_VALUE)).safeToHandOver)
        assertTrue(BgMixAlignmentResult(false, listOf(-300)).safeToHandOver)
        assertNull(openBgMix(BgMixFactory { null }))
    }

    @Test fun lrclibKeepsRealWordTimingsAndOffsets() {
        val lines = Lyrics(null, "[offset:100]\n[00:01.10]<00:01.10>Hi <00:01.60>there<00:02.10>", false).timedLines()
        assertEquals("Hi there", lines.single().text)
        assertEquals(1000L, lines.single().startMs)
        assertEquals(listOf(1000L, 1500L), lines.single().words.map { it.startMs })
        assertEquals(2000L, lines.single().words.last().endMs)
        assertTrue(Lyrics("Plain only", null, false).timedLines().isEmpty())
    }

    @Test fun repeatedLrcLinesRespectSharedWorkBudgetWithoutInventedTimings() {
        val tiny = "[00:01][00:02]hello"
        assertEquals(2, EnhancedLrcParser.parseBounded(tiny, 2, 10).second.size)
        assertEquals(LyricsSyncMode.Plain to emptyList(), EnhancedLrcParser.parseBounded(tiny, 2, 9))
        assertEquals(LyricsSyncMode.Plain to emptyList(), EnhancedLrcParser.parseBounded(tiny, 1, 10))
    }

    @Test fun queueRejectsStalePagesAndKeepsPlayingSelection() {
        val q = PlaybackQueue()
        val old = q.replace(42, listOf(a))
        assertTrue(q.append(old, listOf(a, b)))
        assertEquals(a, q.current)
        assertEquals(b, q.move(1))
        val now = q.replace(42, listOf(b, b))
        assertFalse(q.append(old, listOf(a)))
        assertEquals(listOf(b), q.snapshot())
        q.clear()
        assertFalse(q.append(now, listOf(a)))
        assertNull(q.current)
    }

    @Test fun kineticIncomingLandsOnTheLineAndHonorsWidth() {
        for (transition in KineticTransition.entries) {
            val pose = incomingTransform(transition, 1f, KineticViewport(720,1560))
            assertEquals(0f, kotlin.math.abs(pose.offset.x))
            assertEquals(0f, kotlin.math.abs(pose.offset.y))
            assertEquals(1f, pose.scale, 0.0001f)
        }
        assertEquals(KineticTransition.Lift, kineticEffectiveTransition(KineticTransition.SlideLeft, 80f, 100))
    }

    @Test fun streamKeepsExplicitHlsAndNeverExportsAuthorization() = runTest {
        val engine = MockEngine { request ->
            assertEquals("/tracks/soundcloud:tracks:71/streams", request.url.encodedPath)
            assertEquals("OAuth synthetic", request.headers[HttpHeaders.Authorization])
            respond("""{"hls_aac_160_url":"https://evil.invalid/track","hls_aac_96_url":"https://playback.media-streaming.soundcloud.cloud/path?sig=private"}""")
        }
        val transport = MusicTransport(engine)
        try {
            val result = SoundCloud(transport) { "synthetic" }.resolve(TrackId(Provider.SOUNDCLOUD, "71"))
            val stream = assertIs<Lookup.Found<PlaybackStream>>(result).value
            assertTrue(stream.isHls)
            assertFalse(stream.previewOnly)
            assertFalse(stream.toString().contains("private"))
        } finally { transport.close() }
    }

    @Test fun timelineHonorsOverlapsGapsAndSeekBackwards() {
        val first = LyricCue(10, 50, "one")
        val second = LyricCue(20, 32, "two")
        val t = KineticTimeline(listOf(second, first, LyricCue(70, 71, "three")))
        assertEquals(first, t.at(10))
        assertEquals(second, t.at(22))
        assertEquals(first, t.at(32))
        assertNull(t.at(50))
        assertNull(t.at(-1))
        assertEquals(first, t.at(19))
    }

    @Test fun hitsCorrectProvidersAndNeverCrossesAccountHeaders() = runTest {
        val hosts = mutableListOf<String>()
        val engine = MockEngine { request ->
            hosts += request.url.host
            val payload = when(request.url.host) {
                "api.music.yandex.net" -> {
                    assertEquals("OAuth account-a", request.headers[HttpHeaders.Authorization])
                    assertEquals("a & b",request.url.parameters["text"])
                    """{"result":{"tracks":{"results":[{"id":123,"title":"A","artists":[{"name":"B"}],"durationMs":111}]}}}"""
                }
                "api.soundcloud.com" -> {
                    assertEquals("OAuth account-b", request.headers[HttpHeaders.Authorization])
                    assertEquals("a & b",request.url.parameters["q"])
                    """{"collection":[{"urn":"soundcloud:tracks:123","title":"A","user":{"username":"B"},"duration":222,"sharing":"public"}]}"""
                }
                "lrclib.net" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals("B",request.url.parameters["artist_name"])
                    """{"plainLyrics":"a","syncedLyrics":null,"instrumental":false}"""
                }
                else -> error("Unexpected destination")
            }
            respond(payload)
        }
        val transport = MusicTransport(engine)
        try {
            val identity = LyricsIdentity(" A ", "B", null, 100_000, false, false, true, true)
            val lrclib = LrcLib(transport) { true }
            assertEquals(Lookup.Unauthorized, LrcLib(transport) { false }.lookup(identity))
            assertEquals(Lookup.Unauthorized, lrclib.lookup(identity.copy(protectedChat = null)))
            assertEquals(Lookup.Unauthorized, lrclib.lookup(identity.copy(systemPrivate = true)))
            assertEquals(Lookup.Unauthorized, SoundCloud(transport) { null }.search("test"))
            assertTrue(hosts.isEmpty())
            val ya = assertIs<Lookup.Found<List<Track>>>(YandexMusic(transport) { "account-a" }.search("a & b")).value.single()
            assertEquals(Track(TrackId(Provider.YANDEX, "123"), "A", "B", 111), ya)
            val sc = assertIs<Lookup.Found<List<Track>>>(SoundCloud(transport) { "account-b" }.search("a & b")).value.single()
            assertEquals(Track(TrackId(Provider.SOUNDCLOUD, "soundcloud:tracks:123"), "A", "B", 222, CatalogVisibility.PUBLIC), sc)
            val lyrics = lrclib.lookup(identity)
            assertEquals(Lookup.Found(Lyrics("a", null, false)), lyrics)
            assertEquals(listOf("api.music.yandex.net","api.soundcloud.com","lrclib.net"),hosts)
        } finally { transport.close() }
    }

    @Test fun retryAfterDoesNotPoisonLookupAndRedirectDoesNotForwardAuth() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            assertEquals("api.soundcloud.com", request.url.host)
            when (++calls) {
                1 -> respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "4"))
                2 -> respond("", HttpStatusCode.TemporaryRedirect, headersOf("Location", "https://other.invalid/"))
                else -> respond("[]")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val catalog = SoundCloud(transport) { "synthetic" }
            assertEquals(Lookup.Retry(429, "4"), catalog.search("x"))
            assertEquals(Lookup.Invalid(307), catalog.search("x"))
            assertEquals(Lookup.Found(emptyList()), catalog.search("x"))
            assertEquals(3, calls)
        } finally { transport.close() }
    }
}
