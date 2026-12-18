package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.proxy.ProxySettingsScreen
import com.beykus.beygram.kmp.ui.proxy.UiMihomoCoreState
import com.beykus.beygram.kmp.ui.proxy.UiMihomoNode
import com.beykus.beygram.kmp.ui.proxy.UiMihomoRunState
import com.beykus.beygram.kmp.ui.proxy.UiProxyActions
import com.beykus.beygram.kmp.ui.proxy.UiProxyKind
import com.beykus.beygram.kmp.ui.proxy.UiProxyMode
import com.beykus.beygram.kmp.ui.proxy.UiProxyServer
import com.beykus.beygram.kmp.ui.proxy.UiProxyState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ProxySettingsUiTest {
    @Test
    fun proxySettingsShowsServersPingAndMihomoControls() = runDesktopComposeUiTest(620, 900) {
        var state by mutableStateOf(
            UiProxyState(
                useProxy = true,
                servers = listOf(
                    UiProxyServer(1, UiProxyKind.Mtproto, "1.2.3.4", 443, secret = "secret", enabled = true, latencyMs = 55L),
                ),
                mihomo = UiMihomoCoreState(
                    runState = UiMihomoRunState.Stopped,
                    profileLoaded = true,
                    nodes = listOf(UiMihomoNode("Node A", "socks5", selected = true, delayMs = 90L)),
                    selectedNode = "Node A",
                    socksEndpoint = "127.0.0.1:17891",
                ),
            )
        )
        var pinged = false
        var started = false
        var selectedNode: String? = null
        setContent {
            BeyGramTheme {
                ProxySettingsScreen(
                    state = state,
                    actions = UiProxyActions(
                        onToggleProxy = { state = state.copy(useProxy = it) },
                        onSelectMode = { mode -> state = state.copy(mode = mode) },
                        onPingProxy = { pinged = true },
                        onStartMihomo = { started = true },
                        onSelectMihomoNode = { selectedNode = it },
                    ),
                )
            }
        }

        onNodeWithText("Use proxy").assertIsDisplayed()
        onNodeWithText("1.2.3.4:443").assertIsDisplayed()
        onNodeWithText("55 ms").assertIsDisplayed()
        onNodeWithText("Ping").performClick()
        runOnIdle { assertTrue(pinged) }

        onNodeWithText("Mihomo Core").performClick()
        onNodeWithText("Node A").assertIsDisplayed()
        onNodeWithText("Start Mihomo").performClick()
        runOnIdle { assertTrue(started) }
        onNodeWithText("Node A").performClick()
        runOnIdle { assertEquals("Node A", selectedNode) }
    }
}
