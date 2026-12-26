package com.beykus.beygram.kmp.proxy.mihomo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.proxy.IosProfileFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSUserDefaults
import kotlin.random.Random

private fun iosRandomToken(): String {
    val alphabet = "0123456789abcdef"
    return buildString(32) {
        repeat(32) { append(alphabet[Random.nextInt(alphabet.length)]) }
    }
}

/**
 * iOS has no mihomo core. This safe stub keeps the KMP framework buildable.
 * The profile lives in Application Support (excluded from backup, file-protected), never in NSUserDefaults;
 * start/ping/select honestly report that the core is unavailable.
 * Needs an iOS compile check on macOS.
 */
private class IosMihomoCore : MihomoCoreController {
    private val prefs get() = NSUserDefaults.standardUserDefaults
    private val profilePath: String by lazy {
        val dir = IosProfileFiles.directoryPath()
        "$dir/profile.yaml"
    }
    private val localEndpoint = LocalSocksEndpoint(
        "127.0.0.1",
        MIHOMO_DEFAULT_SOCKS_PORT,
        iosRandomToken(),
        iosRandomToken(),
    )
    override val endpoint = localEndpoint
    private val _state = MutableStateFlow(MihomoRuntimeState(socksPort = MIHOMO_DEFAULT_SOCKS_PORT))
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selectedNode = MutableStateFlow<String?>(prefs.stringForKey(KEY_SELECTED)?.takeIf { it.isNotBlank() })
    override val selectedNode: StateFlow<String?> = _selectedNode.asStateFlow()

    init {
        // Migrate a profile left in NSUserDefaults by older builds into the protected file.
        val legacy = runCatching { prefs.stringForKey(KEY_LEGACY_PROFILE) }.getOrNull()?.takeIf { it.isNotBlank() }
        if (legacy != null) {
            runCatching { IosProfileFiles.writeText(profilePath, legacy) }
            prefs.removeObjectForKey(KEY_LEGACY_PROFILE)
        }
        val profile = runCatching { IosProfileFiles.readText(profilePath) }.getOrNull()
        if (profile != null) {
            _nodes.value = parseProfileNodes(profile, _selectedNode.value)
        }
    }

    override suspend fun loadProfile(): String? =
        runCatching { IosProfileFiles.readText(profilePath) }.getOrNull()?.takeIf { it.isNotBlank() }

    override suspend fun saveProfile(yaml: String): Result<Unit> = runCatching {
        val normalized = MihomoProfileNormalizer(endpoint).normalize(yaml).yaml
        if (!IosProfileFiles.writeText(profilePath, normalized)) {
            error("Не удалось сохранить профиль mihomo")
        }
        val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
        _selectedNode.value = selected
        if (selected != null) prefs.setObject(selected, forKey = KEY_SELECTED) else prefs.removeObjectForKey(KEY_SELECTED)
        _nodes.value = parseProfileNodes(normalized, selected)
        Unit
    }

    override suspend fun start(): Result<Unit> {
        val error = IllegalStateException("Ядро mihomo недоступно на iOS")
        _state.value = MihomoRuntimeState(MihomoStatus.Failed, error.message, MIHOMO_DEFAULT_SOCKS_PORT)
        return Result.failure(error)
    }

    override suspend fun stop(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, MIHOMO_DEFAULT_SOCKS_PORT)
        return Result.success(Unit)
    }

    override suspend fun selectNode(name: String): Result<Unit> {
        // The stub has no running core, so selecting a node cannot succeed.
        return Result.failure(IllegalStateException("Ядро mihomo недоступно на iOS"))
    }

    override suspend fun pingNode(name: String): Result<Long> =
        Result.failure(IllegalStateException("Ядро mihomo недоступно на iOS"))

    override fun close() = Unit

    private companion object {
        const val KEY_SELECTED = "beygram.kmp.mihomo.selected"
        const val KEY_LEGACY_PROFILE = "beygram.kmp.mihomo.profile"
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
