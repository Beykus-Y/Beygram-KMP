package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.LyricWord
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Provider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

class WordLyricsTest {
    private val timed = "[00:01.00]<00:01.00>amber <00:01.50><00:02.00>violet<00:02.50>\n[00:04.00]Plain fixture"

    @Test fun explicitOffsetRangesGapsAndMissingEndNeverInventWords() {
        val parsed = LrcParser.parse(
            "[offset:100]\n[00:01.10]<00:01.10>amber <00:01.60><00:02.10>🎨 violet<00:02.60>\n" +
                "[00:03.10]<00:03.10>last",
        )
        assertEquals(LyricsMode.Synced,parsed.mode)
        assertEquals(listOf(1_000L,3_000L),parsed.lines.map { it.timestampMs })
        val first = parsed.lines.first()
        assertEquals("amber 🎨 violet",first.text)
        assertEquals(listOf(LyricWord(1_000,1_500,0,5),LyricWord(2_000,2_500,6,15)),first.words)
        assertEquals(-1,activeLyricWordIndex(first.words,999L))
        assertEquals(0,activeLyricWordIndex(first.words,1_000L))
        assertEquals(0,activeLyricWordIndex(first.words,1_499L))
        assertEquals(-1,activeLyricWordIndex(first.words,1_500L))
        assertEquals(-1,activeLyricWordIndex(first.words,1_999L))
        assertEquals(1,activeLyricWordIndex(first.words,2_000L))
        assertEquals(-1,activeLyricWordIndex(first.words,2_500L))
        assertEquals(0,activeLyricWordIndex(first.words,1_200L),"Backward seek recomputes from position")
        assertTrue(parsed.lines.last().words.isEmpty(),"A final open cue has no supplied end")
        val doc = LyricsDocument(LyricsMode.Synced,parsed.lines)
        assertEquals("amber 🎨 violet\nlast",doc.copyText())
    }

    @Test fun malformedCuesKeepTextAndLineTimingWithoutUnsafeRanges() {
        for (raw in listOf(
            "[00:01.00]<00:01.50>amber <00:01.25>violet<00:02.50>",
            "[00:01.00]<00:01.00>amber <00:60.00>violet<00:02.50>",
            "[00:01.00]<00:00.50>amber<00:02.50>",
            "[00:01.00]<00:01.00>amber <00:01.00>violet<00:02.50>",
            "[00:01.00]<00:01.00>amber <00:01.0000>violet<00:02.50>",
            "[00:01.00]<00:01.0000>amber",
            "[00:01.00]<00:01.00>amber<00:05.00>\n[00:02.00]\n[00:03.00]violet",
        )) {
            val parsed = LrcParser.parse(raw)
            assertEquals(LyricsMode.Synced,parsed.mode)
            assertEquals(1_000L,parsed.lines.first().timestampMs)
            assertTrue(parsed.lines.all { it.words.isEmpty() })
            assertTrue(parsed.lines.first().text.startsWith("amber"))
            assertTrue(parsed.lines.none { '<' in it.text || '>' in it.text })
        }
        val ambiguous = LrcParser.parse("[00:01.00]<00:01.00>amber <00:01.0000 violet<00:02.50>").lines.single()
        assertTrue(ambiguous.words.isEmpty())
        assertTrue("<00:01.0000 violet" in ambiguous.text,"Do not delete ambiguous incomplete literal text")
        for (marker in listOf("<00:x>", "<00 :01>")) {
            val parsed = LrcParser.parse("[00:01.00]<00:01.00>amber $marker violet<00:02.50>")
            val line = parsed.lines.single()
            assertEquals(LyricsMode.Synced,parsed.mode)
            assertEquals(1_000L,line.timestampMs)
            assertEquals("amber $marker violet",line.text,"Preserve ambiguous literal marker")
            assertTrue(line.words.isEmpty(),"Malformed clock-like syntax must demote the whole line")
        }
        val literal = LrcParser.parse("[00:01.00]<00:01.00>amber <fixture> violet<00:02.50>").lines.single()
        assertEquals("amber <fixture> violet",literal.text)
        assertEquals(listOf(LyricWord(1_000,2_500,0,literal.text.length)),literal.words)
        val metadata = LrcParser.parse("[ti:[00:01]not a line]\n[00:02.00]fixture")
        assertEquals(listOf(LyricsLine(2_000L,"fixture")),metadata.lines)
        assertTrue(LrcParser.parse("[00:01]fixture").lines.single().words.isEmpty())
        assertTrue(LrcParser.parse("plain fixture").lines.single().words.isEmpty())
        assertTrue(LyricsLine(1_000L,"🎨",listOf(LyricWord(1_000,2_000,1,2))).validatedWords().isEmpty())
    }

