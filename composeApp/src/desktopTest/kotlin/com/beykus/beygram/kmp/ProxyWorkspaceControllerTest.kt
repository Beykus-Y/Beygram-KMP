package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.proxy.InMemoryProxySettingsStore
import com.beykus.beygram.kmp.proxy.ProxyGateway
import com.beykus.beygram.kmp.proxy.ProxyKind
import com.beykus.beygram.kmp.proxy.ProxyRouteMode
import com.beykus.beygram.kmp.proxy.ProxyServer
import com.beykus.beygram.kmp.proxy.ProxySettings
import com.beykus.beygram.kmp.proxy.ProxySettingsRepository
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

private class ConcurrentProxyGateway(count: Int) : ProxyGateway {
    private val proxies = (1..count).map {
        ProxyServer(id = it, kind = ProxyKind.Socks5, server = "10.0.0.$it", port = 1080)
    }
    val pingCalls = AtomicInteger(0)

    override suspend fun listProxies(): List<ProxyServer> = proxies

    override suspend fun addProxy(proxy: ProxyServer, enable: Boolean): Int = error("not used")

    override suspend fun editProxy(id: Int, proxy: ProxyServer, enable: Boolean) = error("not used")

    override suspend fun enableProxy(id: Int) = error("not used")

    override suspend fun disableProxy() = Unit

    override suspend fun removeProxy(id: Int) = error("not used")

    override suspend fun pingProxy(proxy: ProxyServer): Long {
        yield()
        pingCalls.incrementAndGet()
        return 30L + proxy.id
    }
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
    override var endpoint = LocalSocksEndpoint("127.0.0.1", 17891, "localuser", "localpass")
    var profile: String? = null
    var failStart = false
    var failSave = false
    var changeEndpointOnStart = false
    var startCalls = 0

    override suspend fun loadProfile(): String? = profile

    override suspend fun saveProfile(yaml: String): Result<Unit> {
        if (failSave) return Result.failure(IllegalStateException("save failed"))
        return runCatching {
            val normalized = MihomoProfileNormalizer(endpoint).normalize(yaml).yaml
            profile = normalized
            _nodes.value = parseProfileNodes(normalized, _selected.value)
        }
    }

    override suspend fun start(): Result<Unit> {
        startCalls++
        if (failStart) {
            _state.value = MihomoRuntimeState(MihomoStatus.Failed, "start failed", endpoint.port)
            return Result.failure(IllegalStateException("start failed"))
        }
        if (changeEndpointOnStart) {
            endpoint = LocalSocksEndpoint("127.0.0.1", 17_900 + startCalls, "user$startCalls", "pass$startCalls")
        }
        _state.value = MihomoRuntimeState(MihomoStatus.Running, null, endpoint.port)
        return Result.success(Unit)
    }

