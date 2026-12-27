package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.ui.AppearanceStore
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CompactSettingsUiTest {
    @Test fun allRealDestinationsRemainReachableAt320dpAndLargeText() = runDesktopComposeUiTest(320, 640) {
        var mode by mutableStateOf(BeyGramThemeMode.Light)
        var style by mutableStateOf(BeyGramStyle.Material)
        var fontScale by mutableStateOf(1f)
        var query by mutableStateOf("")
        val opened = mutableListOf<String>()
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                BeyGramTheme(mode, style) {
                    CompactSettingsRoot(
                        hasGhost = true, hasTriggerWords = true, hasStorageAndSessions = true, hasProxy = true,
                        query = query, onQueryChange = { query = it },
                        onOpenGhost = { opened += "ghost" }, onOpenNotifications = { opened += "notifications" },
                        onOpenStorage = { opened += "storage" }, onOpenSessions = { opened += "sessions" },
                        onOpenProxy = { opened += "proxy" }, onOpenAppearance = { opened += "appearance" },
                        onCheckUpdates = { opened += "updates" }, onDismiss = { opened += "back" },
                    )
                }
            }
        }
        // Exact original warm canvas for all existing styles; black AMOLED.
        for (requestedStyle in BeyGramStyle.entries) for (requestedMode in listOf(
            BeyGramThemeMode.Light, BeyGramThemeMode.Dark, BeyGramThemeMode.Amoled,
        )) {
            runOnIdle { style = requestedStyle; mode = requestedMode }
            val canvas = onRoot().captureToImage()
            val sample = IntArray(1)
            canvas.readPixels(sample, startX = 2, startY = 350, width = 1, height = 1)
            val expected = when(requestedMode) {
                BeyGramThemeMode.Light -> Color(0xFFFAF8F5)
                BeyGramThemeMode.Dark -> Color(0xFF161417)
                else -> Color.Black
            }
            assertEquals(expected.toArgb(), sample.single())
        }
        runOnIdle { fontScale = 2f }
        val tags = listOf("settingsGhost", "settingsNotifications", "settingsStorage", "settingsSessions",
            "settingsProxy", "settingsAppearance", "settingsUpdates")
        for (tag in tags) {
            val row = onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            val bounds = row.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.height >= 48f, "Full row remains at least 48dp touch target: $tag")
            row.performClick()
        }
        runOnIdle { assertEquals(listOf("ghost", "notifications", "storage", "sessions", "proxy", "appearance", "updates"), opened) }
        onNodeWithTag("settingsCompactQuery").performScrollTo().performTextInput("триггер")
        onNodeWithTag("settingsNotifications").performScrollTo().assertIsDisplayed()
        for (tag in tags.filterNot { it == "settingsNotifications" }) onNodeWithTag(tag).assertDoesNotExist()
        onNodeWithTag("settingsCompactBack").assertIsDisplayed().performClick()
        runOnIdle { assertEquals("back", opened.last()) }
    }

    @Test fun wideSettingsRetainsExistingInlineSectionsAndDialogWidth() = runDesktopComposeUiTest(1280, 800) {
        val gateway = object : Telegram {
            override val login = kotlinx.coroutines.flow.MutableStateFlow(LoginStep.Ready)
            override val ghost = GhostModeController()
            override val changedChats = kotlinx.coroutines.flow.MutableSharedFlow<Long>(extraBufferCapacity = 1)
            override suspend fun start() = "1.8.71"
            override suspend fun configure(apiId: Int, apiHash: String) = Unit
            override suspend fun authenticate(step: LoginStep, value: String) = Unit
            override suspend fun chats() = emptyList<ChatRow>()
            override suspend fun open(chat: Long) = Unit
            override suspend fun history(chat: Long) = emptyList<TextRow>()
            override suspend fun leave(chat: Long) = Unit
            override suspend fun send(chat: Long, text: String) = Unit
            override suspend fun shutdown() = Unit
            override fun close() {}
        }
        var prefs by mutableStateOf(NotificationPreferences())
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                WorkspaceSettingsDialog(gateway, prefs, { prefs = it }, {}, onDismiss = {})
            }
        }
        val wide = onNodeWithTag("settingsWideDialog", useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(520f, wide.width, 1f, "Original centered desktop dialog width")
        onNodeWithTag("settingsCompactSurface").assertDoesNotExist()
        onNodeWithText("Скрывать прочтение").assertExists()
        onNodeWithText("Включить уведомления").assertExists()
        onNodeWithText("Готово").assertIsDisplayed()
    }

    @Test fun compactNotificationsReachExistingOwnerScopedTriggerEditorFromActualApp() = runDesktopComposeUiTest(390, 844) {
        val temp = Files.createTempDirectory("beygram-settings-").toFile()
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Settings fixture"
        }
        val gateway = TdGateway(temp.resolve("db").absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "native account and trigger settings ready", timeoutMillis = 8_000) {
                gateway.verifiedDocumentOwner.value != null &&
                    gateway.triggerWords.state.value.storageReady && native.requestsOf("getUserFullInfo").isNotEmpty() && exists("settingsNavButton")
            }
            onNodeWithTag("settingsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
            for (tag in listOf("settingsStorage", "settingsSessions", "settingsProxy"))
                onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()

            // Actual native read routes, no optimize/terminate/proxy mutation.
            onNodeWithTag("settingsStorage").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) {
                exists("storageWorkspaceCard") && (native.requestsOf("getStorageStatistics").isNotEmpty() ||
                    native.requestsOf("getStorageStatisticsFast").isNotEmpty())
            }
            onNodeWithText("Назад").performClick()
            onNodeWithTag("settingsSessions").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Устройства").fetchSemanticsNodes().isNotEmpty() &&
                    native.requestsOf("getActiveSessions").isNotEmpty()
            }
            onNodeWithText("Назад").performClick()
            assertTrue(native.requestsOf("optimizeStorage").isEmpty())
            assertTrue(native.requestsOf("terminateSession").isEmpty())

            onNodeWithTag("settingsCompactQuery").performScrollTo().performTextInput("триггер")
            onNodeWithTag("settingsNotifications").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("triggerPattern") }
            onNodeWithTag("triggerPattern").performScrollTo().performTextInput("fixture-rule")
            onNodeWithTag("triggerAdd").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { gateway.triggerWords.state.value.rules.singleOrNull()?.pattern == "fixture-rule" }
            onNodeWithTag("triggerEnabled-0").performScrollTo().assertIsOn()
            // One same-owner identity refresh must make the editor unavailable
            // until the native GetMe proof returns; no fixed UI owner bypass.
            native.deferNextGetMe = true
            native.emitAuth("authorizationStateReady")
            waitUntil(timeoutMillis = 8_000) { native.deferredGetMe != null && !exists("triggerPattern") }
            onNodeWithText("Ожидается подтверждение аккаунта.").assertExists()
            native.answerDeferredGetMe()
            waitUntil(timeoutMillis = 8_000) { exists("triggerPattern") && exists("triggerEnabled-0") }
            onNodeWithTag("triggerEnabled-0").performScrollTo().assertIsOn()
        } finally {
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally {
                    native.finish()
                    temp.deleteRecursively()
                }
            }
        }
    }
}
