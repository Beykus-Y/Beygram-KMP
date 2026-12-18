package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.proxy.InMemoryProxySettingsStore
import com.beykus.beygram.kmp.proxy.ProxyGateway
import com.beykus.beygram.kmp.proxy.ProxyKind
import com.beykus.beygram.kmp.proxy.ProxyServer
import com.beykus.beygram.kmp.proxy.ProxyWorkspaceController
import com.beykus.beygram.kmp.proxy.mihomo.LocalSocksEndpoint
import com.beykus.beygram.kmp.proxy.mihomo.MihomoCoreController
import com.beykus.beygram.kmp.proxy.mihomo.MihomoNode
import com.beykus.beygram.kmp.proxy.mihomo.MihomoProfileNormalizer
import com.beykus.beygram.kmp.proxy.mihomo.MihomoRuntimeState
import com.beykus.beygram.kmp.proxy.mihomo.MihomoStatus
import com.beykus.beygram.kmp.proxy.mihomo.parseProfileNodes
import com.beykus.beygram.kmp.ui.proxy.UiProxyDraft
import com.beykus.beygram.kmp.ui.proxy.UiProxyKind
import com.beykus.beygram.kmp.ui.proxy.UiProxyMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeProxyGateway : ProxyGateway {
    val proxies = mutableListOf<ProxyServer>()
    private var nextId = 1

    override suspend fun listProxies(): List<ProxyServer> = proxies.toList()

    override suspend fun addProxy(proxy: ProxyServer, enable: Boolean): Int {
        val id = nextId++
        if (enable) proxies.replaceAll { it.copy(enabled = false) }
        proxies += proxy.copy(id = id, enabled = enable)
        return id
    }

    override suspend fun editProxy(id: Int, proxy: ProxyServer, enable: Boolean) {
        if (enable) proxies.replaceAll { it.copy(enabled = false) }
        val index = proxies.indexOfFirst { it.id == id }
        if (index >= 0) proxies[index] = proxy.copy(id = id, enabled = enable)
    }

    override suspend fun enableProxy(id: Int) {
        proxies.replaceAll { it.copy(enabled = it.id == id) }
    }

    override suspend fun disableProxy() {
        proxies.replaceAll { it.copy(enabled = false) }
    }

    override suspend fun removeProxy(id: Int) {
        proxies.removeAll { it.id == id }
    }

    override suspend fun pingProxy(proxy: ProxyServer): Long = 33L
}

private class FakeMihomoCore : MihomoCoreController {
    private val _state = MutableStateFlow(MihomoRuntimeState())
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selected = MutableStateFlow<String?>(null)
    override val selectedNode: StateFlow<String?> = _selected.asStateFlow()
    override val endpoint = LocalSocksEndpoint("127.0.0.1", 17891, "localuser", "localpass")
    var profile: String? = null

    override suspend fun loadProfile(): String? = profile
    override suspend fun saveProfile(yaml: String): Result<Unit> = runCatching {
        val normalized = MihomoProfileNormalizer(endpoint).normalize(yaml).yaml
        profile = normalized
        _nodes.value = parseProfileNodes(normalized, _selected.value)
    }
    override suspend fun start(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Running, null, 17891)
        return Result.success(Unit)
    }
    override suspend fun stop(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, 17891)
        return Result.success(Unit)
    }
    override suspend fun selectNode(name: String): Result<Unit> {
        _selected.value = name
        _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
        return Result.success(Unit)
    }
    override suspend fun pingNode(name: String): Result<Long> = Result.success(12L)
    override fun close() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProxyWorkspaceControllerTest {
    @Test
    fun savesProxyImportsMihomoStartsAndRestoresRoute() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val gateway = FakeProxyGateway()
        val mihomo = FakeMihomoCore()
        val controller = ProxyWorkspaceController(
            gateway = gateway,
            mihomo = mihomo,
            store = InMemoryProxySettingsStore(),
            scope = scope,
            restoreOnStart = false,
        )
        advanceUntilIdle()

        controller.uiActions.onSaveProxy(
            UiProxyDraft(kind = UiProxyKind.Socks5, server = "5.6.7.8", port = "1080", username = "u", password = "p"),
            null,
        )
        advanceUntilIdle()
        assertEquals(1, gateway.proxies.size)
        assertTrue(gateway.proxies.single().enabled)
        assertTrue(controller.state.value.useProxy)
        assertTrue(controller.state.value.servers.single().enabled)

        controller.uiActions.onPingProxy(gateway.proxies.single().id)
        advanceUntilIdle()
        assertEquals(33L, controller.state.value.servers.single().latencyMs)

        val profile = """
            proxies:
              - name: Node A
                type: socks5
                server: 9.9.9.9
                port: 1080
              - name: Node B
                type: socks5
                server: 8.8.8.8
                port: 1080
        """.trimIndent()
        controller.uiActions.onImportMihomo(profile)
        advanceUntilIdle()
        assertTrue(controller.state.value.mihomo.profileLoaded)
        assertEquals(listOf("Node A", "Node B"), controller.state.value.mihomo.nodes.map { it.name })

        controller.uiActions.onStartMihomo()
        advanceUntilIdle()
        assertEquals(UiProxyMode.Mihomo, controller.state.value.mode)
        val local = gateway.proxies.first { it.comment == "BeyGram KMP Mihomo" }
        assertEquals("127.0.0.1", local.server)
        assertEquals(17891, local.port)
        assertEquals("localuser", local.username)
        assertTrue(local.enabled)

        controller.uiActions.onSelectMihomoNode("Node B")
        advanceUntilIdle()
        assertEquals("Node B", mihomo.selectedNode.value)
        assertTrue(controller.state.value.mihomo.nodes.first { it.name == "Node B" }.selected)

        controller.uiActions.onStopMihomo()
        advanceUntilIdle()
        val restored = gateway.proxies.first { it.comment == "BeyGram" }
        assertTrue(restored.enabled)
        assertEquals(UiProxyMode.Tdlib, controller.state.value.mode)
        assertTrue(controller.state.value.useProxy)
        assertFalse(gateway.proxies.first { it.comment == "BeyGram KMP Mihomo" }.enabled)
        controller.close()
    }
}
