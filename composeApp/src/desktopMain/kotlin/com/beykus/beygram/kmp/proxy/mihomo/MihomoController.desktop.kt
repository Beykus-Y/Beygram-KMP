package com.beykus.beygram.kmp.proxy.mihomo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

private const val CONTROL_PORT = 17892
private const val MAX_LOG_LINES = 160

private object DesktopMihomoRuntime {
    val shared: DesktopMihomoCore by lazy { DesktopMihomoCore() }
}

private class DesktopMihomoCore : MihomoCoreController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val home: Path = run {
        val override = System.getenv("BEYGRAM_MIHOMO_HOME")?.takeIf { it.isNotBlank() }
        val dir = if (override != null) Path.of(override)
        else Path.of(System.getProperty("user.home"), ".beygram-kmp", "mihomo")
        Files.createDirectories(dir)
        dir
    }
    private val profileFile = home.resolve("config.yaml")
    private val runtimeFile = home.resolve("runtime-config.yaml")
    private val selectionFile = home.resolve("selected-node.txt")
    private val credentialsFile = home.resolve("loopback.credentials")
    private val secrets = runCatching { loadCredentials() }.getOrElse { Credentials("", "") }
    private val controllerSecret: String by lazy {
        val file = home.resolve("controller.secret")
        runCatching { Files.readString(file).trim() }.getOrNull()?.takeIf { it.isNotBlank() } ?: run {
            val value = UUID.randomUUID().toString().replace("-", "")
            runCatching { Files.writeString(file, value) }
            value
        }
    }
    private val normalizer = MihomoProfileNormalizer(
        LocalSocksEndpoint("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, secrets.user, secrets.pass),
    )

    override val endpoint = LocalSocksEndpoint("127.0.0.1", MIHOMO_DEFAULT_SOCKS_PORT, secrets.user, secrets.pass)
    private val _state = MutableStateFlow(MihomoRuntimeState(socksPort = endpoint.port))
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selectedNode = MutableStateFlow<String?>(null)
    override val selectedNode: StateFlow<String?> = _selectedNode.asStateFlow()
    private var process: Process? = null

    init {
        _selectedNode.value = runCatching { Files.readString(selectionFile).trim() }.getOrNull()?.takeIf { it.isNotBlank() }
        runCatching { if (Files.isRegularFile(profileFile)) Files.readString(profileFile).takeIf { it.isNotBlank() } else null }
            .getOrNull()?.let { yaml ->
                _nodes.value = parseProfileNodes(yaml, _selectedNode.value)
            }
    }

    override suspend fun loadProfile(): String? = withContext(Dispatchers.IO) {
        if (!Files.isRegularFile(profileFile)) null else Files.readString(profileFile).takeIf { it.isNotBlank() }
    }

    override suspend fun saveProfile(yaml: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizer.normalize(yaml).yaml
            val temp = home.resolve("config-${System.nanoTime()}.tmp")
            Files.writeString(temp, normalized)
            Files.move(temp, profileFile, StandardCopyOption.REPLACE_EXISTING)
            val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
            _selectedNode.value = selected
            _nodes.value = parseProfileNodes(normalized, selected)
            _logs.value = (_logs.value + "Profile saved").takeLast(MAX_LOG_LINES)
            Unit
        }
    }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        if (process?.isAlive == true) {
            _state.value = MihomoRuntimeState(MihomoStatus.Running, null, endpoint.port)
            return@withContext Result.success(Unit)
        }
        _state.value = MihomoRuntimeState(MihomoStatus.Starting, null, endpoint.port)
        try {
            val profile = loadProfile() ?: error("Load a mihomo profile first")
            val runtimeConfig = withDesktopController(profile, CONTROL_PORT, controllerSecret)
            Files.writeString(runtimeFile, runtimeConfig)
            val binary = findBinary() ?: error("mihomo executable not found. Put mihomo next to the app or set BEYGRAM_MIHOMO_BIN.")
            val builder = ProcessBuilder(binary, "-d", home.toString(), "-f", runtimeFile.toString())
            builder.redirectErrorStream(true)
            val started = builder.start()
            process = started
            scope.launch {
                runCatching {
                    started.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> appendLog(line) }
                    }
                }
                if (process === started && _state.value.status == MihomoStatus.Running) {
                    _state.value = MihomoRuntimeState(MihomoStatus.Failed, "mihomo process exited", endpoint.port)
                }
            }
            awaitReady(started)
            refreshNodesUnlocked()
            val chosen = _selectedNode.value
            if (chosen != null && _nodes.value.any { it.name == chosen }) {
                runCatching { selectNodeHttp(chosen) }
            }
            _state.value = MihomoRuntimeState(MihomoStatus.Running, null, endpoint.port)
            appendLog("Mihomo started on 127.0.0.1:${endpoint.port}")
            Result.success(Unit)
        } catch (error: Throwable) {
            runCatching { process?.destroyForcibly() }
            process = null
            val message = error.message ?: error::class.simpleName ?: "mihomo failed to start"
            _state.value = MihomoRuntimeState(MihomoStatus.Failed, message, endpoint.port)
            appendLog("Start failed: $message")
            Result.failure(error)
        }
    }

    override suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopping, null, endpoint.port)
        val running = process
        process = null
        if (running != null) {
            running.destroy()
            if (!running.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) running.destroyForcibly()
        }
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, endpoint.port)
        appendLog("Mihomo stopped")
        Result.success(Unit)
    }

    override suspend fun selectNode(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (_state.value.status == MihomoStatus.Running) selectNodeHttp(name)
            _selectedNode.value = name
            _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
            runCatching { Files.writeString(selectionFile, name) }
            Unit
        }
    }

    override suspend fun pingNode(name: String): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            if (_state.value.status != MihomoStatus.Running) error("Mihomo is not running")
            val encoded = URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20")
            val url = "http://127.0.0.1:$CONTROL_PORT/proxies/$encoded/delay?url=" +
                URLEncoder.encode(MIHOMO_HEALTH_CHECK_URL, StandardCharsets.UTF_8.name()) + "&timeout=5000"
            val body = httpGet(url)
            val root = MiniJson.obj(MiniJson.parse(body)) ?: error("Bad response")
            val delay = MiniJson.number(root["delay"])?.toLong() ?: error("No delay in response")
            if (delay < 0) error("Unreachable")
            _nodes.value = _nodes.value.map { if (it.name == name) it.copy(delayMillis = delay) else it }
            delay
        }
    }

    override fun close() = Unit

    private fun appendLog(line: String) {
        val clean = line.filterNot { it.isISOControl() }.take(240)
        if (clean.isBlank()) return
        _logs.value = (_logs.value + clean).takeLast(MAX_LOG_LINES)
    }

    private fun awaitReady(proc: Process) {
        val deadline = System.nanoTime() + 6_000_000_000L
        var lastProblem: String? = null
        while (System.nanoTime() < deadline) {
            if (!proc.isAlive) {
                error("mihomo exited during start${lastProblem?.let { ": $it" } ?: ""}")
            }
            try {
                val probe = LoopbackSocksProbe.check("127.0.0.1", endpoint.port, endpoint.username, endpoint.password)
                if (probe == LoopbackSocksProbe.Result.OWN_LISTENER) return
                lastProblem = "port ${endpoint.port} is held by another process"
                throw IllegalStateException(lastProblem)
            } catch (e: IllegalStateException) {
                throw e
            } catch (_: Exception) {
                lastProblem = null
                Thread.sleep(120)
            }
        }
        error("mihomo did not open 127.0.0.1:${endpoint.port} in time")
    }

    private fun refreshNodesUnlocked() {
        val body = httpGet("http://127.0.0.1:$CONTROL_PORT/proxies")
        val parsed = parseMihomoProxiesJson(body)
        if (parsed.isNotEmpty()) {
            _nodes.value = parsed
            parsed.firstOrNull { it.selected }?.let { _selectedNode.value = it.name }
        }
    }

    private fun selectNodeHttp(name: String) {
        val group = URLEncoder.encode(MIHOMO_DEFAULT_GROUP, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val payload = "{\"name\":\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
        val connection = (URL("http://127.0.0.1:$CONTROL_PORT/proxies/$group").openConnection() as HttpURLConnection)
        connection.requestMethod = "PUT"
        connection.connectTimeout = 3_000
        connection.readTimeout = 5_000
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $controllerSecret")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        connection.disconnect()
        if (code !in 200..299) error("mihomo rejected node selection ($code)")
    }

    private fun httpGet(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        connection.requestMethod = "GET"
        connection.connectTimeout = 3_000
        connection.readTimeout = 7_000
        connection.setRequestProperty("Authorization", "Bearer $controllerSecret")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("mihomo controller returned $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun findBinary(): String? {
        val exe = if (System.getProperty("os.name").lowercase().contains("win")) "mihomo.exe" else "mihomo"
        System.getenv("BEYGRAM_MIHOMO_BIN")?.takeIf { it.isNotBlank() }?.let { env ->
            if (File(env).isFile) return env
        }
        val candidates = listOf(
            home.resolve(exe),
            home.resolve("bin").resolve(exe),
            Path.of(System.getProperty("user.dir")).resolve(exe),
        )
        candidates.firstOrNull { Files.isRegularFile(it) }?.let { return it.toString() }
        return null
    }

    private fun loadCredentials(): Credentials {
        if (Files.isRegularFile(credentialsFile)) {
            val parts = Files.readString(credentialsFile).trim().split('\n')
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                return Credentials(parts[0].trim(), parts[1].trim())
            }
        }
        fun token(): String = UUID.randomUUID().toString().replace("-", "")
        val created = Credentials(token(), token())
        runCatching { Files.writeString(credentialsFile, "${created.user}\n${created.pass}\n") }
        return created
    }

    private data class Credentials(val user: String, val pass: String)
}

actual class MihomoController actual constructor() : MihomoCoreController {
    private val impl: MihomoCoreController get() = DesktopMihomoRuntime.shared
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
actual fun rememberMihomoController(): MihomoController = remember { MihomoController() }
