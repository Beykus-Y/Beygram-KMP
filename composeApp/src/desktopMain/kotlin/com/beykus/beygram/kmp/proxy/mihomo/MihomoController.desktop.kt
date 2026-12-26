package com.beykus.beygram.kmp.proxy.mihomo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.proxy.deleteQuietly
import com.beykus.beygram.kmp.proxy.desktopProxyDataDir
import com.beykus.beygram.kmp.proxy.writeTextFileAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val MAX_LOG_LINES = 160
private const val MAX_RESPONSE_BYTES = 1_048_576
private const val START_TIMEOUT_NANOS = 6_000_000_000L
private const val PROCESS_STOP_TIMEOUT_MS = 3_000L

internal data class DesktopLoopbackCredentials(val user: String, val pass: String)

/** Returns null for blank or malformed credentials so callers can fail closed. */
internal fun validateDesktopCredentials(user: String?, pass: String?): DesktopLoopbackCredentials? {
    val cleanUser = user.orEmpty()
    val cleanPass = pass.orEmpty()
    if (cleanUser.isBlank() || cleanPass.isBlank()) return null
    if (cleanUser.any { it.isISOControl() } || cleanPass.any { it.isISOControl() }) return null
    if (':' in cleanUser) return null
    if (cleanUser.encodeToByteArray().size !in 1..255 || cleanPass.encodeToByteArray().size !in 1..255) return null
    return DesktopLoopbackCredentials(cleanUser, cleanPass)
}

private fun newDesktopCredentials(): DesktopLoopbackCredentials {
    fun token(): String = UUID.randomUUID().toString().replace("-", "")
    return validateDesktopCredentials(token() + token(), token() + token())
        ?: error("Не удалось сгенерировать учётные данные локального SOCKS-прокси")
}

internal fun defaultMihomoHome(): Path {
    val override = System.getenv("BEYGRAM_MIHOMO_HOME")?.takeIf { it.isNotBlank() }
    return if (override != null) Path.of(override) else desktopProxyDataDir().resolve("mihomo")
}

/** Picks a free loopback port; [preferredPort] is used when it is free and not excluded. */
internal fun selectFreeLoopbackPort(preferredPort: Int? = null, exclude: Set<Int> = emptySet()): Int {
    fun tryBind(port: Int): Int? = runCatching {
        ServerSocket().use { socket ->
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1)
            socket.localPort
        }
    }.getOrNull()

    if (preferredPort != null && preferredPort in 1..65_535 && preferredPort !in exclude) {
        val bound = tryBind(preferredPort)
        if (bound != null && bound !in exclude) return bound
    }
    repeat(16) {
        val port = tryBind(0) ?: error("Не удалось подобрать свободный loopback-порт")
        if (port !in exclude) return port
    }
    error("Не удалось подобрать свободный loopback-порт")
}

internal fun findDesktopMihomoBinary(
    home: Path,
    osName: String = System.getProperty("os.name") ?: "",
    env: Map<String, String> = System.getenv(),
    workingDir: Path = Path.of(System.getProperty("user.dir") ?: "."),
): String? {
    val exe = if (osName.lowercase().contains("win")) "mihomo.exe" else "mihomo"
    val override = env["BEYGRAM_MIHOMO_BIN"]?.takeIf { it.isNotBlank() }
    if (override != null) {
        val file = File(override)
        return file.takeIf { it.isFile && it.canExecute() }?.absolutePath
    }
    val candidates = listOf(home.resolve(exe), home.resolve("bin").resolve(exe), workingDir.resolve(exe))
    return candidates.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }?.toAbsolutePath()?.toString()
}

internal fun cleanupRuntimeSecrets(home: Path) {
    deleteQuietly(home.resolve("runtime-config.yaml"))
    // Legacy plaintext secrets from older builds are no longer created or trusted.
    deleteQuietly(home.resolve("loopback.credentials"))
    deleteQuietly(home.resolve("controller.secret"))
}

/**
 * Process-wide owner of the desktop mihomo runtime. [shutdown] is blocking, idempotent and safe to
 * call from a JVM shutdown hook or the application's finally block.
 */
object DesktopMihomoRuntime {
    @Volatile
    private var instance: DesktopMihomoCore? = null

    internal val shared: DesktopMihomoCore
        get() = instance ?: synchronized(this) {
            instance ?: DesktopMihomoCore().also { instance = it }
        }

    /** Stops mihomo, closes streams and coroutine scope and removes runtime secrets. */
    fun shutdown() {
        val core = instance
        if (core != null) {
            core.shutdown()
        } else {
            runCatching { cleanupRuntimeSecrets(defaultMihomoHome()) }
        }
    }
}

