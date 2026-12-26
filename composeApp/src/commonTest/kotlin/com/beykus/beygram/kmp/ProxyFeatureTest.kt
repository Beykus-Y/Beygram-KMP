package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.proxy.ProxyGateway
import com.beykus.beygram.kmp.proxy.ProxyKind
import com.beykus.beygram.kmp.proxy.ProxyLinkParser
import com.beykus.beygram.kmp.proxy.ProxyServer
import com.beykus.beygram.kmp.proxy.ProxySettings
import com.beykus.beygram.kmp.proxy.ProxySettingsRepository
import com.beykus.beygram.kmp.proxy.InMemoryProxySettingsStore
import com.beykus.beygram.kmp.proxy.TdProxyGateway
import com.beykus.beygram.kmp.proxy.mihomo.LocalSocksEndpoint
import com.beykus.beygram.kmp.proxy.mihomo.MihomoProfileNormalizer
import com.beykus.beygram.kmp.proxy.mihomo.MihomoUriParser
import com.beykus.beygram.kmp.proxy.mihomo.MiniJson
import com.beykus.beygram.kmp.proxy.mihomo.MiniYaml
import io.xbot.tdlib.api.AddProxy
import io.xbot.tdlib.api.AddedProxies
import io.xbot.tdlib.api.AddedProxy
import io.xbot.tdlib.api.DisableProxy
import io.xbot.tdlib.api.EditProxy
import io.xbot.tdlib.api.EnableProxy
import io.xbot.tdlib.api.GetProxies
import io.xbot.tdlib.api.Ok
import io.xbot.tdlib.api.PingProxy
import io.xbot.tdlib.api.Proxy
import io.xbot.tdlib.api.ProxyTypeMtproto
import io.xbot.tdlib.api.ProxyTypeSocks5
import io.xbot.tdlib.api.RemoveProxy
import io.xbot.tdlib.api.Seconds
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxyFeatureTest {
    @Test
    fun parsesTelegramProxyLinks() {
        val mtproto = ProxyLinkParser.parse("tg://proxy?server=1.2.3.4&port=443&secret=dd0123456789")
        assertNotNull(mtproto)
        assertEquals(ProxyKind.Mtproto, mtproto.kind)
        assertEquals("1.2.3.4", mtproto.server)
        assertEquals(443, mtproto.port)
        assertEquals("dd0123456789", mtproto.secret)

        val socks = ProxyLinkParser.parse("https://t.me/socks?server=proxy.example&port=1080&user=alice&pass=s3cr%21t")
        assertNotNull(socks)
        assertEquals(ProxyKind.Socks5, socks.kind)
        assertEquals("alice", socks.username)
        assertEquals("s3cr!t", socks.password)
        assertNull(ProxyLinkParser.parse("https://example.com"))
    }

    @Test
    fun normalizesMihomoYamlAndForcesLoopbackListener() {
        val raw = """
            proxies:
              - name: Node A
                type: socks5
                server: 1.2.3.4
                port: 1080
            proxy-groups:
              - name: Existing
                type: select
                proxies:
                  - Node A
            tun:
              enable: true
            external-controller: 0.0.0.0:9090
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val normalized = MihomoProfileNormalizer(LocalSocksEndpoint("127.0.0.1", 17891, "user", "pass")).normalize(raw)
        assertEquals("BeyGram Telegram", normalized.connectionGroup)
        assertEquals(1, normalized.proxyCount)
        val parsed = MiniYaml.parse(normalized.yaml) as Map<*, *>
        assertEquals(false, parsed["allow-lan"])
        assertEquals("127.0.0.1", parsed["bind-address"])
        assertEquals(17891, parsed["socks-port"])
        assertEquals(0, parsed["mixed-port"] ?: 0)
        assertEquals(listOf("user:pass"), parsed["authentication"])
        assertEquals(null, parsed["external-controller"])
        assertEquals(listOf("MATCH,BeyGram Telegram"), parsed["rules"])
        val tun = parsed["tun"] as Map<*, *>
        assertEquals(false, tun["enable"])
        val dns = parsed["dns"] as Map<*, *>
        assertEquals(listOf("system"), dns["proxy-server-nameserver"])
        val groups = parsed["proxy-groups"] as List<*>
        val group = groups.map { it as Map<*, *> }.first { it["name"] == "BeyGram Telegram" }
        assertEquals("select", group["type"])
        assertEquals(true, group["include-all"])
    }

    @Test
    fun parsesPopularProxyUrisAndBase64Subscription() {
        val ss = "ss://" + com.beykus.beygram.kmp.proxy.mihomo.MihomoBase64.encode("aes-256-gcm:secret") +
            "@1.2.3.4:8388#Node%20SS"
        val vless = "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls&sni=edge.example&type=ws&path=%2Fws#VLESS"
        val trojan = "trojan://pass@example.org:443?sni=example.org#Trojan"
        val vmessJson = """{"v":"2","ps":"VMess Node","add":"vm.example","port":"443","id":"uuid-1","aid":"0","net":"ws","tls":"tls","sni":"vm.example","path":"/vm"}"""
        val vmess = "vmess://" + com.beykus.beygram.kmp.proxy.mihomo.MihomoBase64.encode(vmessJson)
        val list = MihomoUriParser.parseList(listOf(ss, vless, trojan, vmess).joinToString("\n"))
        assertEquals(4, list.size)
        assertEquals("ss", list[0]["type"])
        assertEquals("aes-256-gcm", list[0]["cipher"])
        assertEquals("vless", list[1]["type"])
        assertEquals(true, list[1]["tls"])
        assertEquals("trojan", list[2]["type"])
        assertEquals("vmess", list[3]["type"])
        assertEquals("VMess Node", list[3]["name"])

        val base64 = com.beykus.beygram.kmp.proxy.mihomo.MihomoBase64.encode(listOf(ss, trojan).joinToString("\n"))
        val normalized = MihomoProfileNormalizer(LocalSocksEndpoint("127.0.0.1", 17891, "user", "pass")).normalize(base64)
        assertEquals(2, normalized.proxyCount)
        assertTrue(normalized.yaml.contains("socks-port: 17891"))
        val parsed = MiniYaml.parse(normalized.yaml) as Map<*, *>
        val proxies = parsed["proxies"] as List<*>
        assertEquals(2, proxies.size)
    }

    @Test
    fun yamlAndJsonRoundTrip() {
        val source = """
            name: test
            nested:
              list:
                - a
                - {name: b, port: 1080}
            empty: {}
        """.trimIndent()
        val parsed = MiniYaml.parse(source) as Map<*, *>
        val dumped = MiniYaml.dump(parsed)
        val again = MiniYaml.parse(dumped) as Map<*, *>
        assertEquals(parsed, again)
        val json = MiniJson.parse("""{"proxies":{"G":{"all":["A","B"],"now":"A"},"A":{"type":"ss","history":[{"delay":120}]}}}""")
        val root = MiniJson.obj(json)!!
        val delay = MiniJson.number(MiniJson.obj(MiniJson.list(MiniJson.obj(MiniJson.obj(root["proxies"])!!["A"])!!["history"])!!.first())!!["delay"])
        assertEquals(120.0, delay)
    }

    @Test
    fun proxySettingsSurviveStoreRoundTrip() {
        val store = InMemoryProxySettingsStore()
        val repo = ProxySettingsRepository(store)
        repo.save(ProxySettings(useProxy = true, mode = com.beykus.beygram.kmp.proxy.ProxyRouteMode.Mihomo, previousProxyId = 7, selectedMihomoNode = "Node A", profileLoaded = true))
        assertEquals(
            ProxySettings(true, com.beykus.beygram.kmp.proxy.ProxyRouteMode.Mihomo, 7, "Node A", true),
            repo.load(),
        )
    }

    @Test
    fun tdProxyGatewayMapsAllTdlibProxyTypesAndRequests() = runTest {
        val sent = mutableListOf<TdFunction<out TdObject>>()
        val server = AddedProxy(
            id = 5,
            lastUsedDate = 100,
            isEnabled = true,
            comment = "BeyGram",
            proxy = Proxy("1.2.3.4", 443, ProxyTypeMtproto("secret")),
        )
        val gateway: ProxyGateway = TdProxyGateway { request ->
            sent += request
            when (request) {
                GetProxies -> AddedProxies(listOf(server))
                is AddProxy -> AddedProxy(9, 0, request.enable, request.comment, request.proxy)
                is PingProxy -> Seconds(0.123)
                else -> Ok
            }
        }
        val listed = gateway.listProxies()
        assertEquals(1, listed.size)
        assertEquals(ProxyKind.Mtproto, listed.single().kind)
        assertEquals("secret", listed.single().secret)
        assertEquals(true, listed.single().enabled)

        val socks = ProxyServer(kind = ProxyKind.Socks5, server = "s.example", port = 1080, username = "u", password = "p")
        val id = gateway.addProxy(socks, enable = true)
        assertEquals(9, id)
        val add = sent.filterIsInstance<AddProxy>().single()
        assertEquals("u", (add.proxy.type as ProxyTypeSocks5).username)
        assertEquals(true, add.enable)

        gateway.editProxy(9, socks.copy(httpOnly = true), enable = false)
        assertTrue(sent.any { it is EditProxy && it.proxyId == 9 })
        gateway.enableProxy(9)
        assertTrue(sent.any { it is EnableProxy && it.proxyId == 9 })
        gateway.disableProxy()
        assertTrue(sent.any { it == DisableProxy })
        gateway.removeProxy(9)
        assertTrue(sent.any { it is RemoveProxy && it.proxyId == 9 })
        assertEquals(123L, gateway.pingProxy(socks.copy(kind = ProxyKind.Http)))
    }
}
