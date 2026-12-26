package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import kotlinx.coroutines.flow.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChatVoiceNativeAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun playRealOggVoicePauseResumeAndLeaveChat(): Unit = with(compose) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = VoiceFixture(File(target.filesDir,"original-voice.ogg").readBytes())
        fun time() = onNodeWithTag("chatVoiceClock",useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        setContent { App(fixture) }
        onNodeWithTag("chatListRow-42").performClick()
        onNodeWithContentDescription("Воспроизвести голосовое сообщение").assertIsDisplayed()
        runOnIdle { check(fixture.requests == 0) }
        onNodeWithContentDescription("Воспроизвести голосовое сообщение").performClick()
        waitUntil(12_000) { onAllNodesWithText("0:01 / 0:05").fetchSemanticsNodes().isNotEmpty() }
        val screen = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(target.filesDir,"chat-media-voice.png").outputStream().use {
                check(screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { screen.recycle() }
        onNodeWithContentDescription("Пауза голосового сообщения").performClick()
        waitForIdle()
        onNodeWithContentDescription("Продолжить голосовое сообщение").assertIsDisplayed()
        val paused = time()
        check(time() == paused)
        onNodeWithContentDescription("Продолжить голосовое сообщение").performClick()
        waitUntil(10_000) { time() != paused }
        onNodeWithTag("chatBackButton").performClick()
        onNodeWithTag("chatListRow-42").assertIsDisplayed()
        onNodeWithTag("chatListRow-42").performClick()
        // The reopened history is loaded asynchronously; require the actual
        // idle voice play button, not merely a message row or loader.
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithContentDescription("Воспроизвести голосовое сообщение")
                .fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithContentDescription("Воспроизвести голосовое сообщение").assertIsDisplayed()
        onNodeWithTag("chatVoiceClock",useUnmergedTree=true).assertDoesNotExist()
        onNodeWithTag("slimChatMediaBar",useUnmergedTree=true).assertDoesNotExist()
        runOnIdle { check(fixture.requests == 1); check(fixture.listened == 1) }
    }
}

private class VoiceFixture(private val tone:ByteArray): Telegram,ChatMediaGateway {
    var requests = 0
    var listened = 0
    private val ref=ChatMediaRef(42,8,ChatMediaKind.Voice,tone.size.toLong(),canDownload=true,messageId=7)
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = emptyFlow<Long>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId:Int,apiHash:String) = error("Offline fixture")
    override suspend fun authenticate(step:LoginStep,value:String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(42,"Native voice fixture"))
    override suspend fun open(chat:Long) {}
    override suspend fun history(chat:Long) = listOf(TextRow(7,"",false,
        media=ChatMediaSummary(ChatMediaKind.Voice,ref,durationSeconds=5)))
    override suspend fun leave(chat:Long) {}
    override suspend fun send(chat:Long,text:String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    override fun voiceStillAllowed(ref: ChatMediaRef): Boolean = ref == this.ref
    override suspend fun validateVoice(ref: ChatMediaRef): Boolean = voiceStillAllowed(ref)
    override suspend fun reportVoiceStarted(ref: ChatMediaRef) { check(ref == this.ref); listened++ }
    override fun transferMedia(ref:ChatMediaRef):Flow<ChatMediaTransfer> {
        check(ref == this.ref)
        requests++
        return MutableStateFlow(ChatMediaTransfer.Cached(null,tone))
    }
}
