package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.proxy.ProxySettingsScreen
import com.beykus.beygram.kmp.ui.proxy.UiMihomoCoreState
import com.beykus.beygram.kmp.ui.proxy.UiMihomoNode
import com.beykus.beygram.kmp.ui.proxy.UiMihomoRunState
import com.beykus.beygram.kmp.ui.proxy.UiProxyActions
import com.beykus.beygram.kmp.ui.proxy.UiProxyDraft
import com.beykus.beygram.kmp.ui.proxy.UiProxyKind
import com.beykus.beygram.kmp.ui.proxy.UiProxyMode
import com.beykus.beygram.kmp.ui.proxy.UiProxyServer
import com.beykus.beygram.kmp.ui.proxy.UiProxyState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
            ),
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

        onNodeWithText("Использовать прокси").assertIsDisplayed()
        onNodeWithText("1.2.3.4:443").assertIsDisplayed()
        onNodeWithText("55 ms").assertIsDisplayed()
        onNodeWithTag("proxyPing-1").performClick()
        runOnIdle { assertTrue(pinged) }

        onNodeWithTag("proxyMode-Mihomo").performClick()
        onNodeWithText("Node A").assertIsDisplayed()
        // Node ping is only available while the core is running.
        onNodeWithTag("proxyNodePing-Node A").assertIsNotEnabled()
        onNodeWithText("Запустить Mihomo").performClick()
        runOnIdle { assertTrue(started) }
        onNodeWithText("Node A").performClick()
        runOnIdle { assertEquals("Node A", selectedNode) }
    }

    @Test
    fun editorDialogWaitsForSaveResultAndKeepsTextOnError() = runDesktopComposeUiTest(620, 900) {
        var state by mutableStateOf(UiProxyState())
        var saved: Pair<UiProxyDraft, Int?>? = null
        setContent {
            BeyGramTheme {
                ProxySettingsScreen(
                    state = state,
                    actions = UiProxyActions(
                        onSaveProxy = { draft, id -> saved = draft to id },
                    ),
                )
            }
        }

        onNodeWithTag("proxyAddButton").performClick()
        onNodeWithTag("proxyServerField").performTextInput("1.2.3.4")
        onNodeWithTag("proxySecretField").performTextInput("dd0123456789")
        onNodeWithTag("proxySaveButton").performClick()
        waitForIdle()

        val firstDraft = saved?.first
        assertNotNull(firstDraft)
        assertEquals("1.2.3.4", firstDraft.server)
        assertEquals("dd0123456789", firstDraft.secret)
        // Still waiting for the controller result: the dialog must stay open.
        onNodeWithTag("proxyEditorDialog").assertIsDisplayed()

        runOnIdle {
            state = state.copy(notice = "Прокси сохранён", proxySaveVersion = state.proxySaveVersion + 1)
        }
        waitForIdle()
        onNodeWithTag("proxyEditorDialog").assertDoesNotExist()

        // Failure keeps the dialog open and shows the error.
        onNodeWithTag("proxyAddButton").performClick()
        onNodeWithTag("proxyServerField").performTextInput("5.6.7.8")
        onNodeWithTag("proxySecretField").performTextInput("dd99")
        onNodeWithTag("proxySaveButton").performClick()
        waitForIdle()
        runOnIdle {
            state = state.copy(error = "Не удалось сохранить прокси", proxySaveVersion = state.proxySaveVersion + 1)
        }
        waitForIdle()
        onNodeWithTag("proxyEditorDialog").assertIsDisplayed()
        onNodeWithTag("proxyEditorError").assertIsDisplayed()
    }
}
