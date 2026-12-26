package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.proxy.ProxyKind
import com.beykus.beygram.kmp.proxy.ProxyLinkParser
import com.beykus.beygram.kmp.proxy.mihomo.LocalSocksEndpoint
import com.beykus.beygram.kmp.proxy.mihomo.MihomoBase64
import com.beykus.beygram.kmp.proxy.mihomo.MihomoProfileNormalizer
import com.beykus.beygram.kmp.proxy.mihomo.MihomoUriParser
import com.beykus.beygram.kmp.proxy.mihomo.MiniJson
import com.beykus.beygram.kmp.proxy.mihomo.MiniYaml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun testEndpoint(user: String = "user", pass: String = "pass") =
    LocalSocksEndpoint("127.0.0.1", 17891, user, pass)

class ProxyParsingTest {
    @Test
    fun proxyLinkParserDecodesUtf8PercentEscapesAndTrimsFragment() {
        val parsed = ProxyLinkParser.parse(
            "https://t.me/socks?server=proxy.example&port=1080&user=%D0%B0%D0%BB%D0%B8%D1%81%D0%B0&pass=p%23ss#fragment",
        )
        assertNotNull(parsed)
        assertEquals(ProxyKind.Socks5, parsed.kind)
        assertEquals("алиса", parsed.username)
        assertEquals("p#ss", parsed.password)

        val mtproto = ProxyLinkParser.parse("tg://proxy?server=1.2.3.4&port=443&secret=dd01#ignored")
        assertNotNull(mtproto)
        assertEquals("dd01", mtproto.secret)
    }

    @Test
    fun base64RejectsImpossibleLengthsAndDecodesUtf8UriParts() {
        assertNull(MihomoBase64.decode("A"))
        assertNull(MihomoBase64.decode("AAAAA"))
        assertNull(MihomoBase64.decode("!!!!"))
        assertEquals("ABC", MihomoBase64.decodeText("QUJD"))
        assertEquals("привет", MihomoBase64.decodeUriPart("%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82"))
        assertEquals("привет мир", MihomoBase64.decodeUriPart("привет%20мир"))
        assertEquals("😀", MihomoBase64.decodeUriPart("%F0%9F%98%80"))
        assertEquals("100%", MihomoBase64.decodeUriPart("100%"))
    }

    @Test
    fun parsesLegacyShadowsocksAndPluginOptions() {
        val legacyBody = MihomoBase64.encode("aes-256-gcm:legacy@1.2.3.4:8388")
        val legacy = MihomoUriParser.parse("ss://$legacyBody#Legacy%20SS")
        assertNotNull(legacy)
        assertEquals("Legacy SS", legacy["name"])
        assertEquals("ss", legacy["type"])
        assertEquals("1.2.3.4", legacy["server"])
        assertEquals(8388, legacy["port"])
        assertEquals("aes-256-gcm", legacy["cipher"])
        assertEquals("legacy", legacy["password"])

        val sip = "ss://" + MihomoBase64.encode("chacha20-ietf-poly1305:pw") +
            "@5.6.7.8:443/?plugin=obfs-local%3Bobfs%3Dhttp%3Bobfs-host%3Dexample.com#SS%20Plugin"
        val parsed = MihomoUriParser.parse(sip)
        assertNotNull(parsed)
        assertEquals("SS Plugin", parsed["name"])
        assertEquals("obfs", parsed["plugin"])
        val opts = parsed["plugin-opts"] as Map<*, *>
        assertEquals("http", opts["mode"])
        assertEquals("example.com", opts["host"])
    }

    @Test
    fun hysteria2AndTuicForceTlsAndConsistentServerNames() {
        val hy2 = MihomoUriParser.parse(
            "hy2://secret@hy.example:8443?sni=node.example&allowInsecure=1&obfs=salamander&obfs-password=op#HY2",
        )
        assertNotNull(hy2)
        assertEquals("hysteria2", hy2["type"])
        assertEquals(true, hy2["tls"], "hy2 must force tls: true")
        assertEquals("node.example", hy2["sni"])
        assertEquals(true, hy2["skip-cert-verify"])
        assertEquals("secret", hy2["password"])
        assertEquals("salamander", hy2["obfs"])
        assertEquals("op", hy2["obfs-password"])

        val tuic = MihomoUriParser.parse(
            "tuic://uuid-1:pass-1@tuic.example:443?sni=edge.example&alpn=h3%2Ch2&congestion_control=bbr&allowInsecure=true#TUIC",
        )
        assertNotNull(tuic)
        assertEquals("tuic", tuic["type"])
        assertEquals(true, tuic["tls"], "tuic must force tls: true")
        assertEquals("edge.example", tuic["sni"])
        assertEquals("uuid-1", tuic["uuid"])
        assertEquals("pass-1", tuic["password"])
        assertEquals(listOf("h3", "h2"), tuic["alpn"])
        assertEquals("bbr", tuic["congestion-controller"])
        assertEquals(true, tuic["skip-cert-verify"])
    }

