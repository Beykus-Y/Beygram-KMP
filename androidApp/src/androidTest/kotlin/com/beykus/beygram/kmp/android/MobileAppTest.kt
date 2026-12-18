package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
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

    @Test fun musicPlaysThroughAndroidDecoderAndPausesFromChat(): Unit = with(compose) {
        setContent { App(MobileFixture()) }
        onNodeWithText("Music").performClick()
        onNodeWithText("Play Afterglow").performClick()
        waitUntil(18_000) { onAllNodesWithText("0:01 / 0:12").fetchSemanticsNodes().isNotEmpty() }
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val clockBottom=onNodeWithTag("musicClock",useUnmergedTree=true).fetchSemanticsNode().boundsInWindow.bottom
            runOnIdle {
                val decor=activity.window.decorView
                val inset=decor.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                check(clockBottom <= decor.height-inset+1) { "The system navigation bar overlaps the music clock" }
            }
        }
        val shot = instrument.uiAutomation.takeScreenshot()
        requireNotNull(shot)
        java.io.File(instrument.targetContext.filesDir, "music-android.png").outputStream().use {
            check(shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
        }
        shot.recycle()
        onNodeWithText("Back to BeyGram").performClick()
        onNodeWithText("Saved Messages fixture").assertIsDisplayed()
        onNodeWithText("Pause").performClick()
        val paused = onNodeWithTag("musicClock",useUnmergedTree=true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        Thread.sleep(1300)
        onNodeWithText(paused).assertIsDisplayed()
        onNodeWithText("Resume").performClick()
        waitUntil(10_000) {
            onNodeWithTag("musicClock",useUnmergedTree=true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text != paused
        }
        onNodeWithText("Close").performClick()
        onNodeWithTag("musicClock",useUnmergedTree=true).assertDoesNotExist()
    }

    @Test fun launcherWorkspaceOpensChatAndUsesExplicitSend(): Unit = with(compose) {
        val gateway = MobileFixture()
        setContent { App(gateway) }
        onNodeWithText("Inbox fixture").performClick()
        onNodeWithText("Saved Messages fixture").assertDoesNotExist()
        onNodeWithText("Gateway history fixture").assertIsDisplayed()
        onNode(hasSetTextAction()).performTextInput("Test only")
        onNodeWithText("Send").performClick()
        onNodeWithText("Sending…").assertIsDisplayed()
        runOnIdle {
            assertEquals(listOf(22L to "Test only"),gateway.sends)
            gateway.delivery = TextStatus.Sent
            check(gateway.changedChats.tryEmit(22))
        }
        onNodeWithText("Sending…").assertDoesNotExist()
        onNodeWithText("Test only").assertIsDisplayed()
        onNodeWithText("Back").performClick()
        onNodeWithText("Saved Messages fixture").assertIsDisplayed()
    }
}
private class MobileFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val sends = mutableListOf<Pair<Long,String>>()
    var delivery = TextStatus.Pending
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int,apiHash: String) = error("Fixture cannot access Telegram")
    override suspend fun authenticate(step: LoginStep,value: String) = error("Fixture cannot access Telegram")
    override suspend fun chats() = listOf(ChatRow(22,"Inbox fixture"), ChatRow(33,"Saved Messages fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = buildList {
        add(TextRow(1,"Gateway history fixture",false))
        sends.forEach { add(TextRow(2,it.second,true,delivery)) }
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long,text: String) { sends.add(chat to text) }
    override suspend fun shutdown() {}
    override fun close() {}
}
