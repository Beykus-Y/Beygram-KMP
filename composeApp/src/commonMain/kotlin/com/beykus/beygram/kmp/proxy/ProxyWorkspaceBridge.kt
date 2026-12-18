package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.proxy.mihomo.rememberMihomoController
import com.beykus.beygram.kmp.ui.proxy.ProxyAuthButton
import com.beykus.beygram.kmp.ui.proxy.ProxyAuthDialog
import com.beykus.beygram.kmp.ui.proxy.ProxySettingsScreen

/** Creates a proxy workspace controller tied to the gateway, local settings and mihomo core. */
@Composable
fun rememberProxyWorkspaceController(gateway: TdGateway): ProxyWorkspaceController {
    val mihomo = rememberMihomoController()
    val store = rememberPlatformProxySettingsStore()
    val controller = remember(gateway, mihomo, store) {
        ProxyWorkspaceController(gateway.proxy(), mihomo, store)
    }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    return controller
}

/** Full proxy settings screen, used from SettingsHost. */
@Composable
fun ProxyWorkspaceHost(
    gateway: TdGateway,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = rememberProxyWorkspaceController(gateway)
    val state by controller.state.collectAsState()
    ProxySettingsScreen(
        state = state,
        actions = controller.uiActions,
        onBack = onBack,
        modifier = modifier,
    )
}

/** Compact shield button and dialog for the authorization screen. */
@Composable
fun ProxyAuthControl(gateway: TdGateway) {
    val controller = rememberProxyWorkspaceController(gateway)
    val state by controller.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    ProxyAuthButton(onClick = { open = true }, active = state.useProxy)
    ProxyAuthDialog(
        visible = open,
        state = state,
        actions = controller.uiActions,
        onDismiss = { open = false },
    )
}
