package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.proxy.DesktopProxySettingsStore
import com.beykus.beygram.kmp.proxy.mihomo.DesktopMihomoCore
import com.beykus.beygram.kmp.proxy.mihomo.MihomoStatus
import com.beykus.beygram.kmp.proxy.mihomo.MiniYaml
import com.beykus.beygram.kmp.proxy.mihomo.cleanupRuntimeSecrets
import com.beykus.beygram.kmp.proxy.mihomo.findDesktopMihomoBinary
import com.beykus.beygram.kmp.proxy.mihomo.selectFreeLoopbackPort
import com.beykus.beygram.kmp.proxy.mihomo.validateDesktopCredentials
import com.beykus.beygram.kmp.proxy.mihomo.withDesktopController
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxyDesktopMihomoTest {
    private val validProfile = """
        proxies:
          - name: Node A
            type: socks5
            server: 9.9.9.9
            port: 1080
    """.trimIndent()

    @Test
    fun freePortSelectionSkipsOccupiedPort() {
        ServerSocket().use { occupied ->
            occupied.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1)
            val occupiedPort = occupied.localPort
            val chosen = selectFreeLoopbackPort(preferredPort = occupiedPort)
            assertNotEquals(occupiedPort, chosen)
            assertTrue(chosen in 1..65_535)
            ServerSocket().use { check ->
                check.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), chosen), 1)
                assertEquals(chosen, check.localPort)
            }
        }
    }

    @Test
    fun credentialsValidationFailsClosed() {
        assertNull(validateDesktopCredentials(null, null))
        assertNull(validateDesktopCredentials("", ""))
        assertNull(validateDesktopCredentials("   ", "pass"))
        assertNull(validateDesktopCredentials("user", " "))
        assertNull(validateDesktopCredentials("bad:user", "pass"))
        assertNull(validateDesktopCredentials("user\n", "pass"))
        assertNull(validateDesktopCredentials("user", "pass\u0000"))
        assertNull(validateDesktopCredentials("u".repeat(256), "pass"))
        val valid = validateDesktopCredentials("user", "pass")
        assertNotNull(valid)
        assertEquals("user", valid.user)
        assertEquals("pass", valid.pass)
    }

    @Test
    fun desktopCoreWithoutBinaryFailsDeterministicallyAndCleansSecrets() {
        val home = Files.createTempDirectory("beygram-mihomo-core")
        val core = DesktopMihomoCore(home = home, binaryLookup = { null })
        try {
            assertTrue(core.endpoint.username.isNotBlank())
            assertTrue(core.endpoint.password.isNotBlank())
            val saved = runBlocking { core.saveProfile(validProfile) }
            assertTrue(saved.isSuccess, "saveProfile failed: ${saved.exceptionOrNull()}")
            val stored = Files.readString(home.resolve("config.yaml"))
            val parsed = MiniYaml.parse(stored) as Map<*, *>
            val auth = parsed["authentication"] as List<*>
            assertEquals(1, auth.size)
            assertTrue((auth.single() as String).contains(":"))
            assertEquals(false, parsed["allow-lan"])
            assertEquals("127.0.0.1", parsed["bind-address"])

            val started = runBlocking { core.start() }
            assertTrue(started.isFailure)
            assertEquals(MihomoStatus.Failed, core.state.value.status)
            assertNotNull(core.state.value.message)
            assertFalse(Files.exists(home.resolve("runtime-config.yaml")), "runtime config must not be left behind")

            assertTrue(runBlocking { core.stop() }.isSuccess)
            assertTrue(runBlocking { core.stop() }.isSuccess)
            assertEquals(MihomoStatus.Stopped, core.state.value.status)
        } finally {
            core.shutdown()
        }

        // Legacy/runtime secrets are removed on shutdown; repeated shutdown is idempotent.
        val runtime = home.resolve("runtime-config.yaml")
        val credentials = home.resolve("loopback.credentials")
        val controllerSecret = home.resolve("controller.secret")
        Files.writeString(runtime, "secret")
        Files.writeString(credentials, "user\npass\n")
        Files.writeString(controllerSecret, "secret")
        core.shutdown()
        core.shutdown()
        assertFalse(Files.exists(runtime))
        assertFalse(Files.exists(credentials))
        assertFalse(Files.exists(controllerSecret))
        assertTrue(runBlocking { core.start() }.isFailure, "closed core must stay closed")
        home.toFile().deleteRecursively()
    }

    @Test
    fun cleanupRuntimeSecretsOnlyRemovesRuntimeFiles() {
        val dir = Files.createTempDirectory("beygram-mihomo-cleanup")
        try {
            val runtime = dir.resolve("runtime-config.yaml")
            val credentials = dir.resolve("loopback.credentials")
            val controllerSecret = dir.resolve("controller.secret")
            val profile = dir.resolve("config.yaml")
            Files.writeString(runtime, "runtime")
            Files.writeString(credentials, "creds")
            Files.writeString(controllerSecret, "secret")
            Files.writeString(profile, "profile")
            cleanupRuntimeSecrets(dir)
            assertFalse(Files.exists(runtime))
            assertFalse(Files.exists(credentials))
            assertFalse(Files.exists(controllerSecret))
            assertTrue(Files.exists(profile), "profile must be preserved")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun withDesktopControllerRejectsNonMappingYaml() {
        assertFailsWith<IllegalStateException> {
            withDesktopController("- a\n- b\n", 1234, "secret")
        }
        val result = withDesktopController(MiniYaml.dump(mapOf("proxies" to emptyList<Any?>())), 19999, "s3cret")
        val parsed = MiniYaml.parse(result) as Map<*, *>
        assertEquals("127.0.0.1:19999", parsed["external-controller"])
        assertEquals("s3cret", parsed["secret"])
    }

    @Test
    fun desktopSettingsStorePersistsAtomicallyWithoutFixedTempFile() {
        val dir = Files.createTempDirectory("beygram-proxy-store")
        try {
            val path = dir.resolve("proxy-settings.properties")
            val store = DesktopProxySettingsStore(path)
            store.write("use_proxy", "true")
            store.write("active_mode", "mihomo")
            assertEquals("true", store.read("use_proxy"))
            val reloaded = DesktopProxySettingsStore(path)
            assertEquals("mihomo", reloaded.read("active_mode"))
            reloaded.remove("active_mode")
            assertNull(DesktopProxySettingsStore(path).read("active_mode"))
            assertFalse(Files.exists(dir.resolve(".proxy-settings.tmp")))
            Files.list(dir).use { entries ->
                assertTrue(entries.noneMatch { it.fileName.toString().endsWith(".tmp") })
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun binaryLookupRequiresAnExistingExecutableOverride() {
        val dir = Files.createTempDirectory("beygram-mihomo-bin")
        try {
            assertNull(
                findDesktopMihomoBinary(
                    home = dir,
                    osName = "Linux",
                    env = mapOf("BEYGRAM_MIHOMO_BIN" to dir.resolve("missing").toString()),
                    workingDir = dir,
                ),
            )
            assertNull(findDesktopMihomoBinary(home = dir, osName = "Linux", env = emptyMap(), workingDir = dir))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
