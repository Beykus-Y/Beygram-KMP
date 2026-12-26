package com.beykus.beygram.kmp.proxy.mihomo

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.proxy.AndroidProxySecretCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy as JavaProxy
import java.util.UUID
import kotlin.coroutines.resume

private const val ACTION_TIMEOUT_MS = 10_000L
private const val SHORT_ACTION_TIMEOUT_MS = 3_000L

internal object AndroidMihomoEnvironment {
    @Volatile
    var appContext: Context? = null
}

private object AndroidMihomoRuntime {
    val shared: AndroidMihomoCore by lazy { AndroidMihomoCore() }
}

/**
 * Android controller ported from BeyGram's libmihomo bridge:
 * loopback SOCKS listener on 127.0.0.1:17891 with per-installation credentials,
 * profile normalization, node selection persistence and JNI action API.
 * The native wrapper is accessed through reflection so the KMP build does not need the AAR at compile time;
 * when libmihomo is not bundled, start fails with a clear message.
 *
 * R8 keep rule required (owned by package 1): `-keep class io.github.oviron.libmihomo.** { *; }`.
 */
private class AndroidMihomoCore : MihomoCoreController {
    private val mutex = Mutex()
    private val context: Context
        get() = AndroidMihomoEnvironment.appContext
            ?: error("Контекст приложения недоступен для ядра mihomo")
    private val appContext: Context by lazy { context.applicationContext ?: context }
    private val home: File by lazy {
        File(appContext.noBackupFilesDir, "mihomo").apply { mkdirs() }
    }
    // Native Mihomo consumes the normalized authentication in app-private YAML;
    // only the separately persisted loopback credentials use AndroidKeyStore encryption.
    private val profileFile: File get() = File(home, "config.yaml")
    private val selectionFile: File get() = File(home, "selected-node.txt")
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
        mutex.withLock {
            runCatching {
                val normalized = normalizer.normalize(yaml).yaml
                writeFileAtomically(profileFile, normalized)
                val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
                _selectedNode.value = selected
                _nodes.value = parseProfileNodes(normalized, selected)
                appendLog("Профиль сохранён")
                Unit
            }
        }
    }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            _state.value = MihomoRuntimeState(MihomoStatus.Starting, null, MIHOMO_DEFAULT_SOCKS_PORT)
            try {
                require(profileFile.isFile && profileFile.length() > 0L) { "Сначала загрузите профиль mihomo" }
                loadNativeCore()
                // Re-normalize a profile saved by an earlier build before applying it.
                val stored = profileFile.readText(Charsets.UTF_8)
                val normalized = normalizer.normalize(stored).yaml
                if (normalized != stored) {
                    writeFileAtomically(profileFile, normalized)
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
                runCatching { invokeAction("startLog", timeoutMs = SHORT_ACTION_TIMEOUT_MS) }
                val started = invokeAction("startListener") as? Boolean ?: false
                if (!started) error("Слушатель mihomo не запустился")
                awaitReady()
                refreshNodes()
                val chosen = _selectedNode.value
                if (chosen != null && _nodes.value.any { it.name == chosen }) {
                    runCatching { changeProxyInternal(chosen) }
                }
                _state.value = MihomoRuntimeState(MihomoStatus.Running, null, MIHOMO_DEFAULT_SOCKS_PORT)
                appendLog("Mihomo запущен на 127.0.0.1:$MIHOMO_DEFAULT_SOCKS_PORT")
                Result.success(Unit)
            } catch (error: TimeoutCancellationException) {
                cleanupAfterStartFailure()
                val message = "Таймаут ответа ядра mihomo"
                _state.value = MihomoRuntimeState(MihomoStatus.Failed, message, MIHOMO_DEFAULT_SOCKS_PORT)
                appendLog("Ошибка запуска: $message")
                Result.failure(IllegalStateException(message))
            } catch (error: CancellationException) {
                cleanupAfterStartFailure()
                _state.value = MihomoRuntimeState(MihomoStatus.Failed, null, MIHOMO_DEFAULT_SOCKS_PORT)
                throw error
            } catch (error: Throwable) {
                cleanupAfterStartFailure()
                val message = error.message?.take(240) ?: error::class.simpleName ?: "Не удалось запустить mihomo"
                _state.value = MihomoRuntimeState(MihomoStatus.Failed, message, MIHOMO_DEFAULT_SOCKS_PORT)
                appendLog("Ошибка запуска: $message")
                Result.failure(error)
            }
        }
    }

    private suspend fun cleanupAfterStartFailure() {
        initialized = false
        runCatching { if (isCoreLoaded()) invokeAction("stopListener", timeoutMs = SHORT_ACTION_TIMEOUT_MS) }
    }

    override suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            _state.value = MihomoRuntimeState(MihomoStatus.Stopping, null, MIHOMO_DEFAULT_SOCKS_PORT)
            runCatching { if (isCoreLoaded()) invokeAction("stopListener", timeoutMs = SHORT_ACTION_TIMEOUT_MS) }
            runCatching { if (isCoreLoaded()) invokeAction("stopLog", timeoutMs = SHORT_ACTION_TIMEOUT_MS) }
            initialized = false
            _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, MIHOMO_DEFAULT_SOCKS_PORT)
            appendLog("Mihomo остановлен")
            Result.success(Unit)
        }
    }

    override suspend fun selectNode(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (initialized && isCoreLoaded()) changeProxyInternal(name)
                _selectedNode.value = name
                writeSelection(name)
                _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
                Unit
            }
        }
    }

    private suspend fun changeProxyInternal(name: String) {
        val data = JSONObject().put("group-name", MIHOMO_DEFAULT_GROUP).put("proxy-name", name)
        invokeAction("changeProxy", data.toString())
        runCatching { invokeAction("resetConnections", timeoutMs = SHORT_ACTION_TIMEOUT_MS) }
    }

    override suspend fun pingNode(name: String): Result<Long> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (_state.value.status != MihomoStatus.Running) error("Mihomo не запущен")
                val data = JSONObject()
                    .put("proxy-name", name)
                    .put("test-url", MIHOMO_HEALTH_CHECK_URL)
                    .put("timeout", 5_000)
                val raw = invokeAction("testDelay", data.toString())
                val delayMs = when (raw) {
                    is Number -> raw.toLong()
                    is String -> MiniJson.obj(runCatching { MiniJson.parse(raw) }.getOrNull())?.let { result ->
                        MiniJson.number(result["value"])?.toLong() ?: MiniJson.number(result["Value"])?.toLong()
                    } ?: -1L
                    else -> -1L
                }
                if (delayMs < 0) error("Узел недоступен")
                _nodes.value = _nodes.value.map { if (it.name == name) it.copy(delayMillis = delayMs) else it }
                delayMs
            }
        }
    }

    override fun close() = Unit

    private fun appendLog(line: String) {
        var clean = line.filterNot { it.isISOControl() }.take(240)
        if (clean.isBlank()) return
        runCatching {
            val creds = credentials
            clean = clean.replace(creds.pass, "***").replace(creds.user, "***")
        }
        _logs.update { previous -> (previous + clean).takeLast(160) }
    }

    private suspend fun awaitReady() {
        val deadline = System.nanoTime() + 6_000_000_000L
        while (System.nanoTime() < deadline) {
            val probe = runCatching {
                LoopbackSocksProbe.check("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, credentials.user, credentials.pass)
            }.getOrNull()
            when (probe) {
                LoopbackProbeResult.OWN_LISTENER -> return
                LoopbackProbeResult.FOREIGN_LISTENER -> error("Порт $MIHOMO_DEFAULT_SOCKS_PORT занят другим приложением")
                null -> delay(120)
            }
        }
        error("Mihomo не принимает подключения на 127.0.0.1:$MIHOMO_DEFAULT_SOCKS_PORT")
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
        .getOrElse { error("Ядро libmihomo не подключено в этой сборке") }

    private fun loadNativeCore() {
        val cls = clashClass()
        if (isCoreLoaded()) return
        val dir = appContext.applicationInfo?.nativeLibraryDir
            ?: error("Каталог нативных библиотек приложения недоступен")
        cls.getMethod("load", String::class.java).invoke(null, dir)
    }

    private fun findMethod(name: String, paramCount: Int): Method? = runCatching {
        clashClass().methods.firstOrNull { it.name == name && it.parameterTypes.size == paramCount }
    }.getOrNull()

    private suspend fun invokeAction(method: String, data: Any? = null, timeoutMs: Long = ACTION_TIMEOUT_MS): Any? =
        withTimeout(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                val action = JSONObject().put("id", UUID.randomUUID().toString()).put("method", method)
                if (data != null) action.put("data", data)
                val target = findMethod("invokeAction", 2)
                val callbackClass = target?.parameterTypes?.get(1)
                if (target == null || callbackClass == null) {
                    continuation.resumeWith(Result.failure(IllegalStateException("API действий libmihomo недоступно")))
                    return@suspendCancellableCoroutine
                }
                val callback = callbackProxy(callbackClass) { raw ->
                    if (!continuation.isActive) return@callbackProxy
                    val parsed = runCatching { MiniJson.obj(MiniJson.parse(raw.orEmpty())) }.getOrNull()
                    if (parsed == null) {
                        continuation.resumeWith(Result.failure(IllegalStateException("Некорректный ответ ядра mihomo")))
                        return@callbackProxy
                    }
                    val code = MiniJson.number(parsed["code"])?.toInt() ?: -1
                    val value = parsed["data"]
                    if (code != 0) {
                        continuation.resumeWith(Result.failure(IllegalStateException(value?.toString() ?: "Ошибка ядра mihomo")))
                    } else {
                        continuation.resume(value)
                    }
                }
                continuation.invokeOnCancellation { /* late native callbacks are ignored via isActive */ }
                try {
                    target.invoke(null, action.toString(), callback)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                }
            }
        }

    private suspend fun quickSetup(initJson: String, setupJson: String): String =
        withTimeout(ACTION_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val target = findMethod("quickSetup", 3)
                val callbackClass = target?.parameterTypes?.get(2)
                if (target == null || callbackClass == null) {
                    continuation.resume("API quickSetup libmihomo недоступно")
                    return@suspendCancellableCoroutine
                }
                val callback = callbackProxy(callbackClass) { raw ->
                    if (continuation.isActive) continuation.resume(raw.orEmpty())
                }
                continuation.invokeOnCancellation { /* late native callbacks are ignored via isActive */ }
                try {
                    target.invoke(null, initJson, setupJson, callback)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resume(error.message ?: error::class.simpleName.orEmpty())
                }
            }
        }

    private fun callbackProxy(callbackClass: Class<*>, onResult: (String?) -> Unit): Any {
        val handler = InvocationHandler { proxy, method, args ->
            if (method.declaringClass == Any::class.java) {
                return@InvocationHandler when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "MihomoCoreCallback@${Integer.toHexString(System.identityHashCode(proxy))}"
                    else -> null
                }
            }
            if (method.name == "invoke" || method.name == "accept" || method.name == "onResult" ||
                (method.parameterCount == 1 && method.parameterTypes[0] == String::class.java)
            ) {
                val raw = args?.firstOrNull() as? String
                onResult(raw)
            }
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Double::class.javaPrimitiveType -> 0.0
                Float::class.javaPrimitiveType -> 0f
                Void.TYPE, Unit::class.java -> null
                else -> null
            }
        }
        return JavaProxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass), handler)
    }

    private fun writeFileAtomically(target: File, content: String) {
        val dir = target.parentFile ?: error("Каталог профиля недоступен")
        if (!dir.exists()) dir.mkdirs()
        val temp = File.createTempFile("${target.name}-", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!temp.renameTo(target)) {
                // Rename failed (unexpected on app-private storage); overwrite in place without deleting first.
                FileOutputStream(target).use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                    runCatching { out.fd.sync() }
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun readSelection(): String? {
        val prefs = appContext.getSharedPreferences("mihomo-selection", Context.MODE_PRIVATE)
        prefs.getString(MIHOMO_DEFAULT_GROUP, null)?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { selectionFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun writeSelection(name: String) {
        appContext.getSharedPreferences("mihomo-selection", Context.MODE_PRIVATE)
            .edit().putString(MIHOMO_DEFAULT_GROUP, name).apply()
    }

    private fun loadCredentials(): Credentials {
        val prefs = appContext.getSharedPreferences("mihomo-loopback", Context.MODE_PRIVATE)
        val rawUser = prefs.getString("username", null)
        val rawPass = prefs.getString("password", null)
        val user = decodeStored(rawUser)
        val pass = decodeStored(rawPass)
        // Do not silently rotate credentials if the keystore is unavailable.
        check(rawUser?.let(AndroidProxySecretCrypto::isEncrypted) != true || user != null) {
            "Unable to decrypt Mihomo loopback credentials"
        }
        check(rawPass?.let(AndroidProxySecretCrypto::isEncrypted) != true || pass != null) {
            "Unable to decrypt Mihomo loopback credentials"
        }
        fun save(creds: Credentials) {
            persistEncryptedLoopbackCredentials(
                creds.user, creds.pass,
                AndroidProxySecretCrypto::encrypt, AndroidProxySecretCrypto::isEncrypted,
            ) { encryptedUser, encryptedPass ->
                prefs.edit().putString("username", encryptedUser).putString("password", encryptedPass).commit()
            }
        }
        validateCredentials(user, pass)?.let { creds ->
            if (rawUser?.let(AndroidProxySecretCrypto::isEncrypted) != true ||
                rawPass?.let(AndroidProxySecretCrypto::isEncrypted) != true) {
                save(creds)
            }
            return creds
        }
        val created = Credentials(randomToken(), randomToken())
        save(created)
        return created
    }

    private fun decodeStored(value: String?): String? {
        if (value == null) return null
        return if (AndroidProxySecretCrypto.isEncrypted(value)) AndroidProxySecretCrypto.decrypt(value) else value
    }

    private fun validateCredentials(user: String?, pass: String?): Credentials? {
        if (user.isNullOrEmpty() || pass.isNullOrEmpty()) return null
        if ('\u0000' in user || '\u0000' in pass) return null
        if (user.any { it.isISOControl() } || pass.any { it.isISOControl() }) return null
        if (':' in user) return null
        if (user.encodeToByteArray().size !in 1..255 || pass.encodeToByteArray().size !in 1..255) return null
        return Credentials(user, pass)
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
