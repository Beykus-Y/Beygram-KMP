package com.beykus.beygram.kmp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class DesktopAccountWorkspaceTest {
    @Test fun actualAppCanAddAndSwitchBeforeTelegramLogin() = runDesktopComposeUiTest(650, 540) {
        val root = Files.createTempDirectory("kmp-accounts-ui")
        val legacy = Files.createDirectory(root.resolve("tdlib"))
        val native = EngineTdFixture()
        val manager = DesktopAccountManager(DesktopAccountRegistry(legacy), native)
        try {
            setContent {
                CompositionLocalProvider(AllowEmbeddedTelegramIdentity provides false) {
                    DesktopAccountWorkspace(manager, lightChrome = false) { gateway ->
                        App(gateway, enableNotifications = false)
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("loginField").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("desktopAccounts").performClick()
            onNodeWithTag("desktopAccountSlot-0").assertIsNotEnabled()
            onNodeWithTag("desktopAccountAdd").performClick()
            waitUntil(timeoutMillis = 8_000) {
                val active = manager.state.value as? DesktopAccountState.Active
                active?.registry?.slots?.size == 2 &&
                    onAllNodesWithText("Аккаунты · Аккаунт 2").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("desktopAccounts").performClick()
            onNodeWithTag("desktopAccountSlot-1").assertIsNotEnabled()
            onNodeWithTag("desktopAccountSlot-0").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Аккаунты · Основной аккаунт").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(2, assertIs<DesktopAccountState.Active>(manager.state.value).registry.slots.size)
        } finally {
            runBlocking { withTimeout(10_000) { manager.shutdown() } }
            native.finish()
            root.toFile().deleteRecursively()
        }
    }
}
