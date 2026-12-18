package com.beykus.beygram.kmp.proxy.mihomo

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy as JavaProxy
import java.util.UUID
import kotlin.coroutines.resume

internal object AndroidMihomoEnvironment {
    @Volatile
    var appContext: Context? = null
}

private object AndroidMihomoRuntime {
    val shared: AndroidMihomoCore by lazy { AndroidMihomoCore() }
}

/**
 * Android controller ported 1-to-1 from BeyGram's libmihomo bridge:
 * loopback SOCKS listener on 127.0.0.1:17891 with per-installation credentials,
 * profile normalization, node selection persistence and JNI action API.
 * The native wrapper is accessed through reflection so the KMP build does not need the AAR at compile time;
 * when libmihomo is not bundled, start fails with a clear message.
 */
private class AndroidMihomoCore : MihomoCoreController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context: Context? get() = AndroidMihomoEnvironment.appContext
    private val home: File by lazy {
        val dir = context?.noBackupFilesDir?.resolve("mihomo")
            ?: File(System.getProperty("java.io.tmpdir") ?: ".", "beygram-mihomo")
        dir.apply { mkdirs() }
    }
    private val profileFile: File by lazy { File(home, "config.yaml") }
    private val selectionFile: File by lazy { File(home, "selected-node.txt") }
    private val credentialsFile: File by lazy { File(home, "loopback.credentials") }
    private val credentials: Credentials by lazy { loadCredentials() }
    private val normalizer by lazy {
        MihomoProfileNormalizer(LocalSocksEndpoint("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, credentials.user, credentials.pass))
    }

    override val endpoint: LocalSocksEndpoint
        get() = LocalSocksEndpoint("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, credentials.user, credentials.pass)
    private val _state = MutableStateFlow(MihomoRuntimeState(socksPort = MIHOMO_DEFAULT_SOCKS_PORT))
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selectedNode = MutableStateFlow<String?>(null)
    override val selectedNode: StateFlow<String?> = _selectedNode.asStateFlow()
    private var initialized = false

    init {
        _selectedNode.value = readSelection()
        runCatching { profileFile.takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()?.let { yaml ->
            _nodes.value = parseProfileNodes(yaml, _selectedNode.value)
        }
    }

    override suspend fun loadProfile(): String? = withContext(Dispatchers.IO) {
        profileFile.takeIf { it.isFile && it.length() > 0L }?.readText(Charsets.UTF_8)
    }

    override suspend fun saveProfile(yaml: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizer.normalize(yaml).yaml
            val temp = File(home, "config-${System.nanoTime()}.tmp")
            temp.writeText(normalized, Charsets.UTF_8)
            if (profileFile.exists()) profileFile.delete()
            if (!temp.renameTo(profileFile)) {
                profileFile.writeText(normalized, Charsets.UTF_8)
                temp.delete()
            }
            val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
            _selectedNode.value = selected
            _nodes.value = parseProfileNodes(normalized, selected)
            appendLog("Profile saved")
            Unit
        }
    }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        _state.value = MihomoRuntimeState(MihomoStatus.Starting, null, MIHOMO_DEFAULT_SOCKS_PORT)
        try {
            require(profileFile.isFile && profileFile.length() > 0L) { "Load a mihomo profile first" }
            loadNativeCore()
            // Re-normalize a profile saved by an earlier build before applying it.
            val stored = profileFile.readText(Charsets.UTF_8)
            val normalized = normalizer.normalize(stored).yaml
            if (normalized != stored) {
                profileFile.writeText(normalized, Charsets.UTF_8)
            }
            val isInit = invokeAction("getIsInit") as? Boolean ?: false
            val selectedMap = JSONObject().apply {
                _selectedNode.value?.takeIf { it.isNotBlank() }?.let { put(MIHOMO_DEFAULT_GROUP, it) }
            }
            if (isInit) {
                val result = invokeAction("setupConfig", JSONObject().put("selected-map", selectedMap).toString()) as? String
                if (!result.isNullOrBlank()) error(result)
            } else {
                val init = JSONObject()
                    .put("home-dir", home.absolutePath)
                    .put("version", Build.VERSION.SDK_INT)
                val result = quickSetup(init.toString(), JSONObject().put("selected-map", selectedMap).toString())
                if (result.isNotBlank()) error(result)
            }
            initialized = true
            runCatching { invokeAction("startLog") }
            val started = invokeAction("startListener") as? Boolean ?: false
            if (!started) error("Mihomo listener did not start")
            awaitReady()
            refreshNodes()
            val chosen = _selectedNode.value
            if (chosen != null && _nodes.value.any { it.name == chosen }) {
                runCatching { selectNode(chosen) }
            }
            _state.value = MihomoRuntimeState(MihomoStatus.Running, null, MIHOMO_DEFAULT_SOCKS_PORT)
            appendLog("Mihomo started on 127.0.0.1:$MIHOMO_DEFAULT_SOCKS_PORT")
            Result.success(Unit)
        } catch (error: Throwable) {
            runCatching { if (isCoreLoaded()) invokeAction("stopListener") }
            val message = error.message ?: error::class.simpleName ?: "mihomo failed to start"
            _state.value = MihomoRuntimeState(MihomoStatus.Failed, message, MIHOMO_DEFAULT_SOCKS_PORT)
            appendLog("Start failed: $message")
            Result.failure(error)
        }
    }

    override suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopping, null, MIHOMO_DEFAULT_SOCKS_PORT)
        runCatching { if (isCoreLoaded()) invokeAction("stopListener") }
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, MIHOMO_DEFAULT_SOCKS_PORT)
        appendLog("Mihomo stopped")
        Result.success(Unit)
    }

    override suspend fun selectNode(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (initialized && isCoreLoaded()) {
                val data = JSONObject().put("group-name", MIHOMO_DEFAULT_GROUP).put("proxy-name", name)
                invokeAction("changeProxy", data.toString())
                runCatching { invokeAction("resetConnections") }
            }
            _selectedNode.value = name
            writeSelection(name)
            _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
            Unit
        }
    }

    override suspend fun pingNode(name: String): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            if (_state.value.status != MihomoStatus.Running) error("Mihomo is not running")
            val data = JSONObject()
                .put("proxy-name", name)
                .put("test-url", MIHOMO_HEALTH_CHECK_URL)
                .put("timeout", 5_000)
            val raw = invokeAction("testDelay", data.toString())
            val delay = when (raw) {
                is Number -> raw.toLong()
                is String -> MiniJson.obj(runCatching { MiniJson.parse(raw) }.getOrNull())?.let { result ->
                    MiniJson.number(result["value"])?.toLong() ?: MiniJson.number(result["Value"])?.toLong()
                } ?: -1L
                else -> -1L
            }
            if (delay < 0) error("Unreachable")
            _nodes.value = _nodes.value.map { if (it.name == name) it.copy(delayMillis = delay) else it }
            delay
        }
    }

    override fun close() = Unit

    private fun appendLog(line: String) {
        val clean = line.filterNot { it.isISOControl() }.take(240)
        if (clean.isBlank()) return
        _logs.value = (_logs.value + clean).takeLast(160)
    }

    private fun awaitReady() {
        val deadline = System.nanoTime() + 6_000_000_000L
        while (System.nanoTime() < deadline) {
            val probe = runCatching {
                LoopbackSocksProbe.check("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, credentials.user, credentials.pass)
            }.getOrNull()
            when (probe) {
                LoopbackSocksProbe.Result.OWN_LISTENER -> return
                LoopbackSocksProbe.Result.FOREIGN_LISTENER -> error("Port $MIHOMO_DEFAULT_SOCKS_PORT is held by another app")
                null -> Thread.sleep(120)
            }
        }
        error("Mihomo is not accepting connections on 127.0.0.1:$MIHOMO_DEFAULT_SOCKS_PORT")
    }

    private suspend fun refreshNodes() {
        val raw = invokeAction("getProxies") as? String ?: return
        val parsed = parseMihomoProxiesJson(raw)
        if (parsed.isNotEmpty()) {
            _nodes.value = parsed
            parsed.firstOrNull { it.selected }?.let { _selectedNode.value = it.name }
        }
    }

    private fun isCoreLoaded(): Boolean = runCatching {
        val cls = Class.forName(CLASH_CLASS)
        cls.getMethod("isLoaded").invoke(null) as? Boolean ?: false
    }.getOrDefault(false)

    private fun clashClass(): Class<*> = runCatching { Class.forName(CLASH_CLASS) }
        .getOrElse { error("libmihomo core is not bundled in this build") }

    private fun loadNativeCore() {
        val cls = clashClass()
        if (isCoreLoaded()) return
        val dir = context?.applicationInfo?.nativeLibraryDir
            ?: error("Application context is not available for the native core")
        cls.getMethod("load", String::class.java).invoke(null, dir)
    }

    private fun findMethod(name: String, paramCount: Int): Method? = runCatching {
        clashClass().methods.firstOrNull { it.name == name && it.parameterTypes.size == paramCount }
    }.getOrNull()

    private suspend fun invokeAction(method: String, data: Any? = null): Any? =
        suspendCancellableCoroutine { continuation ->
            val action = JSONObject().put("id", UUID.randomUUID().toString()).put("method", method)
            if (data != null) action.put("data", data)
            val target = findMethod("invokeAction", 2)
            val callbackClass = target?.parameterTypes?.get(1)
            if (target == null || callbackClass == null) {
                continuation.resumeWith(Result.failure(IllegalStateException("libmihomo action API is unavailable")))
                return@suspendCancellableCoroutine
            }
            val callback = callbackProxy(callbackClass) { raw ->
                if (!continuation.isActive) return@callbackProxy
                val parsed = runCatching { MiniJson.obj(MiniJson.parse(raw.orEmpty())) }.getOrNull()
                if (parsed == null) {
                    continuation.resumeWith(Result.failure(IllegalStateException("Bad mihomo core response")))
                    return@callbackProxy
                }
                val code = MiniJson.number(parsed["code"])?.toInt() ?: -1
                val value = parsed["data"]
                if (code != 0) {
                    continuation.resumeWith(Result.failure(IllegalStateException(value?.toString() ?: "mihomo core error")))
                } else {
                    continuation.resume(value)
                }
            }
            try {
                target.invoke(null, action.toString(), callback)
            } catch (error: Throwable) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }
        }

    private suspend fun quickSetup(initJson: String, setupJson: String): String =
        suspendCancellableCoroutine { continuation ->
            val target = findMethod("quickSetup", 3)
            val callbackClass = target?.parameterTypes?.get(2)
            if (target == null || callbackClass == null) {
                continuation.resume("libmihomo quickSetup is unavailable")
                return@suspendCancellableCoroutine
            }
            val callback = callbackProxy(callbackClass) { raw ->
                if (continuation.isActive) continuation.resume(raw.orEmpty())
            }
            try {
                target.invoke(null, initJson, setupJson, callback)
            } catch (error: Throwable) {
                if (continuation.isActive) continuation.resume(error.message ?: error::class.simpleName.orEmpty())
            }
        }

    private fun callbackProxy(callbackClass: Class<*>, onResult: (String?) -> Unit): Any =
        JavaProxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { _, method, args ->
            if (method.name == "invoke" || method.name == "accept" || method.name == "onResult" ||
                method.parameterCount == 1 && method.parameterTypes[0] == String::class.java) {
                val raw = args?.firstOrNull() as? String
                onResult(raw)
            }
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Void.TYPE, Unit::class.java -> null
                else -> null
            }
        }

    private fun readSelection(): String? {
        val ctx = context
        if (ctx != null) {
            val prefs = ctx.getSharedPreferences("mihomo-selection", Context.MODE_PRIVATE)
            return prefs.getString(MIHOMO_DEFAULT_GROUP, null)?.takeIf { it.isNotBlank() }
        }
        return runCatching { selectionFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun writeSelection(name: String) {
        val ctx = context
        if (ctx != null) {
            ctx.getSharedPreferences("mihomo-selection", Context.MODE_PRIVATE)
                .edit().putString(MIHOMO_DEFAULT_GROUP, name).apply()
        } else {
            runCatching { selectionFile.writeText(name) }
        }
    }

    private fun loadCredentials(): Credentials {
        val ctx = context
        if (ctx != null) {
            val prefs = ctx.getSharedPreferences("mihomo-loopback", Context.MODE_PRIVATE)
            val user = prefs.getString("username", null)
            val pass = prefs.getString("password", null)
            if (!user.isNullOrEmpty() && !pass.isNullOrEmpty()) return Credentials(user, pass)
            val created = Credentials(randomToken(), randomToken())
            prefs.edit().putString("username", created.user).putString("password", created.pass).commit()
            return created
        }
        if (credentialsFile.isFile) {
            val parts = credentialsFile.readText().trim().split('\n')
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                return Credentials(parts[0].trim(), parts[1].trim())
            }
        }
        val created = Credentials(randomToken(), randomToken())
        runCatching { credentialsFile.writeText("${created.user}\n${created.pass}\n") }
        return created
    }

    private fun randomToken(): String = UUID.randomUUID().toString().replace("-", "") +
        UUID.randomUUID().toString().replace("-", "")

    private data class Credentials(val user: String, val pass: String)

    private companion object {
        const val CLASH_CLASS = "io.github.oviron.libmihomo.Clash"
    }
}

actual class MihomoController actual constructor() : MihomoCoreController {
    private val impl: MihomoCoreController get() = AndroidMihomoRuntime.shared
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

@Composable
actual fun rememberMihomoController(): MihomoController {
    val context = LocalContext.current.applicationContext
    AndroidMihomoEnvironment.appContext = context
    return remember(context) { MihomoController() }
}