    @Test
    fun vlessAndTrojanHonourAllowInsecureAndServername() {
        val vless = MihomoUriParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls&sni=s.example&allowInsecure=1&type=ws&path=%2Fws#VL",
        )
        assertNotNull(vless)
        assertEquals(true, vless["tls"])
        assertEquals("s.example", vless["servername"])
        assertEquals(true, vless["skip-cert-verify"])
        assertEquals("/ws", (vless["ws-opts"] as Map<*, *>)["path"])

        val trojan = MihomoUriParser.parse("trojan://pw@example.org:443?sni=t.example&insecure=true#TR")
        assertNotNull(trojan)
        assertEquals("t.example", trojan["servername"])
        assertEquals(true, trojan["skip-cert-verify"])
    }

    @Test
    fun vmessKeepsH2HttpUpgradeXhttpScyAndFingerprint() {
        fun vmess(json: String): Map<String, Any?>? =
            MihomoUriParser.parse("vmess://" + MihomoBase64.encode(json))

        val h2 = vmess(
            """{"v":"2","ps":"V H2","add":"h.example","port":443,"id":"u1","aid":0,"net":"h2","tls":"tls","sni":"h.example","host":"a.example,b.example","path":"/h2","scy":"aes-128-gcm","fp":"chrome","allowInsecure":true}""",
        )
        assertNotNull(h2)
        assertEquals("V H2", h2["name"])
        assertEquals("aes-128-gcm", h2["cipher"])
        assertEquals("chrome", h2["client-fingerprint"])
        assertEquals(true, h2["skip-cert-verify"])
        assertEquals("h2", h2["network"])
        val h2opts = h2["h2-opts"] as Map<*, *>
        assertEquals("/h2", h2opts["path"])
        assertEquals(listOf("a.example", "b.example"), h2opts["host"])

        val up = vmess("""{"v":"2","ps":"V Up","add":"u.example","port":443,"id":"u","aid":0,"net":"httpupgrade","path":"/up","host":"up.example"}""")
        assertNotNull(up)
        assertEquals("ws", up["network"])
        val wsOpts = up["ws-opts"] as Map<*, *>
        assertEquals(true, wsOpts["v2ray-http-upgrade"])
        assertEquals("/up", wsOpts["path"])

        val xhttp = vmess("""{"v":"2","ps":"V X","add":"x.example","port":8443,"id":"u","aid":0,"net":"xhttp","path":"/x","host":"x.example","mode":"stream"}""")
        assertNotNull(xhttp)
        assertEquals("xhttp", xhttp["network"])
        val xopts = xhttp["xhttp-opts"] as Map<*, *>
        assertEquals("/x", xopts["path"])
        assertEquals("stream", xopts["mode"])
        assertEquals("x.example", xopts["host"])
    }

    @Test
    fun duplicateNodeNamesAreDeduplicatedAndLongNamesTruncateByCodePoints() {
        val expected = "😀".repeat(96)
        val links = listOf(
            "vless://uuid@one.example:443#Node",
            "vless://uuid@two.example:443#Node",
            "vless://uuid@three.example:443#" + "😀".repeat(120),
        )
        val list = MihomoUriParser.parseList(links.joinToString("\n"))
        assertEquals(3, list.size)
        assertEquals("Node", list[0]["name"])
        assertEquals("Node (2)", list[1]["name"])
        val truncated = list[2]["name"] as String
        assertEquals(expected, truncated)
        assertEquals(192, truncated.length)
        for (i in truncated.indices step 2) {
            assertTrue(truncated[i].isHighSurrogate(), "unpaired high surrogate at $i")
            assertTrue(truncated[i + 1].isLowSurrogate(), "unpaired low surrogate at ${i + 1}")
        }
    }

    @Test
    fun normalizerStripsUnsafeKeysAndProvidersAndDnsListen() {
        val raw = """
            external-controller: 0.0.0.0:9090
            external-controller-tls: 0.0.0.0:9443
            external-ui: /tmp/ui
            external-ui-url: https://evil.example/ui.zip
            external-doh-server: /dns-query
            secret: leaked
            proxy-providers:
              p1:
                type: http
                url: https://evil.example/proxies.yaml
                path: ../../../../etc/passwd
            rule-providers:
              r1:
                type: http
                url: https://evil.example/rules.yaml
                path: ./rules.yaml
            geox-url:
              geoip: https://evil.example/geoip.dat
            profile:
              store-selected: true
            hosts:
              example.com: 1.2.3.4
            interface-name: eth0
            routing-mark: 1234
            listeners:
              - name: open
                port: 1080
            dns:
              enable: true
              listen: 0.0.0.0:5353
              nameserver:
                - https://dns.example/dns-query
              enhanced-mode: fake-ip
              use-hosts: true
              proxy-server-nameserver:
                - 8.8.8.8
            proxies:
              - name: Node A
                type: trojan
                server: 1.2.3.4
                port: 443
                password: pw
                interface-name: eth0
                routing-mark: 7
            proxy-groups:
              - name: Existing
                type: select
                use:
                  - p1
                include-all-providers: true
                proxies:
                  - Node A
            tun:
              enable: true
              stack: system
        """.trimIndent()
        val normalized = MihomoProfileNormalizer(testEndpoint()).normalize(raw)
        val parsed = MiniYaml.parse(normalized.yaml) as Map<*, *>
        assertEquals(1, normalized.proxyCount)
        val forbiddenTopLevel = listOf(
            "external-controller", "external-controller-tls", "external-ui", "external-ui-url",
            "external-doh-server", "secret", "proxy-providers", "rule-providers", "geox-url",
            "profile", "hosts", "interface-name", "routing-mark", "listeners",
        )
        forbiddenTopLevel.forEach { key -> assertFalse(parsed.containsKey(key), "unexpected top-level key $key") }
        assertFalse(normalized.yaml.contains("evil.example"))
        assertFalse(normalized.yaml.contains("0.0.0.0"))
        assertEquals(false, parsed["allow-lan"])
        assertEquals("127.0.0.1", parsed["bind-address"])
        assertEquals(17891, parsed["socks-port"])
        assertEquals(0, parsed["mixed-port"])
        assertEquals(listOf("user:pass"), parsed["authentication"])
        assertEquals(emptyList<String>(), parsed["skip-auth-prefixes"])
        assertEquals(listOf("MATCH,BeyGram Telegram"), parsed["rules"])

        val dns = parsed["dns"] as Map<*, *>
        assertFalse(dns.containsKey("listen"))
        assertEquals(listOf("https://dns.example/dns-query"), dns["nameserver"])
        assertEquals(false, dns["use-hosts"])
        assertEquals(listOf("system"), dns["proxy-server-nameserver"])

        val proxy = (parsed["proxies"] as List<*>).single() as Map<*, *>
        assertFalse(proxy.containsKey("interface-name"))
        assertFalse(proxy.containsKey("routing-mark"))
        assertEquals("pw", proxy["password"])

        val groups = (parsed["proxy-groups"] as List<*>).map { it as Map<*, *> }
        val existing = groups.first { it["name"] == "Existing" }
        assertFalse(existing.containsKey("use"))
        assertFalse(existing.containsKey("include-all-providers"))
        assertEquals(listOf("Node A"), existing["proxies"])
        val defaultGroup = groups.first { it["name"] == "BeyGram Telegram" }
        assertEquals("select", defaultGroup["type"])
        assertEquals(true, defaultGroup["include-all"])
    }

    @Test
    fun normalizerFailsClosedWithoutCredentialsOrLoopbackHost() {
        val yaml = """
            proxies:
              - name: Node A
                type: socks5
                server: 1.2.3.4
                port: 1080
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> {
            MihomoProfileNormalizer(LocalSocksEndpoint("127.0.0.1", 17891, "", "")).normalize(yaml)
        }
        assertFailsWith<IllegalArgumentException> {
            MihomoProfileNormalizer(LocalSocksEndpoint("0.0.0.0", 17891, "user", "pass")).normalize(yaml)
        }
        val duplicateNames = """
            proxies:
              - name: Dup
                type: socks5
                server: 1.2.3.4
                port: 1080
              - name: Dup
                type: socks5
                server: 5.6.7.8
                port: 1080
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> {
            MihomoProfileNormalizer(testEndpoint()).normalize(duplicateNames)
        }
    }

    @Test
    fun normalizerDecodesBase64YamlProfile() {
        val yaml = """
            proxies:
              - name: B64 Node
                type: socks5
                server: 9.9.9.9
                port: 1080
        """.trimIndent()
        val encoded = MihomoBase64.encode(yaml)
        val normalized = MihomoProfileNormalizer(testEndpoint()).normalize(encoded)
        assertEquals(1, normalized.proxyCount)
        val parsed = MiniYaml.parse(normalized.yaml) as Map<*, *>
        val proxy = (parsed["proxies"] as List<*>).single() as Map<*, *>
        assertEquals("B64 Node", proxy["name"])
    }

    @Test
    fun miniYamlQuotesAmbiguousScalarsAndEscapesControls() {
        val values = linkedMapOf<String, Any?>(
            "short-id" to "0x1234",
            "octal" to "0o17",
            "inf" to ".inf",
            "nan" to ".nan",
            "underscored" to "1_000",
            "boolean" to "true",
            "date" to "2024-01-01",
            "controls" to "a\u0001b\u0085c\u2028d\u2029e",
            "multiline" to "line1\nline2\t\"quoted\"\\slash",
        )
        val dumped = MiniYaml.dump(values)
        assertTrue(dumped.contains("\"0x1234\""), dumped)
        assertTrue(dumped.contains("\"0o17\""), dumped)
        assertTrue(dumped.contains("\".inf\""), dumped)
        assertTrue(dumped.contains("\".nan\""), dumped)
        assertTrue(dumped.contains("\"1_000\""), dumped)
        assertTrue(dumped.contains("\"true\""), dumped)
        assertTrue(dumped.contains("\"2024-01-01\""), dumped)
        assertTrue(dumped.contains("\\u0001"), dumped)
        assertTrue(dumped.contains("\\u0085"), dumped)
        assertTrue(dumped.contains("\\u2028"), dumped)
        assertTrue(dumped.contains("\\u2029"), dumped)
        val parsed = MiniYaml.parse(dumped) as Map<*, *>
        assertEquals(values, parsed)
    }

    @Test
    fun miniYamlHandlesFlowUrlsAndIndentlessSequences() {
        val parsed = MiniYaml.parse(
            """
            groups:
              - {name: G, url: https://example.com/path?x=1, port: 443}
            urls: [https://a.example/x, https://b.example/y]
            proxies:
            - name: Indentless
              type: ss
              server: 1.2.3.4
              port: 443
            dns:
              enable: false
            """.trimIndent(),
        ) as Map<*, *>
        val group = (parsed["groups"] as List<*>).single() as Map<*, *>
        assertEquals("https://example.com/path?x=1", group["url"])
        assertEquals(443, group["port"])
        assertEquals(listOf("https://a.example/x", "https://b.example/y"), parsed["urls"])
        val proxy = (parsed["proxies"] as List<*>).single() as Map<*, *>
        assertEquals("Indentless", proxy["name"])
        assertEquals(false, (parsed["dns"] as Map<*, *>)["enable"])
    }

    @Test
    fun miniYamlRejectsUnsupportedAnchorsAliasesAndMultilineFlow() {
        assertFailsWith<IllegalStateException> { MiniYaml.parse("defaults: &d\n  a: 1\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("a: *d\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("<<: *d\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("a: [*d]\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("rules: [MATCH,DIRECT\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("rules: [MATCH,\nDIRECT]\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("a: {b: 1} extra\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("a: \"unterminated\n") }
        assertFailsWith<IllegalStateException> { MiniYaml.parse("a: 1\n  b: 2\n") }
    }

    @Test
    fun miniJsonIsStrictAboutEofDepthAndUnicodeEscapes() {
        assertEquals("A", MiniJson.parse("\"\\u0041\""))
        assertEquals("😀", MiniJson.parse("\"\\ud83d\\ude00\""))
        assertFailsWith<IllegalStateException> { MiniJson.parse("\"\\uZZZZ\"") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("\"\\q\"") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("\"a\u0001b\"") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("{\"a\":1} trailing") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("{\"a\":1}{\"b\":2}") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("[".repeat(100) + "]".repeat(100)) }
        assertFailsWith<IllegalStateException> { MiniJson.parse("") }
        assertFailsWith<IllegalStateException> { MiniJson.parse("01") }

        val tricky = "quote\" slash\\ newline\n tab\t ctrl\u0001 \u2028"
        val encoded = MiniJson.quote(tricky)
        assertTrue(encoded.contains("\\u0001"))
        assertEquals(tricky, MiniJson.parse(encoded))

        val ok = MiniJson.obj(MiniJson.parse("""{"a": [1, 2, {"b": true}], "c": null}"""))!!
        assertEquals(true, MiniJson.obj((MiniJson.list(ok["a"])!![2]))!!["b"])
        assertNull(ok["c"])
    }
}
