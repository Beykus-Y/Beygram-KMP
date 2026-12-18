package com.beykus.beygram.kmp.music

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

private fun requestBodyText(body: OutgoingContent): String = when (body) {
    is TextContent -> body.text
    is OutgoingContent.ByteArrayContent -> body.bytes().decodeToString()
    else -> error("Unsupported request body")
}

private val testConfig = YandexMusicConfig(
    clientId = "test-client-id",
    clientSecret = "test-client-secret",
    mp3Salt = "test-mp3-salt",
    signKey = "test-sign-key",
)

class YandexMusicTest {
    @Test fun signingVectorsMatchRfcAndReferenceFormula() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", YandexSigning.md5Hex("abc"))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", YandexSigning.md5Hex(""))
        assertEquals("aGVsbG8=", YandexSigning.base64("hello".encodeToByteArray()))
        assertEquals("", YandexSigning.base64(ByteArray(0)))
        assertEquals(
            "W9zBRr9gdU5qBCQmCJV1x1oAPwidJzmDnexYuWTsOEM=",
            YandexSigning.hmacSha256Base64("Jefe", "what do ya want for nothing?"),
        )
        val key20 = ByteArray(20) { 0x0b }.decodeToString()
        assertEquals(
            "sDRMYdjbOFNcqK/OrwvxK4gdwgDJgz2nJuk3bC4yz/c=",
            YandexSigning.hmacSha256Base64(key20, "Hi There"),
        )
        assertEquals(
            "6XX0ag0oUjU703+VFcTBT0HLs7VhuniZ3YX9KoqfCa4",
            YandexSigning.fileInfoSign("123", "1700000000123", "nq", "mp3,aac,he-aac", "raw", "test-sign-key"),
        )
    }

    @Test fun downloadXmlParsingAndDirectLink() {
        val info = YandexSigning.DownloadInfo("strm-1.strm.yandex.net", "/abc", "123", "xyz")
        assertEquals(
            "https://strm-1.strm.yandex.net/get-mp3/f28b2fc1fb3c6e3f02f8cdb5301e6866/123/abc",
            YandexSigning.directLink(info, "test-mp3-salt"),
        )
        assertFailsWith<IllegalArgumentException> { YandexSigning.directLink(info, "") }
        val xml = "<download-info><host>strm-1.strm.yandex.net</host><path><![CDATA[/abc]]></path><ts>123</ts><s>xyz</s></download-info>"
        assertEquals(info, YandexSigning.parseDownloadInfo(xml))
        assertNull(
            YandexSigning.parseDownloadInfo(
                "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><download-info><host>h.example</host><path>/p</path><ts>1</ts><s>2</s></download-info>",
            ),
        )
        assertNull(YandexSigning.parseDownloadInfo("<download-info><host>h.example</host></download-info>"))
        assertNull(
            YandexSigning.parseDownloadInfo(
                "<download-info><host>bad host/path</host><path>/p</path><ts>1</ts><s>2</s></download-info>",
            ),
        )
        assertTrue(YandexSigning.isYandexHttps("https://storage.mds.yandex.net/get-mp3/a"))
        assertTrue(YandexSigning.isYandexHttps("https://yandex.ru/a"))
        assertFalse(YandexSigning.isYandexHttps("http://storage.mds.yandex.net/a"))
        assertFalse(YandexSigning.isYandexHttps("https://yandex.net.evil.example/a"))
        assertFalse(YandexSigning.isYandexHttps("https://user@storage.mds.yandex.net/a"))
        assertFalse(YandexSigning.isYandexHttps("https://storage.mds.yandex.net/a#frag"))
        assertFalse(YandexSigning.isYandexHttps("https://storage.mds.yandex.net:8443/a"))
    }

    @Test fun oauthDeviceCodePollSlowDownRefreshAndErrors() = runTest {
        var tokenCalls = 0
        val engine = MockEngine { request ->
            val body = requestBodyText(request.body)
            val path = request.url.encodedPath
            when {
                request.url.host == "oauth.yandex.ru" && path == "/device/code" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertTrue(request.body.contentType.toString().startsWith("application/x-www-form-urlencoded"))
                    assertTrue("client_id=test-client-id" in body)
                    assertFalse("client_secret" in body)
                    assertTrue("device_id=device-1" in body)
                    assertTrue("device_name=BeyGram" in body)
                    respond(
                        """{"device_code":"dev-secret","user_code":"ABCD-EFGH","verification_url":"https://yandex.ru/device","expires_in":300,"interval":5}""",
                    )
                }
                request.url.host == "oauth.yandex.ru" && path == "/token" -> {
                    assertTrue("client_secret=test-client-secret" in body)
                    when (++tokenCalls) {
                        1 -> {
                            assertTrue("grant_type=device_code" in body && "code=dev-secret" in body)
                            respond("""{"error":"authorization_pending"}""", HttpStatusCode.BadRequest)
                        }
                        2 -> respond("""{"error":"slow_down"}""", HttpStatusCode.BadRequest)
                        3 -> respond("""{"access_token":"access-1","refresh_token":"refresh-1","expires_in":3600}""")
                        4 -> {
                            assertTrue("grant_type=refresh_token" in body && "refresh_token=refresh-1" in body)
                            respond("""{"access_token":"access-2","refresh_token":"refresh-2","expires_in":7200}""")
                        }
                        5 -> respond("""{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
                        6 -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "7"))
                        7 -> respond("""{"error":"access_denied"}""", HttpStatusCode.BadRequest)
                        8 -> respond("""{"error":"expired_token"}""", HttpStatusCode.BadRequest)
                        else -> error("Unexpected token call")
                    }
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val oauth = YandexOAuth(transport) { 1_000_000L }
            val code = assertIs<Lookup.Found<YandexDeviceCode>>(oauth.requestDeviceCode(testConfig, "device-1")).value
            assertEquals("dev-secret", code.deviceCode)
            assertEquals("ABCD-EFGH", code.userCode)
            assertEquals("https://yandex.ru/device", code.verificationUrl)
            assertEquals(300, code.expiresInSec)
            assertEquals(5, code.intervalSec)
            assertFalse("dev-secret" in code.toString())
            assertEquals(YandexPollOutcome.Pending, oauth.pollToken(testConfig, code.deviceCode))
            assertEquals(YandexPollOutcome.SlowDown, oauth.pollToken(testConfig, code.deviceCode))
            val tokens = assertIs<YandexPollOutcome.Tokens>(oauth.pollToken(testConfig, code.deviceCode)).tokens
            assertEquals("access-1", tokens.accessToken)
            assertEquals("refresh-1", tokens.refreshToken)
            assertEquals(1_000_000L + 3_600_000L, tokens.expiresAtMs)
            assertFalse("access-1" in tokens.toString())
            assertFalse("refresh-1" in tokens.toString())
            val refreshed = assertIs<Lookup.Found<YandexTokens>>(oauth.refresh(testConfig, "refresh-1")).value
            assertEquals("access-2", refreshed.accessToken)
            assertEquals("refresh-2", refreshed.refreshToken)
            assertEquals(1_000_000L + 7_200_000L, refreshed.expiresAtMs)
            assertFalse("access-2" in refreshed.toString())
            assertEquals(Lookup.Unauthorized, oauth.refresh(testConfig, "refresh-1"))
            assertEquals(Lookup.Retry(429, "7"), oauth.refresh(testConfig, "refresh-1"))
            assertEquals(YandexPollOutcome.AccessDenied, oauth.pollToken(testConfig, "dev-secret"))
            assertEquals(YandexPollOutcome.Expired, oauth.pollToken(testConfig, "dev-secret"))
            assertEquals(Lookup.Invalid(null), oauth.requestDeviceCode(YandexMusicConfig(), "device-1"))
        } finally {
            transport.close()
        }
    }

    @Test fun oauthRateLimitAndNotConfigured() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            when (request.url.encodedPath) {
                "/device/code" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "7"))
                "/token" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "4"))
                else -> error("Unexpected request")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val oauth = YandexOAuth(transport)
            assertEquals(Lookup.Retry(429, "7"), oauth.requestDeviceCode(testConfig, "device-1"))
            assertEquals(YandexPollOutcome.Failed(429, "4"), oauth.pollToken(testConfig, "code"))
            val before = calls
            assertEquals(Lookup.Invalid(null), oauth.requestDeviceCode(YandexMusicConfig(), "device-1"))
            assertEquals(YandexPollOutcome.Failed(null), oauth.pollToken(YandexMusicConfig(), "code"))
            assertEquals(Lookup.Invalid(null), oauth.refresh(YandexMusicConfig(), "refresh"))
            assertEquals(before, calls)
        } finally {
            transport.close()
        }
    }

    @Test fun resolveUsesBestFullMp3DownloadInfoXmlAndDirectLink() = runTest {
        var xmlCalls = 0
        val engine = MockEngine { request ->
            when {
                request.url.host == "api.music.yandex.net" && request.url.encodedPath == "/tracks/42/download-info" -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("OAuth access-a", request.headers[HttpHeaders.Authorization])
                    assertEquals("okhttp/4.12.0", request.headers["User-Agent"])
                    assertEquals("YandexMusicAndroid/24024312", request.headers["X-Yandex-Music-Client"])
                    respond(
                        """{"result":[
                            {"codec":"mp3","bitrateInKbps":128,"preview":true,"direct":false,"downloadInfoUrl":"https://strm-bad.strm.yandex.net/x.xml"},
                            {"codec":"aac","bitrateInKbps":256,"preview":false,"direct":true,"downloadInfoUrl":"https://strm-other.strm.yandex.net/a.aac"},
                            {"codec":"mp3","bitrateInKbps":192,"preview":false,"direct":false,"downloadInfoUrl":"https://strm-1.strm.yandex.net/info.xml"},
                            {"codec":"mp3","bitrateInKbps":320,"preview":true,"direct":false,"downloadInfoUrl":"https://strm-2.strm.yandex.net/preview.xml"}
                        ]}""",
                    )
                }
                request.url.host == "strm-1.strm.yandex.net" && request.url.encodedPath == "/info.xml" -> {
                    xmlCalls++
                    assertEquals(HttpMethod.Get, request.method)
                    assertNull(request.headers[HttpHeaders.Authorization])
                    respond(
                        "<download-info><host>strm-9.strm.yandex.net</host><path>/abc.mp3</path><ts>111</ts><s>xyz</s></download-info>",
                    )
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val music = YandexMusic(transport, testConfig) { "access-a" }
            val stream = assertIs<Lookup.Found<PlaybackStream>>(
                music.resolve(TrackId(Provider.YANDEX, "42:999")),
            ).value
            val expected = "https://strm-9.strm.yandex.net/get-mp3/" +
                YandexSigning.md5Hex("test-mp3-salt" + "abc.mp3" + "xyz") + "/111/abc.mp3"
            assertEquals(expected, stream.url)
            assertFalse(stream.isHls)
            assertFalse(stream.previewOnly)
            assertFalse(stream.toString().contains("get-mp3"))
            assertEquals(1, xmlCalls)
        } finally {
            transport.close()
        }
    }

    @Test fun resolveDirectDownloadInfoAndRejectsPreviewOnlyOrWrongProvider() = runTest {
        val directEngine = MockEngine { request ->
            assertEquals("/tracks/5/download-info", request.url.encodedPath)
            respond(
                """{"result":[{"codec":"mp3","bitrateInKbps":192,"preview":false,"direct":true,"downloadInfoUrl":"https://strm-3.strm.yandex.net/direct.mp3?sig=secret"}]}""",
            )
        }
        val directTransport = MusicTransport(directEngine)
        try {
            val stream = assertIs<Lookup.Found<PlaybackStream>>(
                YandexMusic(directTransport, testConfig) { "access-a" }.resolve(TrackId(Provider.YANDEX, "5")),
            ).value
            assertEquals("https://strm-3.strm.yandex.net/direct.mp3?sig=secret", stream.url)
            assertFalse(stream.previewOnly)
            assertFalse(stream.toString().contains("secret"))
        } finally {
            directTransport.close()
        }

        var calls = 0
        val previewEngine = MockEngine { _ ->
            calls++
            respond(
                """{"result":[{"codec":"mp3","bitrateInKbps":320,"preview":true,"direct":true,"downloadInfoUrl":"https://strm-3.strm.yandex.net/preview.mp3"}]}""",
            )
        }
        val previewTransport = MusicTransport(previewEngine)
        try {
            val noKeys = YandexMusic(previewTransport, YandexMusicConfig(mp3Salt = "test-mp3-salt")) { "access-a" }
            assertEquals(Lookup.Missing, noKeys.resolve(TrackId(Provider.YANDEX, "6")))
            assertEquals(1, calls)
            val wrong = YandexMusic(previewTransport, testConfig) { "access-a" }
                .resolve(TrackId(Provider.SOUNDCLOUD, "6"))
            assertEquals(Lookup.Invalid(null), wrong)
            assertEquals(1, calls)
        } finally {
            previewTransport.close()
        }
    }

    @Test fun resolveFallsBackToSignedFileInfo() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/tracks/77/download-info" -> respond("""{"result":[]}""")
                "/get-file-info" -> {
                    assertEquals("OAuth access-a", request.headers[HttpHeaders.Authorization])
                    assertEquals("okhttp/4.12.0", request.headers["User-Agent"])
                    val p = request.url.parameters
                    assertEquals("77", p["trackId"])
                    assertEquals("nq", p["quality"])
                    assertEquals("mp3,aac,he-aac", p["codecs"])
                    assertEquals("raw", p["transports"])
                    val ts = p["ts"] ?: error("Missing ts")
                    assertEquals(
                        YandexSigning.fileInfoSign("77", ts, "nq", "mp3,aac,he-aac", "raw", "test-sign-key"),
                        p["sign"],
                    )
                    respond(
                        """{"result":{"downloadInfo":{"codec":"mp3","bitrateInKbps":320,"quality":"nq",
                            "url":"https://strm-4.strm.yandex.net/get-mp3/a.mp3?sig=secret","preview":false,"encrypted":false}}}""",
                    )
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val stream = assertIs<Lookup.Found<PlaybackStream>>(
                YandexMusic(transport, testConfig) { "access-a" }.resolve(TrackId(Provider.YANDEX, "77:999")),
            ).value
            assertEquals("https://strm-4.strm.yandex.net/get-mp3/a.mp3?sig=secret", stream.url)
            assertFalse(stream.previewOnly)
            assertFalse(stream.isHls)
            assertFalse(stream.toString().contains("secret"))
            assertFalse(stream.toString().contains("yandex"))
        } finally {
            transport.close()
        }
    }

    @Test fun fileInfoRejectsProtectedPreviewForeignAndMismatchedAnswers() = runTest {
        val badAnswers = listOf(
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","encrypted":true,"url":"https://strm-1.strm.yandex.net/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","key":"secret","url":"https://strm-1.strm.yandex.net/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","encryptionKey":"secret","url":"https://strm-1.strm.yandex.net/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","preview":true,"url":"https://strm-1.strm.yandex.net/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","url":"https://evil.example/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","url":"http://strm-1.strm.yandex.net/a.mp3"}}}""",
            """{"result":{"downloadInfo":{"codec":"mp3","quality":"nq","url":"https://user@strm-1.strm.yandex.net/a.mp3"}}}""",
        )
        for (bad in badAnswers) {
            val engine = MockEngine { request ->
                when (request.url.encodedPath) {
                    "/tracks/5/download-info" -> respond("""{"result":[]}""")
                    "/get-file-info" -> respond(bad)
                    else -> error("Unexpected request ${request.url}")
                }
            }
            val transport = MusicTransport(engine)
            try {
                val music = YandexMusic(transport, testConfig) { "access-a" }
                assertEquals(Lookup.Invalid(null), music.resolve(TrackId(Provider.YANDEX, "5")))
            } finally {
                transport.close()
            }
        }
        val mismatchEngine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/tracks/5/download-info" -> respond("""{"result":[]}""")
                "/get-file-info" -> respond(
                    """{"result":{"downloadInfo":{"codec":"mp3","quality":"karaoke","url":"https://strm-1.strm.yandex.net/a.mp3"}}}""",
                )
                else -> error("Unexpected request ${request.url}")
            }
        }
        val mismatchTransport = MusicTransport(mismatchEngine)
        try {
            val music = YandexMusic(mismatchTransport, testConfig) { "access-a" }
            assertEquals(Lookup.Missing, music.resolve(TrackId(Provider.YANDEX, "5")))
        } finally {
            mismatchTransport.close()
        }
    }

    @Test fun resolveHandlesUnauthorizedRateLimitAndMissingToken() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            when (request.url.encodedPath) {
                "/tracks/1/download-info" -> respond("", HttpStatusCode.Unauthorized)
                "/tracks/2/download-info" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "2"))
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val withToken = YandexMusic(transport, testConfig) { "access-a" }
            assertEquals(Lookup.Unauthorized, withToken.resolve(TrackId(Provider.YANDEX, "1")))
            assertEquals(Lookup.Retry(429, "2"), withToken.resolve(TrackId(Provider.YANDEX, "2")))
            assertEquals(2, calls)
            assertEquals(Lookup.Unauthorized, YandexMusic(transport, testConfig) { null }.resolve(TrackId(Provider.YANDEX, "3")))
            assertEquals(2, calls)
            assertEquals(Lookup.Invalid(null), withToken.resolve(TrackId(Provider.YANDEX, "bad/id")))
            assertEquals(2, calls)
        } finally {
            transport.close()
        }
    }

    @Test fun searchAndAccountStatusParseWithYandexHeaders() = runTest {
        val engine = MockEngine { request ->
            assertEquals("OAuth access-a", request.headers[HttpHeaders.Authorization])
            assertEquals("okhttp/4.12.0", request.headers["User-Agent"])
            assertEquals("YandexMusicAndroid/24024312", request.headers["X-Yandex-Music-Client"])
            when (request.url.encodedPath) {
                "/search" -> {
                    assertEquals("a & b", request.url.parameters["text"])
                    assertEquals("track", request.url.parameters["type"])
                    respond(
                        """{"result":{"tracks":{"results":[{"id":123,"title":"A","artists":[{"name":"B"}],"durationMs":111,"albums":[{"id":7}]}]}}}""",
                    )
                }
                "/account/status" -> respond(
                    """{"result":{"account":{"uid":42,"displayName":"Test"},"plus":{"has_plus":true}}}""",
                )
                else -> error("Unexpected request ${request.url}")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val music = YandexMusic(transport) { "access-a" }
            val tracks = assertIs<Lookup.Found<List<Track>>>(music.search("a & b")).value
            assertEquals(Track(TrackId(Provider.YANDEX, "123"), "A", "B", 111, albumId = "7"), tracks.single())
            val account = assertIs<Lookup.Found<YandexAccountStatus>>(music.accountStatus()).value
            assertEquals("42", account.uid)
            assertEquals("Test", account.displayName)
            assertTrue(account.hasPlus)
        } finally {
            transport.close()
        }
    }

    @Test fun radioStartsNextsAndSendsFeedback() = runTest {
        var call = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("OAuth access-a", request.headers[HttpHeaders.Authorization])
            assertEquals("okhttp/4.12.0", request.headers["User-Agent"])
            assertEquals("YandexMusicAndroid/24024312", request.headers["X-Yandex-Music-Client"])
            assertTrue(request.body.contentType.toString().startsWith("application/json"))
            val body = Json.parseToJsonElement(requestBodyText(request.body)).jsonObject
            when (++call) {
                1 -> {
                    assertEquals("/rotor/session/new", request.url.encodedPath)
                    assertEquals(listOf("user:onyourwave"), body["seeds"]!!.jsonArray.map { it.jsonPrimitive.content })
                    assertEquals(true, body["includeTracksInResponse"]!!.jsonPrimitive.boolean)
                    assertFalse("queue" in body)
                    respond(
                        """{"result":{"radioSessionId":"sess-1","batchId":"batch-1","sequence":[
                            {"track":{"id":10,"title":"One","artists":[{"name":"A"}],"albums":[{"id":77,"title":"Al"}],"durationMs":1000,"coverUri":"x","available":true}},
                            {"track":{"id":11,"title":"Two","artists":[{"name":"B"},{"name":"C"}],"durationMs":2000}},
                            {"track":{"id":12,"title":"Hidden","available":false}},
                            {"track":{"id":13}}
                        ]}}""",
                    )
                }
                2 -> {
                    assertEquals("/rotor/session/sess-1/tracks", request.url.encodedPath)
                    assertEquals(listOf("10:77"), body["queue"]!!.jsonArray.map { it.jsonPrimitive.content })
                    respond(
                        """{"result":{"batchId":"batch-2","sequence":[{"track":{"id":20,"title":"Next","artists":[{"name":"D"}],"albums":[{"id":88}],"durationMs":3000,"available":true}}],"terminated":true}}""",
                    )
                }
                3 -> {
                    assertEquals("/rotor/session/sess-1/feedback", request.url.encodedPath)
                    assertEquals("batch-2", body["batchId"]?.jsonPrimitive?.content)
                    assertEquals("radio-mobile-user-onyourwave", body["from"]?.jsonPrimitive?.content)
                    val event = body["event"]!!.jsonObject
                    assertEquals("radioStarted", event["type"]!!.jsonPrimitive.content)
                    assertEquals("2024-01-01T00:00:00.123Z", event["timestamp"]!!.jsonPrimitive.content)
                    respond("""{"result":{}}""")
                }
                else -> error("Unexpected radio call")
            }
        }
        val transport = MusicTransport(engine)
        try {
            val radio = YandexRadio(transport) { "access-a" }
            val first = assertIs<Lookup.Found<YandexWaveBatch>>(radio.startMyWave()).value
            assertEquals("sess-1", first.sessionId)
            assertEquals("batch-1", first.batchId)
            assertEquals(2, first.tracks.size)
            assertFalse(first.unknownSession)
            assertFalse(first.terminated)
            val track = first.tracks[0]
            assertEquals(TrackId(Provider.YANDEX, "10"), track.id)
            assertEquals("One", track.title)
            assertEquals("A", track.artist)
            assertEquals(1000L, track.durationMs)
            assertEquals("77", track.albumId)
            assertEquals("10:77", YandexWave.queueId(track))
            assertEquals("11", YandexWave.queueId(first.tracks[1]))
            val second = assertIs<Lookup.Found<YandexWaveBatch>>(radio.next("sess-1", listOf("10:77"))).value
            assertEquals("sess-1", second.sessionId)
            assertEquals("batch-2", second.batchId)
            assertTrue(second.terminated)
            assertEquals(1, second.tracks.size)
            assertEquals("20:88", YandexWave.queueId(second.tracks.single()))
            assertEquals(
                Lookup.Found(Unit),
                radio.feedback("sess-1", YandexWaveEvent.radioStarted(1_704_067_200_123L), batchId = "batch-2"),
            )
            val given = (1..60).map { "id:$it" }
            assertEquals(given.takeLast(50), YandexWave.queueHint(given))
            assertEquals("1970-01-01T00:00:00.000Z", YandexWave.isoTimestamp(0L))
            assertEquals("2024-01-01T00:00:00.123Z", YandexWave.isoTimestamp(1_704_067_200_123L))
        } finally {
            transport.close()
        }
    }
}
