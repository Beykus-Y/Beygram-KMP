package com.beykus.beygram.kmp.proxy.mihomo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSURL

@Suppress("unused")
private const val IOS_APP_SUPPORT = NSApplicationSupportDirectory

/**
 * iOS has no mihomo core. This safe stub keeps the KMP framework buildable;
 * it stores the profile text and reports that the core is unavailable.
 */
private class IosMihomoCore : MihomoCoreController {
    private val prefs get() = NSUserDefaults.standardUserDefaults
    override val endpoint = LocalSocksEndpoint()
    private val _state = MutableStateFlow(MihomoRuntimeState(socksPort = MIHOMO_DEFAULT_SOCKS_PORT))
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selectedNode = MutableStateFlow<String?>(prefs.stringForKey(KEY_SELECTED)?.takeIf { it.isNotBlank() })
    override val selectedNode: StateFlow<String?> = _selectedNode.asStateFlow()

    override suspend fun loadProfile(): String? = prefs.stringForKey(KEY_PROFILE)?.takeIf { it.isNotBlank() }

    override suspend fun saveProfile(yaml: String): Result<Unit> = runCatching {
        val normalized = MihomoProfileNormalizer(endpoint).normalize(yaml).yaml
        prefs.setObject(normalized, forKey = KEY_PROFILE)
        val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
        _selectedNode.value = selected
        _nodes.value = parseProfileNodes(normalized, selected)
        Unit
    }

    override suspend fun start(): Result<Unit> {
        val error = IllegalStateException("Mihomo core is not available on iOS")
        _state.value = MihomoRuntimeState(MihomoStatus.Failed, error.message, MIHOMO_DEFAULT_SOCKS_PORT)
        return Result.failure(error)
    }

    override suspend fun stop(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, MIHOMO_DEFAULT_SOCKS_PORT)
        return Result.success(Unit)
    }

    override suspend fun selectNode(name: String): Result<Unit> {
        _selectedNode.value = name
        prefs.setObject(name, forKey = KEY_SELECTED)
        _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
        return Result.success(Unit)
    }

    override suspend fun pingNode(name: String): Result<Long> =
        Result.failure(IllegalStateException("Mihomo core is not available on iOS"))

    override fun close() = Unit

    private companion object {
        const val KEY_PROFILE = "beygram.kmp.mihomo.profile"
        const val KEY_SELECTED = "beygram.kmp.mihomo.selected"
    }
}

actual class MihomoController actual constructor() : MihomoCoreController {
    private val impl: MihomoCoreController get() = IosMihomoRuntime.shared
    override val state: StateFlow<MihomoRuntimeState> get() = impl.state
    override val logs: StateFlow<List<String>> get() = impl.logs
    override val nodes: StateFlow<List<MihomoNode>> get() = impl.nodes
    override val selectedNode: StateFlow<String?> get() = impl.selectedNode
    override val endpoint: LocalSocksEndpoint get() = impl.endpoint
    override suspend fun loadProfile(): String? = impl.loadProfile()
    override suspend fun saveProfile(yaml: String): Result<Unit> = impl.saveProfile(yaml)
    override suspend fun start(): Result<Unit> = impl.start()
    override suspend fun stop(): Result<Unit> = impl.stop()
    override suspend fun selectNode(name: String): Result<Unit> = impl.selectNode(name)
    override suspend fun pingNode(name: String): Result<Long> = impl.pingNode(name)
    override fun close() = impl.close()
}

private object IosMihomoRuntime {
    val shared: MihomoCoreController by lazy { IosMihomoCore() }
}

@Composable
actual fun rememberMihomoController(): MihomoController = remember { MihomoController() }

@Suppress("unused")
private fun applicationSupportDirectory(): String {
    val manager = NSFileManager.defaultManager
    val url: NSURL? = manager.URLForDirectory(
        NSApplicationSupportDirectory,
        domain = platform.Foundation.NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    return url?.path.orEmpty()
}