    override suspend fun stop(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, endpoint.port)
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
    fun unavailableCredentialsDoNotCrashSettingsOrEnableMihomoRoute() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val gateway = FakeProxyGateway()
        val backing = FakeMihomoCore()
        val store = InMemoryProxySettingsStore()
        var endpointReads = 0
        val mihomo = object : MihomoCoreController by backing {
            override val endpoint: LocalSocksEndpoint
                get() {
                    endpointReads++
                    error("Unable to securely store Mihomo loopback credentials")
                }
        }
        val controller = ProxyWorkspaceController(gateway, mihomo, store, scope, restoreOnStart = false)
        try {
            advanceUntilIdle()
            assertEquals("127.0.0.1:17891", controller.state.value.mihomo.socksEndpoint)
            assertEquals(0, endpointReads)
            controller.uiActions.onRefresh()
            advanceUntilIdle()
            assertEquals(0, endpointReads)
            controller.uiActions.onStartMihomo()
            advanceUntilIdle()
            assertEquals(1, endpointReads)
            assertEquals("Unable to securely store Mihomo loopback credentials", controller.state.value.error)
            assertFalse(controller.state.value.busy)
            assertFalse(controller.state.value.useProxy)
            assertTrue(gateway.proxies.isEmpty())
            assertFalse(ProxySettingsRepository(store).load().useProxy)
            assertEquals("127.0.0.1:17891", controller.state.value.mihomo.socksEndpoint)
        } finally {
            controller.close()
        }
    }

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

    @Test
    fun importMihomoRestartsRunningCoreAndRestoresTdlibOnFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val gateway = FakeProxyGateway()
        val mihomo = FakeMihomoCore().apply { changeEndpointOnStart = true }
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
        val tdlibId = gateway.proxies.single { it.comment == "BeyGram" }.id

        val profileA = """
            proxies:
              - name: Old Node
                type: socks5
                server: 9.9.9.9
                port: 1080
        """.trimIndent()
        controller.uiActions.onImportMihomo(profileA)
        advanceUntilIdle()
        controller.uiActions.onStartMihomo()
        advanceUntilIdle()
        assertEquals(UiProxyMode.Mihomo, controller.state.value.mode)
        val firstLocal = gateway.proxies.first { it.comment == "BeyGram KMP Mihomo" }
        assertTrue(firstLocal.enabled)
        assertEquals(mihomo.endpoint.port, firstLocal.port)
        assertEquals(1, mihomo.startCalls)

        // Failing import while running: restarts fail, TDLib route and old profile are restored.
        mihomo.failStart = true
        controller.uiActions.onImportMihomo(
            """
            proxies:
              - name: Bad Node
                type: socks5
                server: 8.8.8.8
                port: 1080
            """.trimIndent(),
        )
        advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        assertEquals(UiProxyMode.Tdlib, controller.state.value.mode)
        assertTrue(controller.state.value.useProxy)
        val enabledAfterRollback = gateway.proxies.single { it.enabled }
        assertEquals(tdlibId, enabledAfterRollback.id)
        assertFalse(gateway.proxies.first { it.comment == "BeyGram KMP Mihomo" }.enabled)
        assertEquals(MihomoStatus.Stopped, mihomo.state.value.status)
        assertEquals(listOf("Old Node"), controller.state.value.mihomo.nodes.map { it.name })
        assertTrue(mihomo.profile.orEmpty().contains("Old Node"))

        // Successful import while running restarts mihomo with the new profile and new endpoint.
        mihomo.failStart = false
        controller.uiActions.onStartMihomo()
        advanceUntilIdle()
        assertEquals(UiProxyMode.Mihomo, controller.state.value.mode)
        controller.uiActions.onImportMihomo(
            """
            proxies:
              - name: New Node
                type: socks5
                server: 7.7.7.7
                port: 1080
            """.trimIndent(),
        )
        advanceUntilIdle()
        assertNull(controller.state.value.error)
        assertEquals(UiProxyMode.Mihomo, controller.state.value.mode)
        assertEquals(listOf("New Node"), controller.state.value.mihomo.nodes.map { it.name })
        assertEquals(listOf("New Node"), parseProfileNodes(mihomo.profile.orEmpty(), null).map { it.name })
        val newLocal = gateway.proxies.single { it.comment == "BeyGram KMP Mihomo" }
        assertTrue(newLocal.enabled)
        assertEquals(mihomo.endpoint.port, newLocal.port)
        assertEquals(mihomo.endpoint.username, newLocal.username)
        controller.close()
    }

    @Test
    fun refreshResetsUseProxyAndSelectModeRequiresProfile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val store = InMemoryProxySettingsStore()
        ProxySettingsRepository(store).save(ProxySettings(useProxy = true, mode = ProxyRouteMode.Tdlib))
        val gateway = FakeProxyGateway()
        val mihomo = FakeMihomoCore()
        val controller = ProxyWorkspaceController(
            gateway = gateway,
            mihomo = mihomo,
            store = store,
            scope = scope,
            restoreOnStart = false,
        )
        advanceUntilIdle()
        assertFalse(controller.state.value.useProxy)
        assertFalse(ProxySettingsRepository(store).load().useProxy)

        controller.uiActions.onSelectMode(UiProxyMode.Mihomo)
        advanceUntilIdle()
        assertEquals(UiProxyMode.Tdlib, controller.state.value.mode)
        assertNotNull(controller.state.value.error)
        controller.close()
    }

    @Test
    fun failedMihomoStartDoesNotOrphanTdlibProxy() = runTest {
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
        controller.uiActions.onImportMihomo(
            """
            proxies:
              - name: Node A
                type: socks5
                server: 9.9.9.9
                port: 1080
            """.trimIndent(),
        )
        advanceUntilIdle()

        mihomo.failStart = true
        controller.uiActions.onStartMihomo()
        advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        val enabled = gateway.proxies.filter { it.enabled }
        assertEquals(1, enabled.size)
        assertEquals("BeyGram", enabled.single().comment)
        assertEquals(UiProxyMode.Tdlib, controller.state.value.mode)
        assertTrue(controller.state.value.useProxy)
        controller.close()
    }

    @Test
    fun parallelUiActionsAreConfinedWithoutCorruption() = runBlocking {
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val handler = CoroutineExceptionHandler { _, throwable -> errors += throwable }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + handler)
        val gateway = ConcurrentProxyGateway(120)
        val controller = ProxyWorkspaceController(
            gateway = gateway,
            mihomo = FakeMihomoCore(),
            store = InMemoryProxySettingsStore(),
            scope = scope,
            restoreOnStart = false,
        )
        withTimeout(10_000) {
            controller.state.first { state -> !state.loading && state.servers.size == 120 }
        }
        val workers = (0 until 8).map { worker ->
            async(Dispatchers.Default) {
                (1..120).filter { it % 8 == worker }.forEach { id ->
                    controller.uiActions.onPingProxy(id)
                    if (id % 10 == 0) controller.uiActions.onRefresh()
                    if (id % 15 == 0) controller.uiActions.onDismissMessage()
                }
            }
        }
        workers.awaitAll()
        withTimeout(10_000) {
            controller.state.first { state -> state.servers.count { it.latencyMs != null } == 120 }
        }
        assertTrue(errors.isEmpty(), "uncaught errors: $errors")
        val servers = controller.state.value.servers
        assertEquals(120, servers.size)
        assertTrue(servers.all { it.latencyMs == 30L + it.id })
        assertEquals(120, gateway.pingCalls.get())
        controller.close()
    }
}