    @Test fun diskCacheRoundTripAndLegacyOrMalformedWordFieldsKeepLineFallback() {
        val storage = MemoryDisk()
        val at = 1_000L
        val document = LyricsDocument(LyricsMode.Synced,LrcParser.parse(timed).lines,source = LyricsSource.LrcLib)
        val cache = LyricsCache(storage,now = { at })
        cache.put("recording",LyricsFetchResult.Found(document))
        val restored = assertIs<LyricsFetchResult.Found>(LyricsCache(storage,now = { at }).get("recording"))
        assertEquals(document,restored.document)
        assertTrue(restored.document.hasWordTimings)
        storage.values[LyricsCache.hashKey("old")] =
            """{"version":1,"storedAtMs":1000,"ttlMs":100000,"kind":"found","document":{
                "mode":"Synced","source":"YandexMusic","lines":[{"ts":1000,"text":"fixture"}]}}"""
        val old = assertIs<LyricsFetchResult.Found>(LyricsCache(storage,now = { at }).get("old")).document
        assertEquals(listOf(LyricsLine(1_000L,"fixture")),old.lines)
        storage.values[LyricsCache.hashKey("invalid")] =
            """{"version":1,"storedAtMs":1000,"ttlMs":100000,"kind":"found","document":{
                "mode":"Synced","source":"LrcLib","lines":[{"ts":1000,"text":"🎨",
                "words":[{"start":1000,"end":2000,"from":1,"to":2}]}]}}"""
        val invalid = assertIs<LyricsFetchResult.Found>(LyricsCache(storage,now = { at }).get("invalid")).document
        assertEquals(listOf(LyricsLine(1_000L,"🎨")),invalid.lines)
    }

