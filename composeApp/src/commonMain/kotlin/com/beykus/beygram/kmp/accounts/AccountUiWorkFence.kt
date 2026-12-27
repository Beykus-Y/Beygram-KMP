package com.beykus.beygram.kmp.accounts

import androidx.compose.runtime.*

/** Supplemental host UI fence for already selected local media. The native
 * serial lease and text-draft authority remain the final dispatch fence.
 * Registered/read only on the composition dispatcher; no storage or RPC. */
internal class AccountUiWorkFence {
    private val checks = mutableMapOf<Any, () -> Boolean>()
    fun register(key: Any, blocked: () -> Boolean) { checks[key] = blocked }
    fun unregister(key: Any) { checks.remove(key) }
    fun blocked(): Boolean = checks.values.any { it() }
}
internal val LocalAccountUiWorkFence = staticCompositionLocalOf<AccountUiWorkFence?> { null }

@Composable
internal fun GuardSerialAccountWork(key: Any, blocked: () -> Boolean) {
    val fence = LocalAccountUiWorkFence.current ?: return
    val current by rememberUpdatedState(blocked)
    DisposableEffect(fence,key) {
        fence.register(key) { current() }
        onDispose { fence.unregister(key) }
    }
}
