package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SettingsCompactAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactSettingsRootOpensRealControlsAndNativeBackReturnsToRoot(): Unit = with(compose) {
        val gateway = SettingsAndroidFixture()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val appearance = object : AppearanceStore {
            private var record = "1:Light:LiquidGlass"
            override fun read(): String = record
            override fun write(record: String) { this.record = record }
        }
        var updateChecks = 0
        setContent { App(gateway, appearanceStore = appearance, enableNotifications = false, onCheckUpdates = { updateChecks++ }) }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun back() {
            instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitForIdle()
        }
        fun shot(name: String) {
            val bitmap = requireNotNull(instrument.uiAutomation.takeScreenshot())
            try {
                File(instrument.targetContext.filesDir, name).outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }

        waitUntil(timeoutMillis = 8_000) { exists("settingsNavButton") }
        onNodeWithTag("settingsNavButton").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
        onNodeWithTag("settingsCompactRoot").assertIsDisplayed()
        onNodeWithTag("settingsWideDialog").assertDoesNotExist()
        val surfaceWidth = onNodeWithTag("settingsCompactSurface", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.width
        runOnIdle {
            assertTrue("Full-width settings surface on narrow Android", surfaceWidth >= activity.window.decorView.width * 0.90f)
        }
        for (tag in listOf("settingsGhost", "settingsNotifications", "settingsAppearance", "settingsUpdates"))
            onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
        for (tag in listOf("settingsStorage", "settingsSessions", "settingsProxy"))
            onNodeWithTag(tag).assertDoesNotExist()
        onNodeWithTag("settingsCompactQuery").performScrollTo()
        shot("settings-compact-root.png")

        onNodeWithTag("settingsCompactQuery").performTextInput("призрака")
        onNodeWithTag("settingsGhost").assertIsDisplayed()
        onNodeWithTag("settingsNotifications").assertDoesNotExist()
        onNodeWithTag("settingsUpdates").assertDoesNotExist()
        onNodeWithTag("settingsGhost").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactGhost") }
        onNodeWithTag("settingsGhostPreset-Normal").performScrollTo().assertIsSelected()
        onNodeWithTag("settingsGhostPreset-HiddenReading").performClick().assertIsSelected()
        runOnIdle { assertEquals(GhostPreset.HiddenReading, gateway.ghost.config.preset) }
        val hideTypingBefore = gateway.ghost.config.hideTyping
        onNodeWithTag("settingsGhostTyping").performScrollTo().performClick()
        runOnIdle { assertEquals(!hideTypingBefore, gateway.ghost.config.hideTyping) }
        onNodeWithTag("settingsGhostPreset-Maximum").performScrollTo().performClick().assertIsSelected()
        runOnIdle { assertEquals(GhostPreset.Maximum, gateway.ghost.config.preset) }
        shot("settings-compact-ghost.png")
        back()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
        onNodeWithTag("settingsCompactQuery").assertTextContains("призрака")
        onNodeWithContentDescription("Очистить поиск").performClick()

        onNodeWithTag("settingsNotifications").performScrollTo().performClick()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactNotifications") }
        onNodeWithTag("settingsNotificationsEnabled").assertIsOn().performClick().assertIsOff()
        onNodeWithTag("settingsNotificationsPreviews").assertIsOn()
        onNodeWithTag("settingsNotificationsBackground").assertIsOn()
        shot("settings-compact-notifications.png")
        back()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
        onNodeWithTag("settingsNotifications").performScrollTo().performClick()
        onNodeWithTag("settingsNotificationsEnabled").assertIsOff()
        onNodeWithTag("settingsNotificationsEnabled").performClick().assertIsOn()
        // The visible Back button uses exactly the same return-to-root path.
        onNodeWithTag("settingsCompactBack").performClick()
        onNodeWithTag("settingsCompactRoot").assertIsDisplayed()
        onNodeWithTag("settingsUpdates").performScrollTo().performClick()
        runOnIdle { assertEquals(1, updateChecks) }
        onNodeWithTag("settingsAppearance").performScrollTo().performClick()
        waitUntil(timeoutMillis = 8_000) { !exists("settingsCompactSurface") && exists("appearanceChoiceLight") }
        onNodeWithTag("appearanceDone").assertIsDisplayed().performClick()
        waitUntil(timeoutMillis = 8_000) { exists("settingsNavButton") }
        onNodeWithTag("settingsNavButton").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
        back()
        waitUntil(timeoutMillis = 8_000) { !exists("settingsCompactSurface") }
        onNodeWithTag("settingsNavButton").assertIsDisplayed()
    }
}

private class SettingsAndroidFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val ghost = GhostModeController()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(22, "Settings fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
}