internal class DesktopMihomoCore(
    private val home: Path = defaultMihomoHome(),
    private val binaryLookup: () -> String? = { findDesktopMihomoBinary(home) },
) : MihomoCoreController {
    private val scopeLock = Any()
    @Volatile
    private var scope: CoroutineScope? = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val profileFile = home.resolve("config.yaml")
    private val runtimeFile = home.resolve("runtime-config.yaml")
    private val selectionFile = home.resolve("selected-node.txt")
    private val legacyCredentialsFile = home.resolve("loopback.credentials")
    private val legacyControllerSecretFile = home.resolve("controller.secret")

    private val provisionalCredentials = newDesktopCredentials()
    @Volatile
    private var activeEndpoint = LocalSocksEndpoint(
        "127.0.0.1",
        MIHOMO_DEFAULT_SOCKS_PORT,
        provisionalCredentials.user,
        provisionalCredentials.pass,
    )
    override val endpoint: LocalSocksEndpoint get() = activeEndpoint

    private val _state = MutableStateFlow(MihomoRuntimeState(socksPort = activeEndpoint.port))
    override val state: StateFlow<MihomoRuntimeState> = _state.asStateFlow()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val _nodes = MutableStateFlow<List<MihomoNode>>(emptyList())
    override val nodes: StateFlow<List<MihomoNode>> = _nodes.asStateFlow()
    private val _selectedNode = MutableStateFlow<String?>(null)
    override val selectedNode: StateFlow<String?> = _selectedNode.asStateFlow()

    @Volatile
    private var session: Session? = null

    @Volatile
    private var closed = false

    private val shutdownHook = Thread({ DesktopMihomoRuntime.shutdown() }, "beygram-mihomo-shutdown")

    private data class Session(
        val process: Process,
        val endpoint: LocalSocksEndpoint,
        val controlPort: Int,
        val controllerSecret: String,
    )

    init {
        Files.createDirectories(home)
        _selectedNode.value = runCatching { Files.readString(selectionFile).trim() }.getOrNull()?.takeIf { it.isNotBlank() }
        runCatching {
            if (Files.isRegularFile(profileFile, LinkOption.NOFOLLOW_LINKS)) {
                Files.readString(profileFile).takeIf { it.isNotBlank() }
            } else {
                null
            }
        }.getOrNull()?.let { yaml ->
            _nodes.value = parseProfileNodes(yaml, _selectedNode.value)
        }
        deleteQuietly(runtimeFile)
        deleteQuietly(legacyCredentialsFile)
        deleteQuietly(legacyControllerSecretFile)
        runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }
    }

    override suspend fun loadProfile(): String? = withContext(Dispatchers.IO) { readProfileFile() }

    override suspend fun saveProfile(yaml: String): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val normalized = MihomoProfileNormalizer(activeEndpoint).normalize(yaml).yaml
                writeTextFileAtomically(profileFile, normalized, restrictToOwner = true)
                val selected = _selectedNode.value?.takeIf { name -> parseProfileNodes(normalized, name).any { it.name == name } }
                _selectedNode.value = selected
                _nodes.value = parseProfileNodes(normalized, selected)
                appendLog("Профиль сохранён")
                Unit
            }
        }
    }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock { startLocked() }
    }

    private suspend fun startLocked(): Result<Unit> {
        if (closed) return Result.failure(IllegalStateException("Ядро mihomo уже остановлено"))
        val running = session
        if (running != null && running.process.isAlive) {
            _state.value = MihomoRuntimeState(MihomoStatus.Running, null, running.endpoint.port)
            return Result.success(Unit)
        }
        if (running != null) {
            session = null
            stopProcess(running.process)
            deleteQuietly(runtimeFile)
        }
        _state.value = MihomoRuntimeState(MihomoStatus.Starting, null, activeEndpoint.port)
        var startedProcess: Process? = null
        var startedSession: Session? = null
        return try {
            val profile = readProfileFile() ?: error("Сначала загрузите профиль mihomo")
            val binary = binaryLookup()
                ?: error("Не найден исполняемый файл mihomo. Положите его рядом с приложением или задайте BEYGRAM_MIHOMO_BIN.")
            val socksPort = selectFreeLoopbackPort(preferredPort = MIHOMO_DEFAULT_SOCKS_PORT)
            val controlPort = selectFreeLoopbackPort(exclude = setOf(socksPort))
            val credentials = newDesktopCredentials()
            val controllerSecret = UUID.randomUUID().toString().replace("-", "") +
                UUID.randomUUID().toString().replace("-", "")
            val endpoint = LocalSocksEndpoint("127.0.0.1", socksPort, credentials.user, credentials.pass)
            // Re-normalize the stored profile for this launch's fresh loopback credentials and ports.
            val normalized = MihomoProfileNormalizer(endpoint).normalize(profile).yaml
            val runtimeConfig = withDesktopController(normalized, controlPort, controllerSecret)
            writeTextFileAtomically(runtimeFile, runtimeConfig, restrictToOwner = true)

            val builder = ProcessBuilder(binary, "-d", home.toString(), "-f", runtimeFile.toString())
            builder.directory(home.toFile())
            builder.redirectErrorStream(true)
            val process = builder.start()
            startedProcess = process
            val newSession = Session(process, endpoint, controlPort, controllerSecret)
            startedSession = newSession
            session = newSession
            activeEndpoint = endpoint
            _state.value = MihomoRuntimeState(MihomoStatus.Starting, null, endpoint.port)
            launchLogCollector(process)

            awaitReady(process, endpoint)
            if (!process.isAlive) error("Процесс mihomo завершился во время запуска")
            refreshNodesSession(newSession)
            val chosen = _selectedNode.value
            if (chosen != null && _nodes.value.any { it.name == chosen }) {
                runCatching { selectNodeHttp(chosen, newSession) }
            }
            if (!process.isAlive) error("Процесс mihomo завершился во время запуска")
            _state.value = MihomoRuntimeState(MihomoStatus.Running, null, endpoint.port)
            appendLog("Mihomo запущен на 127.0.0.1:${endpoint.port}")
            Result.success(Unit)
        } catch (error: Throwable) {
            val process = startedProcess
            if (process != null) stopProcess(process)
            if (session === startedSession) session = null
            deleteQuietly(runtimeFile)
            if (error is CancellationException) {
                _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, activeEndpoint.port)
                throw error
            }
            val message = sanitizeError(error, "Не удалось запустить mihomo")
            _state.value = MihomoRuntimeState(MihomoStatus.Failed, message, activeEndpoint.port)
            appendLog("Ошибка запуска: $message")
            Result.failure(error)
        }
    }

    override suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock { stopLocked() }
    }

    private fun stopLocked(): Result<Unit> {
        _state.value = MihomoRuntimeState(MihomoStatus.Stopping, null, activeEndpoint.port)
        val current = session
        session = null
        if (current != null) stopProcess(current.process)
        deleteQuietly(runtimeFile)
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, activeEndpoint.port)
        appendLog("Mihomo остановлен")
        return Result.success(Unit)
    }

    override suspend fun selectNode(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val current = session
                if (current != null && current.process.isAlive && _state.value.status == MihomoStatus.Running) {
                    selectNodeHttp(name, current)
                }
                _selectedNode.value = name
                _nodes.value = _nodes.value.map { it.copy(selected = it.name == name) }
                runCatching { writeTextFileAtomically(selectionFile, name) }
                Unit
            }
        }
    }

    override suspend fun pingNode(name: String): Result<Long> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val current = session
                if (current == null || !current.process.isAlive || _state.value.status != MihomoStatus.Running) {
                    error("Mihomo не запущен")
                }
                val encoded = URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20")
                val url = "http://127.0.0.1:${current.controlPort}/proxies/$encoded/delay?url=" +
                    URLEncoder.encode(MIHOMO_HEALTH_CHECK_URL, StandardCharsets.UTF_8.name()) + "&timeout=5000"
                val body = httpGet(url, current.controllerSecret)
                val root = MiniJson.obj(MiniJson.parse(body)) ?: error("Некорректный ответ mihomo")
                val delayMs = MiniJson.number(root["delay"])?.toLong() ?: error("В ответе нет задержки")
                if (delayMs < 0) error("Узел недоступен")
                _nodes.value = _nodes.value.map { if (it.name == name) it.copy(delayMillis = delayMs) else it }
                delayMs
            }
        }
    }

    override fun close() {
        shutdownInternal(removeHook = false)
    }

    /** Blocking, idempotent shutdown: stops the process, closes its streams, cancels the scope and deletes secrets. */
    internal fun shutdown() {
        shutdownInternal(removeHook = true)
    }

    private fun shutdownInternal(removeHook: Boolean) {
        if (closed) {
            deleteQuietly(runtimeFile)
            cleanupRuntimeSecrets(home)
            if (removeHook) runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
            return
        }
        closed = true
        runBlocking {
            mutex.withLock {
                val current = session
                session = null
                if (current != null) stopProcess(current.process)
                deleteQuietly(runtimeFile)
                cleanupRuntimeSecrets(home)
            }
        }
        val currentScope = synchronized(scopeLock) {
            val value = scope
            scope = null
            value
        }
        currentScope?.cancel()
        _state.value = MihomoRuntimeState(MihomoStatus.Stopped, null, activeEndpoint.port)
        if (removeHook) runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
    }

    private fun readProfileFile(): String? {
        if (Files.isSymbolicLink(profileFile)) return null
        if (!Files.isRegularFile(profileFile, LinkOption.NOFOLLOW_LINKS)) return null
        return runCatching { Files.readString(profileFile) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun launchLogCollector(process: Process) {
        val currentScope = synchronized(scopeLock) { scope } ?: return
        currentScope.launch {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> appendLog(line) }
                }
            }
            if (session?.process === process && _state.value.status == MihomoStatus.Running) {
                _state.value = MihomoRuntimeState(MihomoStatus.Failed, "Процесс mihomo завершился", activeEndpoint.port)
            }
        }
    }

    private fun stopProcess(process: Process) {
        runCatching { process.destroy() }
        val exited = runCatching { process.waitFor(PROCESS_STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(PROCESS_STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
        closeQuietly(process.inputStream)
        closeQuietly(process.outputStream)
        closeQuietly(process.errorStream)
    }

    private fun closeQuietly(stream: java.io.Closeable?) {
        runCatching { stream?.close() }
    }

    private fun appendLog(line: String) {
        var clean = line.filterNot { it.code < 0x20 || it.code == 0x7F }.take(240)
        if (clean.isBlank()) return
        val current = session
        if (current != null) {
            clean = clean.replace(current.controllerSecret, "***")
                .replace(current.endpoint.password, "***")
                .replace(current.endpoint.username, "***")
        }
        _logs.update { previous -> (previous + clean).takeLast(MAX_LOG_LINES) }
    }

    private suspend fun awaitReady(process: Process, endpoint: LocalSocksEndpoint) {
        val deadline = System.nanoTime() + START_TIMEOUT_NANOS
        var lastProblem: String? = null
        while (System.nanoTime() < deadline) {
            if (!process.isAlive) {
                error("Процесс mihomo завершился во время запуска${lastProblem?.let { ": $it" } ?: ""}")
            }
            try {
                val probe = LoopbackSocksProbe.check("127.0.0.1", endpoint.port, endpoint.username, endpoint.password)
                if (probe == LoopbackProbeResult.OWN_LISTENER) return
                lastProblem = "порт ${endpoint.port} занят другим процессом"
                error(lastProblem)
            } catch (e: IllegalStateException) {
                throw e
            } catch (_: Exception) {
                lastProblem = null
                delay(120)
            }
        }
        error("Mihomo не открыл 127.0.0.1:${endpoint.port} за отведённое время")
    }

    private fun refreshNodesSession(current: Session) {
        val body = httpGet("http://127.0.0.1:${current.controlPort}/proxies", current.controllerSecret)
        val parsed = parseMihomoProxiesJson(body)
        if (parsed.isNotEmpty()) {
            _nodes.value = parsed
            parsed.firstOrNull { it.selected }?.let { _selectedNode.value = it.name }
        }
    }

    private fun selectNodeHttp(name: String, current: Session) {
        val group = URLEncoder.encode(MIHOMO_DEFAULT_GROUP, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val payload = "{\"name\":${MiniJson.quote(name)}}"
        val connection = URL("http://127.0.0.1:${current.controlPort}/proxies/$group").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PUT"
            connection.connectTimeout = 3_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer ${current.controllerSecret}")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) error("mihomo отклонил выбор узла ($code)")
        } finally {
            connection.disconnect()
        }
    }

    private fun httpGet(url: String, secret: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 3_000
            connection.readTimeout = 7_000
            connection.setRequestProperty("Authorization", "Bearer $secret")
            val code = connection.responseCode
            if (code !in 200..299) error("Контроллер mihomo вернул $code")
            val bytes = connection.inputStream.use { readLimited(it, MAX_RESPONSE_BYTES) }
            return bytes.decodeToString()
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(stream: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) error("Ответ контроллера mihomo слишком большой")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun sanitizeError(error: Throwable, fallback: String): String {
        var message = error.message ?: error::class.simpleName ?: fallback
        message = message.filterNot { it.code < 0x20 || it.code == 0x7F }.take(240)
        val current = session
        if (current != null) {
            message = message.replace(current.controllerSecret, "***")
                .replace(current.endpoint.password, "***")
                .replace(current.endpoint.username, "***")
        }
        return message.ifBlank { fallback }
    }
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
