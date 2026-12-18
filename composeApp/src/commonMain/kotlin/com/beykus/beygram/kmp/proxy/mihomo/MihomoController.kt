package com.beykus.beygram.kmp.proxy.mihomo

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow

enum class MihomoStatus { Stopped, Starting, Running, Stopping, Failed }

data class MihomoRuntimeState(
    val status: MihomoStatus = MihomoStatus.Stopped,
    val message: String? = null,
    val socksPort: Int = MIHOMO_DEFAULT_SOCKS_PORT,
)

data class MihomoNode(
    val name: String,
    val type: String,
    val selected: Boolean = false,
    val delayMillis: Long? = null,
)

/** Platform-independent contract of the mihomo core controller. */
interface MihomoCoreController {
    val state: StateFlow<MihomoRuntimeState>
    val logs: StateFlow<List<String>>
    val nodes: StateFlow<List<MihomoNode>>
    val selectedNode: StateFlow<String?>
    val endpoint: LocalSocksEndpoint

    suspend fun loadProfile(): String?
    suspend fun saveProfile(yaml: String): Result<Unit>
    suspend fun start(): Result<Unit>
    suspend fun stop(): Result<Unit>
    suspend fun selectNode(name: String): Result<Unit>
    suspend fun pingNode(name: String): Result<Long>
    fun close()
}

/**
 * Cross-platform mihomo core controller.
 * Desktop runs a local mihomo process; Android uses the libmihomo JNI bridge ported from BeyGram;
 * iOS is a safe stub so the KMP build stays green.
 */
expect class MihomoController() : MihomoCoreController

@Composable
expect fun rememberMihomoController(): MihomoController
