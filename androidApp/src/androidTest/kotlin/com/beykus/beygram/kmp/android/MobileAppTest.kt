package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MobileAppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun ComposeTestRule.clockText(): String =
        onNodeWithTag("musicClock", useUnmergedTree = true)
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text

    @Test fun musicPlaysThroughAndroidDecoderAndPausesFromChat(): Unit = with(compose) {
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        fun captureHome(name: String) {
            val frame = requireNotNull(instrument.uiAutomation.takeScreenshot())
            try {
                java.io.File(instrument.targetContext.filesDir, name).outputStream().use {
                    check(frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { frame.recycle() }
        }
        setContent { App(MobileFixture()) }
        onNodeWithTag("musicNavButton").performClick()
        onNodeWithTag("compactMusicHome").assertIsDisplayed()
        onNodeWithTag("musicTabYandex").assertIsSelected()
        onNodeWithTag("musicTabSoundCloud").performClick()
        onNodeWithTag("musicTabSoundCloud").assertIsSelected()
        onNodeWithTag("soundCloudQuery").assertIsDisplayed()
        captureHome("music-home-android.png")
        onNodeWithTag("musicPlayAfterglow").performClick()
        waitUntil(18_000) {
            onAllNodesWithTag("musicHomeMiniPlayer", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("musicHomeMiniPlayer").assertIsDisplayed()
        onNodeWithTag("musicHomeMiniExpand").assertIsDisplayed().assertHasClickAction()
        captureHome("music-home-playing-android.png")
        // Return to chats: the dock shows the music clock.
        onNodeWithTag("musicBackToChats").performClick()
        onNodeWithTag("chatListRow-33").assertIsDisplayed()
        waitUntil(18_000) {
            onAllNodesWithTag("musicClock", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                clockText().startsWith("0:0")
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val clockBottom = onNodeWithTag("musicClock", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.bottom
            runOnIdle {
                val decor = activity.window.decorView
                val inset = decor.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                check(clockBottom <= decor.height - inset + 1) { "The system navigation bar overlaps the music clock" }
            }
        }
        val shot = instrument.uiAutomation.takeScreenshot()
        requireNotNull(shot)
        java.io.File(instrument.targetContext.filesDir, "music-android.png").outputStream().use {
            check(shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        shot.recycle()
        // Pause from the dock by tag (locale-independent).
        onNodeWithTag("miniPlayPause", useUnmergedTree = true).performClick()
        waitForIdle()
        val paused = clockText()
        onNodeWithContentDescription("Воспроизвести").assertExists()
        onNodeWithTag("miniPlayPause", useUnmergedTree = true).performClick()
        waitUntil(10_000) { clockText() != paused }
        onNodeWithTag("miniClose", useUnmergedTree = true).performClick()
        waitUntil(4_000) { onAllNodesWithTag("miniPlayer", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("musicClock", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun phoneLoginOffersRealQrRenderingAndCanReturnToPhone(): Unit = with(compose) {
        val state = MutableStateFlow(LoginStep.Phone)
        val qr = MutableStateFlow<QrLoginState>(QrLoginState.None)
        val gateway = object : Telegram by MobileFixture() {
            override val login = state
            override val qrLogin = qr
            override suspend fun requestQrLogin() {
                qr.value = QrLoginState.Code(checkNotNull(QrLoginToken.parse("tg://login?token=android_fixture")))
                state.value = LoginStep.Qr
            }
            override suspend fun cancelQrLogin() {
                qr.value = QrLoginState.None
                state.value = LoginStep.Phone
            }
        }
        setContent { App(gateway) }
        onNodeWithTag("loginQrStart").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("loginQrImage", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("loginQrImage", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithTag("loginField").assertDoesNotExist()
        onNodeWithTag("loginQrCancel").performScrollTo().performClick()
        onNodeWithTag("loginQrImage", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("loginField").assertIsDisplayed()
    }

    @Test fun launcherWorkspaceOpensChatAndUsesExplicitSend(): Unit = with(compose) {
        val gateway = MobileFixture()
        setContent { App(gateway) }
        onNodeWithTag("chatListRow-22").performClick()
        onNodeWithTag("chatListRow-33").assertDoesNotExist()
        onNodeWithText("Gateway history fixture").assertIsDisplayed()
        onNodeWithTag("composerField").performTextInput("Test only")
        onNodeWithTag("composerSend").performClick()
        onNodeWithTag("messagePending").assertIsDisplayed()
        runOnIdle {
            assertEquals(listOf(22L to "Test only"), gateway.sends)
            gateway.delivery = TextStatus.Sent
            check(gateway.changedChats.tryEmit(22))
        }
        // A missing Pending node is not sufficient: the LazyColumn bubble changes
        // from the pending footer layout to the sent inline-meta layout. Semantics
        // can lose the old node before the new row has completed layout.
        val sentRow = onNode(hasText("Test only") and hasAnyAncestor(hasTestTag("chatTimeline")),
            useUnmergedTree = true)
        waitUntil(conditionDescription = "sent history row visible and pending cleared", timeoutMillis = 4_000) {
            onAllNodesWithTag("messagePending").fetchSemanticsNodes().isEmpty() &&
                onAllNodesWithTag("messageFailed").fetchSemanticsNodes().isEmpty() &&
                sentRow.isDisplayed()
        }
        sentRow.assertIsDisplayed()
        onNodeWithTag("messagePending").assertDoesNotExist()
        onNodeWithTag("messageFailed").assertDoesNotExist()
        runOnIdle { assertEquals(listOf(22L to "Test only"), gateway.sends) }
        onNodeWithTag("chatBackButton").performClick()
        onNodeWithTag("chatListRow-33").assertIsDisplayed()
    }
}

private class MobileFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val sends = mutableListOf<Pair<Long, String>>()
    var delivery = TextStatus.Pending
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Fixture cannot access Telegram")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Fixture cannot access Telegram")
    override suspend fun chats() = listOf(ChatRow(22, "Inbox fixture"), ChatRow(33, "Saved Messages fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = buildList {
        add(TextRow(1, "Gateway history fixture", false))
        sends.forEach { add(TextRow(2, it.second, true, delivery)) }
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) { sends.add(chat to text) }
    override suspend fun shutdown() {}
    override fun close() {}
}
