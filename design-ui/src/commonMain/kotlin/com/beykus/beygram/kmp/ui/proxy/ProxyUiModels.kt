package com.beykus.beygram.kmp.ui.proxy

import androidx.compose.runtime.Immutable

enum class UiProxyKind(val label: String) {
    Mtproto("MTProto"),
    Socks5("SOCKS5"),
    Http("HTTP"),
}

enum class UiProxyMode(val label: String) {
    Tdlib("Прокси TDLib"),
    Mihomo("Ядро Mihomo"),
}

enum class UiMihomoRunState(val label: String) {
    Stopped("Остановлен"),
    Starting("Запуск…"),
    Running("Работает"),
    Stopping("Остановка…"),
    Failed("Ошибка"),
}

@Immutable
data class UiProxyDraft(
    val kind: UiProxyKind = UiProxyKind.Mtproto,
    val server: String = "",
    val port: String = "443",
    val username: String = "",
    val password: String = "",
    val secret: String = "",
    val httpOnly: Boolean = false,
)

@Immutable
data class UiProxyServer(
    val id: Int,
    val kind: UiProxyKind,
    val server: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val secret: String = "",
    val httpOnly: Boolean = false,
    val enabled: Boolean = false,
    val latencyMs: Long? = null,
    val pinging: Boolean = false,
)

@Immutable
data class UiMihomoNode(
    val name: String,
    val type: String = "",
    val selected: Boolean = false,
    val delayMs: Long? = null,
    val pinging: Boolean = false,
)

@Immutable
data class UiMihomoCoreState(
    val runState: UiMihomoRunState = UiMihomoRunState.Stopped,
    val message: String? = null,
    val profileLoaded: Boolean = false,
    val nodes: List<UiMihomoNode> = emptyList(),
    val selectedNode: String? = null,
    val logs: List<String> = emptyList(),
    val socksEndpoint: String = "127.0.0.1:17891",
    val busy: Boolean = false,
)

@Immutable
data class UiProxyState(
    val useProxy: Boolean = false,
    val mode: UiProxyMode = UiProxyMode.Tdlib,
    val servers: List<UiProxyServer> = emptyList(),
    val mihomo: UiMihomoCoreState = UiMihomoCoreState(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    /** Incremented when a profile import succeeds; lets the UI clear the input only after success. */
    val importedProfileVersion: Long = 0L,
    /** Incremented when a saveProxy attempt finishes (successfully or not); drives editor-dialog dismissal. */
    val proxySaveVersion: Long = 0L,
)

data class UiProxyActions(
    val onToggleProxy: (Boolean) -> Unit = {},
    val onSelectMode: (UiProxyMode) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onParseLink: (String) -> UiProxyDraft? = { null },
    val onSaveProxy: (UiProxyDraft, Int?) -> Unit = { _, _ -> },
    val onDeleteProxy: (Int) -> Unit = {},
    val onEnableProxy: (Int) -> Unit = {},
    val onPingProxy: (Int) -> Unit = {},
    val onImportMihomo: (String) -> Unit = {},
    val onStartMihomo: () -> Unit = {},
    val onStopMihomo: () -> Unit = {},
    val onSelectMihomoNode: (String) -> Unit = {},
    val onPingMihomoNode: (String) -> Unit = {},
    val onDismissMessage: () -> Unit = {},
)
