package com.beykus.beygram.kmp.proxy

import com.beykus.beygram.kmp.proxy.mihomo.MihomoCoreController
import com.beykus.beygram.kmp.proxy.mihomo.MihomoNode
import com.beykus.beygram.kmp.proxy.mihomo.MihomoRuntimeState
import com.beykus.beygram.kmp.proxy.mihomo.MihomoStatus
import com.beykus.beygram.kmp.proxy.mihomo.parseProfileNodes
import com.beykus.beygram.kmp.ui.proxy.UiMihomoCoreState
import com.beykus.beygram.kmp.ui.proxy.UiMihomoNode
import com.beykus.beygram.kmp.ui.proxy.UiMihomoRunState
import com.beykus.beygram.kmp.ui.proxy.UiProxyActions
import com.beykus.beygram.kmp.ui.proxy.UiProxyDraft
import com.beykus.beygram.kmp.ui.proxy.UiProxyKind
import com.beykus.beygram.kmp.ui.proxy.UiProxyMode
import com.beykus.beygram.kmp.ui.proxy.UiProxyServer
import com.beykus.beygram.kmp.ui.proxy.UiProxyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Bridges the TDLib proxy gateway, the mihomo core controller and local settings.
 * The UI only sees [UiProxyState] and [UiProxyActions].
 */
