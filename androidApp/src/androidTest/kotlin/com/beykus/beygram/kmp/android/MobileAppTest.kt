package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.TextLayoutResult
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MobileAppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun ComposeTestRule.clockText(): String =
        onNodeWithTag("musicClock", useUnmergedTree = true)
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeTestRule.saveCompactProof(name: String) {
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        // The semantics tree may already be on the next route while UiAutomation
        // still reads the previously submitted display frame. The Compose capture
        // forces an actual window draw and copies its rendered pixels (PixelCopy).
        waitForIdle()
        val shot = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        try {
            java.io.File(instrument.targetContext.filesDir, name).outputStream().use {
                check(shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { shot.recycle() }
    }

    private fun ComposeTestRule.assertHeaderTextFits(tag: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithTag(tag, useUnmergedTree = true)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> check(action(layouts)) }
        assertTrue("Expected laid-out text for $tag", layouts.isNotEmpty())
        assertTrue("Compact fixture title/status must fit: $tag " +
            layouts.joinToString { "size=${it.size}, constraints=${it.layoutInput.constraints}, paragraphWidth=${it.multiParagraph.width}, lines=${it.lineCount}/${it.layoutInput.maxLines}, widthOverflow=${it.didOverflowWidth}, heightOverflow=${it.didOverflowHeight}" },
            layouts.none { it.hasVisualOverflow })
    }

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
        fun homeProgress(): Float =
            onAllNodesWithTag("musicHomeProgress", useUnmergedTree = true).fetchSemanticsNodes()
                .singleOrNull()?.let { node ->
                    runCatching { node.config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current }
                        .getOrDefault(0f)
                } ?: 0f
        fun homeTransportIs(label: String): Boolean =
            onAllNodes(hasTestTag("musicHomeMiniPlayPause") and hasContentDescription(label) and isEnabled(),
                useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        onNodeWithTag("musicPlayAfterglow").performClick()
        waitUntil(18_000) { homeTransportIs("Пауза") && homeProgress() > 0.03f }
        onNodeWithTag("musicHomeMiniPlayer").assertIsDisplayed()
        captureHome("music-home-playing-android.png")
        // Pause before expansion so the exact native position is a stable proof, not a timing guess.
        onNodeWithTag("musicHomeMiniPlayPause").performClick()
        waitUntil(4_000) { homeTransportIs("Воспроизвести") }

        val pausedHome = homeProgress()
        check(pausedHome > 0.02f)
        // Release the native IME without changing the catalog or its focused field.
        onNodeWithTag("soundCloudQuery").performClick().assertIsFocused()
        runOnIdle {
            val ime = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            ime.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        waitUntil(4_000) {
            onAllNodesWithTag("musicHomeMiniPlayer", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("soundCloudQuery").assertIsFocused()
        val formerYandex = onNodeWithTag("musicTabYandex").fetchSemanticsNode().boundsInRoot
        onNodeWithTag("musicHomeMiniExpand").assertIsDisplayed().performClick()
        onNodeWithTag("fullPlayer").assertIsDisplayed()
        onNodeWithTag("musicPlayAfterglow").assertIsNotDisplayed()
        onNodeWithTag("musicTabYandex").assertIsNotDisplayed()
        onNodeWithTag("soundCloudQuery").assertIsNotDisplayed()
        // A real touch where the old source selector overlaps noninteractive artwork
        // must not activate the hidden source selector through the player.
        val cover = onNodeWithTag("playerCover").fetchSemanticsNode().boundsInRoot
        val left = maxOf(cover.left, formerYandex.left)
        val top = maxOf(cover.top, formerYandex.top)
        val right = minOf(cover.right, formerYandex.right)
        val bottom = minOf(cover.bottom, formerYandex.bottom)
        check(right > left && bottom > top) { "Synthetic narrow fixture source-tab must overlap player artwork" }
        val tap = androidx.compose.ui.geometry.Offset((left + right) / 2f, (top + bottom) / 2f)
        onRoot().performTouchInput { click(tap) }
        onNodeWithTag("playerCollapse").performClick()
        onNodeWithTag("fullPlayer").assertDoesNotExist()
        onNodeWithTag("musicTabSoundCloud").assertIsSelected()
        onNodeWithTag("soundCloudQuery").assertIsDisplayed().assertIsNotFocused()
        onNodeWithTag("musicHomeMiniPlayer").assertIsDisplayed()
        onNodeWithTag("musicHomeMiniPlayPause").assertContentDescriptionEquals("Воспроизвести")
        // Paused media and position survive the same session and route.
        check(kotlin.math.abs(pausedHome - homeProgress()) < 0.005f)
        onNodeWithTag("musicHomeMiniPlayPause").performClick()
        waitUntil(4_000) { homeTransportIs("Пауза") }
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
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        setContent { App(gateway) }
        // Real Android app shell at the instrumented compact viewport.
        onNodeWithTag("workspaceCompactNavigation").assertIsDisplayed()
        onNodeWithTag("workspaceDesktopRail").assertDoesNotExist()
        for (tag in listOf("drawerTrigger", "musicNavButton", "appearanceNavButton", "settingsNavButton", "compactChatsTab"))
            onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("compactChatsTab").assertIsSelected()
        onNodeWithTag("compactChatListTitle").assertIsDisplayed()
        onNodeWithTag("compactChatListSearch").assertIsDisplayed()
        // The offline fixture has no native contacts implementation; no fake tab.
        onNodeWithTag("contactsNavButton").assertDoesNotExist()
        for (label in listOf("Музыка", "Настройки"))
            onNodeWithText(label).assertIsDisplayed()
        saveCompactProof("compact-chat-list.png")
        onNodeWithTag("drawerTrigger").performClick()
        onNodeWithTag("sideDrawer").assertIsDisplayed()
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithTag("sideDrawer").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("chatListRow-22").assertIsDisplayed()
        onNodeWithTag("musicNavButton").performClick()
        onNodeWithTag("musicBackToChats").assertIsDisplayed()
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithTag("musicBackToChats").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("workspaceCompactNavigation").assertIsDisplayed()

        onNodeWithTag("chatListRow-22").performClick()
        onNodeWithTag("chatListRow-33").assertDoesNotExist()
        onNodeWithText("Gateway history fixture").assertIsDisplayed()
        onNodeWithTag("workspaceCompactNavigation").assertDoesNotExist()
        onNodeWithTag("workspaceDesktopRail").assertDoesNotExist()
        val rootWidth = onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        val timelineWidth = onNodeWithTag("chatTimeline", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        assertTrue("Compact chat must use at least 90% of the Android viewport: $timelineWidth/$rootWidth", timelineWidth >= rootWidth * 0.90f)
        // Capture the real failed layout too, before any width assertion.
        saveCompactProof("compact-chat-thread.png")
        assertHeaderTextFits("chatHeaderTitle")
        assertHeaderTextFits("chatHeaderStatus")
        val minHitPx = 48f * activity.resources.displayMetrics.density
        for (target in listOf(
            onNodeWithTag("chatBackButton", useUnmergedTree = true),
            onNodeWithTag("chatHeaderOverflow", useUnmergedTree = true),
            onNodeWithTag("chatHeaderProfile", useUnmergedTree = true),
            onNodeWithContentDescription("Поиск по сообщениям", useUnmergedTree = true),
        )) {
            val hit = target.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Header target must retain at least 48dp: $hit",
                hit.width >= minHitPx - 0.5f && hit.height >= minHitPx - 0.5f)
        }
        val message = onNodeWithText("Gateway history fixture", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val composer = onNodeWithTag("compactComposerPill", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("A short conversation starts by the composer, not the top of the canvas",
            composer.top - message.bottom in 0f..64f)
        onNodeWithTag("chatHeaderOverflow").performClick()
        // The offline fixture has no native call/profile gateway: these actions
        // are visibly unavailable, not pretend successes.
        onNodeWithTag("chatOverflowCall").assertIsDisplayed().assertIsNotEnabled()
        onNodeWithTag("chatOverflowProfile").assertIsDisplayed().assertIsNotEnabled()
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 4_000) { onAllNodesWithTag("chatOverflowCall").fetchSemanticsNodes().isEmpty() }
        onNodeWithTag("chatHeaderTitle").assertIsDisplayed()
        // No keyboard has opened yet; actual physical Back must return to the
        // chat list, not finish the activity or discard the navigation shell.
        instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        onNodeWithTag("chatListRow-22").assertIsDisplayed()
        onNodeWithTag("workspaceCompactNavigation").assertIsDisplayed()
        onNodeWithTag("chatListRow-22").performClick()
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