    @Test fun firstPartyLrcPreservesExplicitCuesWithoutNewRequestOrExposingTokenToDownload() = runTest {
        val requests = mutableListOf<String>()
        val transport = MusicTransport(MockEngine { request ->
            requests += request.url.encodedPath
            when (request.url.encodedPath) {
                "/tracks/321/lyrics" -> {
                    assertEquals("OAuth fixture-token",request.headers[HttpHeaders.Authorization])
                    assertEquals("LRC",request.url.parameters["format"])
                    respond("""{"result":{"downloadUrl":"https://cdn.music.yandex.net/synthetic.lrc"}}""",
                        headers = headersOf(HttpHeaders.ContentType,"application/json"))
                }
                "/synthetic.lrc" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    respond(timed)
                }
                else -> error("Unexpected synthetic request")
            }
        })
        try {
            val provider = YandexLyricsProvider(transport,token = { "fixture-token" },signKey = { "fixture-key" })
            val result = assertIs<LyricsFetchResult.Found>(provider.fetch(
                LyricsTrack("Fixture","Artist",provider = Provider.YANDEX,providerId = "321"),
            ))
            assertTrue(result.document.hasWordTimings)
            assertEquals("amber violet",result.document.lines.first().text)
            assertEquals(listOf("/tracks/321/lyrics","/synthetic.lrc"),requests)
        } finally { transport.close() }
    }

    @Test fun externalPreciseCuesRequireSameRecordingButOrdinaryLineFallbackSurvives() = runTest {
        val title = "Fixture alpha beta gamma delta"
        val initial = LyricsTrack(title,"Fixture artist",album = "Fixture album",durationMs = 180_000L,
            provider = Provider.SOUNDCLOUD,providerId = "test",externalLookupPublic = true)
        suspend fun fetch(track: LyricsTrack, candidateTitle: String = title, album: String = "Fixture album",
                          seconds: Int = 180, candidateArtist: String = "Fixture artist"): LyricsDocument {
            val transport = MusicTransport(MockEngine { request ->
                assertEquals("/api/get",request.url.encodedPath)
                respond(buildJsonObject {
                    put("trackName",candidateTitle)
                    put("artistName",candidateArtist)
                    put("albumName",album)
                    put("duration",seconds)
                    put("syncedLyrics",timed)
                }.toString(),headers = headersOf(HttpHeaders.ContentType,"application/json"))
            })
            try {
                return withContext(Dispatchers.Default) {
                    assertIs<LyricsFetchResult.Found>(LrcLibLyricsProvider(transport).fetch(track)).document
                }
            } finally { transport.close() }
        }
        assertTrue(fetch(initial).hasWordTimings)
        assertTrue(fetch(initial,seconds = 178).hasWordTimings)
        assertTrue(fetch(initial.copy(title = "$title (Part One)",artist = "Alpha feat. Beta"),
            candidateTitle = "$title [part one]",candidateArtist = "ALPHA feat Beta").hasWordTimings)
        val demoted = listOf(
            fetch(initial.copy(durationMs = null)),
            fetch(initial.copy(artist = "")),
            fetch(initial,seconds = 183),
            fetch(initial,album = "Different edition"),
            fetch(initial,candidateTitle = "$title echo"),
            fetch(initial.copy(title = "$title (slowed)")),
            fetch(initial.copy(title = "$title (nightcore)")),
            fetch(initial,candidateTitle = "$title (reverb)"),
            fetch(initial.copy(title = "$title (Part One)"),candidateTitle = "$title (Part Two)"),
            fetch(initial.copy(title = "$title (🎨)"),candidateTitle = "$title (🎵)"),
            fetch(initial.copy(title = "$title @fixture")),
            fetch(initial.copy(artist = "Alpha feat. Beta"),candidateArtist = "Alpha feat. Gamma"),
            fetch(initial.copy(album = "Fixture album (Part One)"),album = "Fixture album (Part Two)"),
        )
        for (document in demoted) {
            assertEquals(LyricsMode.Synced,document.mode)
            assertEquals("amber violet",document.lines.first().text)
            assertFalse(document.hasWordTimings)
        }
    }

    @Test fun externalCacheIsRecordingScopedAndCannotBypassExplicitPublicOptIn() = runTest {
        val track = LyricsTrack("Fixture","Artist",album = "Fixture album",durationMs = 180_000L,
            provider = Provider.SOUNDCLOUD,providerId = "same",externalLookupPublic = true)
        val wordDoc = LyricsDocument(LyricsMode.Synced,LrcParser.parse(timed).lines,source = LyricsSource.LrcLib)
        val cache = LyricsCache(now = { 1_000L })
        cache.put("lyrics-policy-v2:external:${track.cacheKey}",LyricsFetchResult.Found(wordDoc))
        var fallbackCalls = 0
        val fallback = object : LyricsProvider {
            override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
                fallbackCalls++
                return LyricsFetchResult.Found(if (track.durationMs == 180_000L) wordDoc else wordDoc.withoutWordTimings())
            }
        }
        val repository = LyricsRepository(fallback = fallback,cache = cache,now = { 1_000L })
        assertEquals(LyricsLoadState.NotFound,repository.load(track))
        assertEquals(0,fallbackCalls)
        assertTrue(assertIs<LyricsLoadState.Ready>(repository.load(track,allowExternalFallback = true)).document.hasWordTimings)
        assertEquals(1,fallbackCalls,"Old external entry must not replay precise cues")
        assertTrue(assertIs<LyricsLoadState.Ready>(repository.load(track,allowExternalFallback = true)).document.hasWordTimings)
        assertEquals(1,fallbackCalls)
        val altered = track.copy(durationMs = 184_000L)
        assertEquals(track.cacheKey,altered.cacheKey)
        assertFalse(assertIs<LyricsLoadState.Ready>(repository.load(altered,allowExternalFallback = true)).document.hasWordTimings)
        assertEquals(2,fallbackCalls)
        assertEquals(LyricsLoadState.NotFound,repository.load(track.copy(externalLookupPublic = false),allowExternalFallback = true))
        assertEquals(2,fallbackCalls)
    }

    private class MemoryDisk : LyricsDiskStorage {
        val values = mutableMapOf<String,String>()
        override fun read(key: String) = values[key]
        override fun write(key: String,value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
}
