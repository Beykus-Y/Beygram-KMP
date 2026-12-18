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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Bridges the TDLib proxy gateway, the mihomo core controller and local settings.
 * The UI only sees [UiProxyState] and [UiProxyActions].
 *
 * All mutable state is confined to a single-threaded dispatcher
 * ([Dispatchers.Default.limitedParallelism] by default): every collector and every UI action runs
 * on [scope], so maps/sets and plain fields are never touched concurrently.
 */
class ProxyWorkspaceController internal constructor(
    private val gateway: ProxyGateway,
    private val mihomo: MihomoCoreController,
    store: ProxySettingsStore,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
    private val restoreOnStart: Boolean = true,
) {
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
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
    private var importedProfileVersion = 0L
    private var proxySaveVersion = 0L

    private val _state = MutableStateFlow(UiProxyState())
    val state: StateFlow<UiProxyState> = _state.asStateFlow()

    val uiActions = UiProxyActions(
        onToggleProxy = { enabled -> scope.launch { toggleProxy(enabled) } },
        onSelectMode = { mode -> scope.launch { selectMode(mode) } },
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
            scope.launch {
                errorMessage = null
                noticeMessage = null
                publish()
            }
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
            importedProfileVersion = importedProfileVersion,
            proxySaveVersion = proxySaveVersion,
        )
    }

    private suspend fun refresh() {
        loading = true
        publish()
        try {
            val proxies = gateway.listProxies()
            allProxies = proxies
            val enabled = proxies.firstOrNull { it.enabled }
            val profile = mihomo.loadProfile()
            profileLoaded = profile != null
            if (profile != null && baseNodes.isEmpty()) {
                baseNodes = parseProfileNodes(profile, selectedNode ?: settings.selectedMihomoNode)
            }
            val nextMode = when {
                enabled == null -> settings.mode
                enabled.comment == PROXY_COMMENT_MIHOMO -> ProxyRouteMode.Mihomo
                else -> ProxyRouteMode.Tdlib
            }
            settings = settings.copy(
                useProxy = enabled != null,
                mode = nextMode,
                profileLoaded = profileLoaded,
            )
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
            errorMessage = e.message ?: "Не удалось загрузить прокси"
        } finally {
            loading = false
            publish()
        }
    }

    private suspend fun selectMode(mode: UiProxyMode) {
        val target = if (mode == UiProxyMode.Mihomo) ProxyRouteMode.Mihomo else ProxyRouteMode.Tdlib
        if (target == settings.mode) return
        if (target == ProxyRouteMode.Mihomo) {
            if (!profileLoaded) {
                errorMessage = "Сначала загрузите профиль mihomo"
                noticeMessage = null
                publish()
                return
            }
            settings = settings.copy(mode = ProxyRouteMode.Mihomo)
            settingsRepo.save(settings)
            if (settings.useProxy) startMihomo() else publish()
        } else {
            if (coreState.status == MihomoStatus.Running || coreState.status == MihomoStatus.Starting) {
                stopMihomo(restorePrevious = true)
            } else {
                settings = settings.copy(mode = ProxyRouteMode.Tdlib)
                settingsRepo.save(settings)
                publish()
            }
        }
    }

    private suspend fun saveProxy(draft: UiProxyDraft, id: Int?) {
        val port = draft.port.toIntOrNull()
        if (draft.server.isBlank() || port == null || port !in 1..65_535) {
            errorMessage = "Укажите сервер и корректный порт"
            noticeMessage = null
            proxySaveVersion++
            publish()
            return
        }
        if (draft.kind == UiProxyKind.Mtproto && draft.secret.isBlank()) {
            errorMessage = "Укажите секрет MTProto"
            noticeMessage = null
            proxySaveVersion++
            publish()
            return
        }
        busy = true
        errorMessage = null
        noticeMessage = null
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
            noticeMessage = "Прокси сохранён"
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Не удалось сохранить прокси"
        } finally {
            proxySaveVersion++
            busy = false
            refresh()
        }
    }

    private suspend fun enableProxy(id: Int) {
        busy = true
        errorMessage = null
        noticeMessage = null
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
            errorMessage = e.message ?: "Не удалось включить прокси"
        } finally {
            busy = false
            refresh()
        }
    }

    private suspend fun deleteProxy(id: Int) {
        busy = true
        errorMessage = null
        noticeMessage = null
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
            errorMessage = e.message ?: "Не удалось удалить прокси"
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
            errorMessage = null
            noticeMessage = null
            try {
                if (coreState.status != MihomoStatus.Stopped) mihomo.stop()
                gateway.disableProxy()
                settings = settings.copy(useProxy = false, previousProxyId = 0)
                settingsRepo.save(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = e.message ?: "Не удалось отключить прокси"
            } finally {
                busy = false
                refresh()
            }
            return
        }
        if (settings.mode == ProxyRouteMode.Mihomo) {
            if (!profileLoaded) {
                errorMessage = "Сначала загрузите профиль mihomo"
                publish()
                return
            }
            startMihomo()
        } else {
            val target = allProxies.firstOrNull { it.enabled && it.comment != PROXY_COMMENT_MIHOMO }
                ?: allProxies.firstOrNull { it.comment != PROXY_COMMENT_MIHOMO }
            if (target == null) {
                errorMessage = "Сначала добавьте прокси TDLib"
                publish()
            } else enableProxy(target.id)
        }
    }

    private suspend fun importMihomo(raw: String) {
        if (raw.isBlank()) {
            errorMessage = "Вставьте профиль mihomo или прокси-ссылки"
            publish()
            return
        }
        busy = true
        errorMessage = null
        noticeMessage = null
        publish()
        try {
            val wasRunning = coreState.status == MihomoStatus.Running || coreState.status == MihomoStatus.Starting
            val previousProfile = if (wasRunning) runCatching { mihomo.loadProfile() }.getOrNull() else null
            val previousEnabledId = if (wasRunning) findPreviousTdlibProxyId() else settings.previousProxyId.takeIf { it > 0 }
            val result = mihomo.saveProfile(raw)
            if (result.isFailure) throw result.exceptionOrNull() ?: IllegalStateException("Импорт профиля не удался")
            val profile = mihomo.loadProfile()
            profileLoaded = profile != null
            baseNodes = if (profile != null) {
                parseProfileNodes(profile, selectedNode ?: settings.selectedMihomoNode)
            } else {
                emptyList()
            }
            selectedNode = selectedNode?.takeIf { name -> baseNodes.any { it.name == name } }
                ?: settings.selectedMihomoNode?.takeIf { name -> baseNodes.any { it.name == name } }
            settings = settings.copy(profileLoaded = profileLoaded, selectedMihomoNode = selectedNode)
            settingsRepo.save(settings)
            if (wasRunning) {
                val restarted = restartMihomoAfterImport(previousProfile, previousEnabledId)
                if (restarted.isFailure) {
                    throw restarted.exceptionOrNull() ?: IllegalStateException("Не удалось перезапустить mihomo с новым профилем")
                }
                noticeMessage = "Профиль импортирован (${baseNodes.size} узлов). Mihomo перезапущен на ${mihomo.endpoint.host}:${mihomo.endpoint.port}"
            } else {
                noticeMessage = "Профиль импортирован (${baseNodes.size} узлов)"
            }
            importedProfileVersion++
            publish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Импорт профиля не удался"
            publish()
        } finally {
            busy = false
            refresh()
        }
    }

    /** Restarts a running mihomo with a freshly imported profile; rolls TDLib and the profile back on failure. */
    private suspend fun restartMihomoAfterImport(previousProfile: String?, previousEnabledId: Int?): Result<Unit> {
        return try {
            mihomo.stop()
            val started = mihomo.start()
            if (started.isFailure) throw started.exceptionOrNull() ?: IllegalStateException("Запуск mihomo не удался")
            routeThroughMihomoEndpoint()
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Mihomo)
            settingsRepo.save(settings)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { mihomo.stop() }
            runCatching { restoreTdlibRoute(previousEnabledId) }
            if (previousProfile != null) {
                val restored = runCatching { mihomo.saveProfile(previousProfile) }
                if (restored.isSuccess) {
                    val profile = runCatching { mihomo.loadProfile() }.getOrNull()
                    profileLoaded = profile != null
                    baseNodes = if (profile != null) {
                        parseProfileNodes(profile, settings.selectedMihomoNode)
                    } else {
                        emptyList()
                    }
                    selectedNode = settings.selectedMihomoNode?.takeIf { name -> baseNodes.any { it.name == name } }
                    settings = settings.copy(profileLoaded = profileLoaded, selectedMihomoNode = selectedNode)
                    runCatching { settingsRepo.save(settings) }
                }
            }
            val reason = e.message ?: "ошибка запуска"
            Result.failure(IllegalStateException("Не удалось перезапустить mihomo с новым профилем ($reason). Восстановлено предыдущее подключение."))
        }
    }

    private suspend fun startMihomo() {
        if (mihomoBusy) return
        mihomoBusy = true
        errorMessage = null
        noticeMessage = null
        publish()
        val previousEnabledId = findPreviousTdlibProxyId()
        try {
            val started = mihomo.start()
            if (started.isFailure) {
                throw started.exceptionOrNull() ?: IllegalStateException("Запуск mihomo не удался")
            }
            routeThroughMihomoEndpoint()
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Mihomo)
            settingsRepo.save(settings)
            noticeMessage = "Mihomo запущен на ${mihomo.endpoint.host}:${mihomo.endpoint.port}"
            publish()
            refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { mihomo.stop() }
            runCatching { restoreTdlibRoute(previousEnabledId) }
            errorMessage = e.message ?: "Запуск mihomo не удался"
            refresh()
        } finally {
            mihomoBusy = false
            publish()
        }
    }

    /** Creates/updates the loopback TDLib proxy entry, enables it and remembers the previous TDLib proxy id. */
    private suspend fun routeThroughMihomoEndpoint() {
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
        ) {
            existing
        } else {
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
        try {
            gateway.enableProxy(local.id)
        } catch (e: Throwable) {
            if (existing == null || existing.id != local.id) runCatching { gateway.removeProxy(local.id) }
            throw e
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
                    if (previous != null) {
                        gateway.enableProxy(previous.id)
                        settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
                    } else {
                        gateway.disableProxy()
                        settings = settings.copy(useProxy = false, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
                    }
                } else if (current != null) {
                    settings = settings.copy(useProxy = true, previousProxyId = 0)
                } else {
                    settings = settings.copy(useProxy = false, previousProxyId = 0)
                }
            } else {
                if (allProxies.any { it.enabled }) gateway.disableProxy()
                settings = settings.copy(useProxy = false, previousProxyId = 0)
            }
            settingsRepo.save(settings)
            noticeMessage = "Mihomo остановлен"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorMessage = e.message ?: "Не удалось остановить mihomo"
        } finally {
            mihomoBusy = false
            refresh()
        }
    }

    private suspend fun findPreviousTdlibProxyId(): Int {
        val proxies = runCatching { gateway.listProxies() }.getOrNull().orEmpty()
        return proxies.firstOrNull { it.enabled && it.comment != PROXY_COMMENT_MIHOMO }?.id
            ?: settings.previousProxyId.takeIf { it > 0 }
            ?: 0
    }

    /** Restores the TDLib route after a failed Mihomo start; disables the proxy if nothing can be restored. */
    private suspend fun restoreTdlibRoute(fallbackProxyId: Int?) {
        val proxies = runCatching { gateway.listProxies() }.getOrNull().orEmpty()
        val current = proxies.firstOrNull { it.enabled }
        if (current != null && current.comment != PROXY_COMMENT_MIHOMO) {
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
            settingsRepo.save(settings)
            return
        }
        val candidates = listOfNotNull(fallbackProxyId?.takeIf { it > 0 }, settings.previousProxyId.takeIf { it > 0 }).distinct()
        var restored: ProxyServer? = null
        for (candidateId in candidates) {
            val proxy = proxies.firstOrNull { it.id == candidateId && it.comment != PROXY_COMMENT_MIHOMO }
            if (proxy != null) {
                if (runCatching { gateway.enableProxy(proxy.id) }.isSuccess) {
                    restored = proxy
                    break
                }
            }
        }
        if (restored != null) {
            settings = settings.copy(useProxy = true, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
            settingsRepo.save(settings)
        } else {
            runCatching { gateway.disableProxy() }
            settings = settings.copy(useProxy = false, mode = ProxyRouteMode.Tdlib, previousProxyId = 0)
            settingsRepo.save(settings)
        }
    }

    private suspend fun selectMihomoNode(name: String) {
        errorMessage = null
        val result = mihomo.selectNode(name)
        if (result.isFailure) {
            errorMessage = result.exceptionOrNull()?.message ?: "Не удалось выбрать узел"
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
            if (result.isFailure) errorMessage = result.exceptionOrNull()?.message ?: "Узел не ответил"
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