class ProxyWorkspaceController internal constructor(
    private val gateway: ProxyGateway,
    private val mihomo: MihomoCoreController,
    store: ProxySettingsStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val restoreOnStart: Boolean = true,
) {
    private val settingsRepo = ProxySettingsRepository(store)
    private var settings = settingsRepo.load()

    private var allProxies: List<ProxyServer> = emptyList()
    private val latencies = mutableMapOf<Int, Long?>()
    private val pingingIds = mutableSetOf<Int>()
    private var coreState: MihomoRuntimeState = mihomo.state.value
    private var coreLogs: List<String> = mihomo.logs.value
    private var baseNodes: List<MihomoNode> = mihomo.nodes.value
    private var selectedNode: String? = mihomo.selectedNode.value
    private val nodeDelays = mutableMapOf<String, Long>()
    private val nodePinging = mutableSetOf<String>()
    private var profileLoaded = settings.profileLoaded
    private var loading = false
    private var mihomoBusy = false
    private var busy = false
    private var errorMessage: String? = null
    private var noticeMessage: String? = null
    private var restored = false

    private val _state = MutableStateFlow(UiProxyState())
    val state: StateFlow<UiProxyState> = _state.asStateFlow()

    val uiActions = UiProxyActions(
        onToggleProxy = { enabled -> scope.launch { toggleProxy(enabled) } },
        onSelectMode = ::selectMode,
        onRefresh = { scope.launch { refresh() } },
        onParseLink = { raw -> ProxyLinkParser.parse(raw)?.let(::toDraft) },
        onSaveProxy = { draft, id -> scope.launch { saveProxy(draft, id) } },
        onDeleteProxy = { id -> scope.launch { deleteProxy(id) } },
        onEnableProxy = { id -> scope.launch { enableProxy(id) } },
        onPingProxy = { id -> scope.launch { pingProxy(id) } },
        onImportMihomo = { raw -> scope.launch { importMihomo(raw) } },
        onStartMihomo = { scope.launch { startMihomo() } },
        onStopMihomo = { scope.launch { stopMihomo(restorePrevious = true) } },
        onSelectMihomoNode = { name -> scope.launch { selectMihomoNode(name) } },
        onPingMihomoNode = { name -> scope.launch { pingMihomoNode(name) } },
        onDismissMessage = {
            errorMessage = null
            noticeMessage = null
            publish()
        },
    )

    init {
        publish()
        scope.launch {
            mihomo.state.collect { value ->
                coreState = value
                publish()
            }
        }
        scope.launch {
            mihomo.logs.collect { value ->
                coreLogs = value
                publish()
            }
        }
        scope.launch {
            mihomo.nodes.collect { value ->
                baseNodes = value
                publish()
            }
        }
        scope.launch {
            mihomo.selectedNode.collect { value ->
                selectedNode = value
                if (value != null) {
                    settings = settings.copy(selectedMihomoNode = value)
                    settingsRepo.save(settings)
                }
                publish()
            }
        }
        scope.launch { refresh() }
    }

    fun close() {
        scope.cancel()
    }

    private fun publish() {
        val coreBusy = mihomoBusy || coreState.status == MihomoStatus.Starting || coreState.status == MihomoStatus.Stopping
        val servers = allProxies
            .filterNot { it.comment == PROXY_COMMENT_MIHOMO }
            .map { proxy ->
                UiProxyServer(
                    id = proxy.id,
                    kind = toUiKind(proxy.kind),
                    server = proxy.server,
                    port = proxy.port,
                    username = proxy.username,
                    password = proxy.password,
                    secret = proxy.secret,
                    httpOnly = proxy.httpOnly,
                    enabled = proxy.enabled,
                    latencyMs = latencies[proxy.id],
                    pinging = proxy.id in pingingIds,
                )
            }
        val nodes = baseNodes
            .filterNot { it.name == "DIRECT" || it.name == "REJECT" }
            .map { node ->
                UiMihomoNode(
                    name = node.name,
                    type = node.type,
                    selected = node.name == selectedNode || node.selected && selectedNode == null,
                    delayMs = nodeDelays[node.name] ?: node.delayMillis,
                    pinging = node.name in nodePinging,
                )
            }
        val effectiveSelected = selectedNode ?: nodes.firstOrNull { it.selected }?.name
        _state.value = UiProxyState(
            useProxy = settings.useProxy,
            mode = toUiMode(settings.mode),
            servers = servers,
            mihomo = UiMihomoCoreState(
                runState = toUiRunState(coreState.status),
                message = coreState.message,
                profileLoaded = profileLoaded,
                nodes = nodes,
                selectedNode = effectiveSelected,
                logs = coreLogs,
                socksEndpoint = "${mihomo.endpoint.host}:${mihomo.endpoint.port}",
                busy = coreBusy,
            ),
            loading = loading,
            busy = busy || coreBusy,
            error = errorMessage,
            notice = noticeMessage,
        )
    }

    private suspend fun refresh() {
        loading = true
        publish()
        try {
            val proxies = gateway.listProxies()
            allProxies = proxies
            val enabled = proxies.firstOrNull { it.enabled }
            if (enabled != null) {
                settings = settings.copy(useProxy = true)
            }
            val profile = mihomo.loadProfile()
            profileLoaded = profile != null
            if (profile != null && baseNodes.isEmpty()) {
                baseNodes = parseProfileNodes(profile, selectedNode ?: settings.selectedMihomoNode)
            }
            settings = settings.copy(profileLoaded = profileLoaded)
            settingsRepo.save(settings)
            publish()
            if (restoreOnStart && !restored) {
                restored = true
                if (enabled?.comment == PROXY_COMMENT_MIHOMO && profile != null && coreState.status != MihomoStatus.Running) {
                    startMihomo()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Could not load proxies"
        } finally {
            loading = false
            publish()
        }
    }

    private fun selectMode(mode: UiProxyMode) {
        settings = settings.copy(mode = if (mode == UiProxyMode.Mihomo) ProxyRouteMode.Mihomo else ProxyRouteMode.Tdlib)
        settingsRepo.save(settings)
        publish()
    }

    private suspend fun saveProxy(draft: UiProxyDraft, id: Int?) {
        val port = draft.port.toIntOrNull()
        if (draft.server.isBlank() || port == null || port !in 1..65_535) {
            errorMessage = "Enter a server and a valid port"
            publish()
            return
        }
        if (draft.kind == UiProxyKind.Mtproto && draft.secret.isBlank()) {
            errorMessage = "Enter the MTProto secret"
            publish()
            return
        }
        busy = true
        errorMessage = null
        publish()
        try {
            if (coreState.status == MihomoStatus.Running || coreState.status == MihomoStatus.Starting) {
                mihomo.stop()
            }
            val model = ProxyServer(
                id = id ?: 0,
                kind = fromUiKind(draft.kind),
                server = draft.server.trim(),
                port = port,
                username = draft.username.trim(),
                password = draft.password,
                secret = draft.secret.trim(),
                httpOnly = draft.httpOnly,
                comment = PROXY_COMMENT_USER,
            )
            if (id == null) {
                val newId = gateway.addProxy(model, enable = true)
                latencies.remove(newId)
            } else {
                gateway.editProxy(id, model, enable = true)
            }
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
            settingsRepo.save(settings)
            noticeMessage = "Proxy saved"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Could not save proxy"
        } finally {
            busy = false
            refresh()
        }
    }

    private suspend fun enableProxy(id: Int) {
        busy = true
        errorMessage = null
        publish()
        try {
            if (coreState.status == MihomoStatus.Running || coreState.status == MihomoStatus.Starting) {
                mihomo.stop()
            }
            gateway.enableProxy(id)
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
            settingsRepo.save(settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Could not enable proxy"
        } finally {
            busy = false
            refresh()
        }
    }

    private suspend fun deleteProxy(id: Int) {
        busy = true
        errorMessage = null
        publish()
        try {
            val wasEnabled = allProxies.firstOrNull { it.id == id }?.enabled == true
            gateway.removeProxy(id)
            latencies.remove(id)
            if (wasEnabled) {
                settings = settings.copy(useProxy = false)
                settingsRepo.save(settings)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Could not delete proxy"
        } finally {
            busy = false
            refresh()
        }
    }

    private suspend fun pingProxy(id: Int) {
        val proxy = allProxies.firstOrNull { it.id == id } ?: return
        if (!pingingIds.add(id)) return
        publish()
        try {
            latencies[id] = gateway.pingProxy(proxy)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            latencies[id] = null
        } finally {
            pingingIds.remove(id)
            publish()
        }
    }

    private suspend fun toggleProxy(enabled: Boolean) {
        if (!enabled) {
            busy = true
            try {
                if (coreState.status != MihomoStatus.Stopped) mihomo.stop()
                gateway.disableProxy()
                settings = settings.copy(useProxy = false, previousProxyId = 0)
                settingsRepo.save(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = e.message ?: "Could not disable proxy"
            } finally {
                busy = false
                refresh()
            }
            return
        }
        if (settings.mode == ProxyRouteMode.Mihomo) {
            if (!profileLoaded) {
                errorMessage = "Load a mihomo profile first"
                publish()
                return
            }
            startMihomo()
        } else {
            val target = allProxies.firstOrNull { it.enabled && it.comment != PROXY_COMMENT_MIHOMO }
                ?: allProxies.firstOrNull { it.comment != PROXY_COMMENT_MIHOMO }
            if (target == null) {
                errorMessage = "Add a TDLib proxy first"
                publish()
            } else enableProxy(target.id)
        }
    }

    private suspend fun importMihomo(raw: String) {
        if (raw.isBlank()) {
            errorMessage = "Paste a mihomo profile or proxy links"
            publish()
            return
        }
        busy = true
        errorMessage = null
        noticeMessage = null
        publish()
        try {
            val result = mihomo.saveProfile(raw)
            if (result.isFailure) throw result.exceptionOrNull() ?: IllegalStateException("Profile import failed")
            val wasRunning = coreState.status == MihomoStatus.Running || coreState.status == MihomoStatus.Starting
            if (wasRunning) mihomo.stop()
            profileLoaded = true
            val profile = mihomo.loadProfile()
            baseNodes = if (profile != null) parseProfileNodes(profile, selectedNode ?: settings.selectedMihomoNode) else emptyList()
            selectedNode = selectedNode?.takeIf { name -> baseNodes.any { it.name == name } }
            settings = settings.copy(profileLoaded = true, selectedMihomoNode = selectedNode)
            settingsRepo.save(settings)
            noticeMessage = "Profile imported (${baseNodes.size} nodes)" + if (wasRunning) ". Start Mihomo again." else ""
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Profile import failed"
        } finally {
            busy = false
            publish()
        }
    }

    private suspend fun startMihomo() {
        if (mihomoBusy) return
        mihomoBusy = true
        errorMessage = null
        noticeMessage = null
        publish()
        try {
            val started = mihomo.start()
            if (started.isFailure) {
                throw started.exceptionOrNull() ?: IllegalStateException("Mihomo failed to start")
            }
            val proxies = gateway.listProxies()
            val endpoint = mihomo.endpoint
            val existing = proxies.firstOrNull {
                it.comment == PROXY_COMMENT_MIHOMO && it.kind == ProxyKind.Socks5 && it.server == endpoint.host
            }
            val currentEnabled = proxies.firstOrNull { it.enabled && it.comment != PROXY_COMMENT_MIHOMO }
            if (currentEnabled != null) {
                settings = settings.copy(previousProxyId = currentEnabled.id)
            }
            val local = if (existing != null &&
                existing.port == endpoint.port &&
                existing.username == endpoint.username &&
                existing.password == endpoint.password
            ) existing else {
                if (existing != null) gateway.removeProxy(existing.id)
                val created = ProxyServer(
                    kind = ProxyKind.Socks5,
                    server = endpoint.host,
                    port = endpoint.port,
                    username = endpoint.username,
                    password = endpoint.password,
                    comment = PROXY_COMMENT_MIHOMO,
                )
                val id = gateway.addProxy(created, enable = false)
                created.copy(id = id)
            }
            gateway.enableProxy(local.id)
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Mihomo)
            settingsRepo.save(settings)
            noticeMessage = "Mihomo started on ${endpoint.host}:${endpoint.port}"
            publish()
            refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { mihomo.stop() }
            errorMessage = e.message ?: "Mihomo failed to start"
        } finally {
            mihomoBusy = false
            publish()
        }
    }

    private suspend fun stopMihomo(restorePrevious: Boolean) {
        if (mihomoBusy) return
        mihomoBusy = true
        errorMessage = null
        noticeMessage = null
        publish()
        try {
            mihomo.stop()
            if (restorePrevious) {
                val proxies = gateway.listProxies()
                val current = proxies.firstOrNull { it.enabled }
                if (current?.comment == PROXY_COMMENT_MIHOMO) {
                    val previousId = settings.previousProxyId
                    val previous = proxies.firstOrNull { it.id == previousId && it.comment != PROXY_COMMENT_MIHOMO }
                    if (previous != null) gateway.enableProxy(previous.id) else gateway.disableProxy()
                    settings = settings.copy(
                        useProxy = previous != null,
                        mode = if (previous != null) ProxyRouteMode.Tdlib else settings.mode,
                        previousProxyId = 0,
                    )
                } else if (current != null) {
                    settings = settings.copy(useProxy = true)
                } else {
                    settings = settings.copy(useProxy = false)
                }
            } else {
                if (allProxies.any { it.enabled }) gateway.disableProxy()
                settings = settings.copy(useProxy = false, previousProxyId = 0)
            }
            settingsRepo.save(settings)
            noticeMessage = "Mihomo stopped"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Could not stop mihomo"
        } finally {
            mihomoBusy = false
            refresh()
        }
    }

    private suspend fun selectMihomoNode(name: String) {
        errorMessage = null
        val result = mihomo.selectNode(name)
        if (result.isFailure) {
            errorMessage = result.exceptionOrNull()?.message ?: "Could not select node"
        } else {
            selectedNode = name
            settings = settings.copy(selectedMihomoNode = name)
            settingsRepo.save(settings)
        }
        publish()
    }

    private suspend fun pingMihomoNode(name: String) {
        if (!nodePinging.add(name)) return
        publish()
        try {
            val result = mihomo.pingNode(name)
            nodeDelays[name] = result.getOrNull() ?: -1L
            if (result.isFailure) errorMessage = result.exceptionOrNull()?.message ?: "Node did not answer"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            nodeDelays[name] = -1L
        } finally {
            nodePinging.remove(name)
            publish()
        }
    }

    private fun toDraft(proxy: ProxyServer): UiProxyDraft = UiProxyDraft(
        kind = toUiKind(proxy.kind),
        server = proxy.server,
        port = proxy.port.toString(),
        username = proxy.username,
        password = proxy.password,
        secret = proxy.secret,
        httpOnly = proxy.httpOnly,
    )

    private fun toUiKind(kind: ProxyKind): UiProxyKind = when (kind) {
        ProxyKind.Mtproto -> UiProxyKind.Mtproto
        ProxyKind.Socks5 -> UiProxyKind.Socks5
        ProxyKind.Http -> UiProxyKind.Http
    }

    private fun fromUiKind(kind: UiProxyKind): ProxyKind = when (kind) {
        UiProxyKind.Mtproto -> ProxyKind.Mtproto
        UiProxyKind.Socks5 -> ProxyKind.Socks5
        UiProxyKind.Http -> ProxyKind.Http
    }

    private fun toUiMode(mode: ProxyRouteMode): UiProxyMode =
        if (mode == ProxyRouteMode.Mihomo) UiProxyMode.Mihomo else UiProxyMode.Tdlib

    private fun toUiRunState(status: MihomoStatus): UiMihomoRunState = when (status) {
        MihomoStatus.Stopped -> UiMihomoRunState.Stopped
        MihomoStatus.Starting -> UiMihomoRunState.Starting
        MihomoStatus.Running -> UiMihomoRunState.Running
        MihomoStatus.Stopping -> UiMihomoRunState.Stopping
        MihomoStatus.Failed -> UiMihomoRunState.Failed
    }
}
