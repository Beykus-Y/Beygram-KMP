package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
    @Test fun nativeAudioMiniPlayerSurvivesReturningToChat() {
        // Windows hosted images do not guarantee an audio endpoint. The audio CI job supplies an actual mixer.
        org.junit.Assume.assumeTrue("requires an audio mixer for native playback",System.getenv("BEYGRAM_MUSIC_SOUND_PROOF") == "1")
        runDesktopComposeUiTest(1120,720) {
            setContent { App(DesktopFixture()) }
        onNodeWithText("Music").performClick()
        onNodeWithText("Play Afterglow").performClick()
        waitUntil(timeoutMillis=18_000) { onAllNodesWithText("0:01 / 0:12").fetchSemanticsNodes().isNotEmpty() }
        val evidence = System.getenv("BEYGRAM_MUSIC_EVIDENCE")
        if(evidence != null) {
            val bitmap = onRoot().captureToImage().asSkiaBitmap()
            org.jetbrains.skia.Image.makeFromBitmap(bitmap).use { image ->
                image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.use { data ->
                    java.io.File(evidence).writeBytes(data.bytes)
                }
            }
        }
        onNodeWithText("Back to BeyGram").performClick()
        onNodeWithText("Saved Messages fixture").assertIsDisplayed()
        onNodeWithContentDescription("Pause").performClick()
        val paused = onNodeWithTag("musicClock",useUnmergedTree=true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        Thread.sleep(1300)
        onNodeWithText(paused).assertIsDisplayed()
        onNodeWithContentDescription("Resume").performClick()
        waitUntil(timeoutMillis=10_000) {
            onNodeWithTag("musicClock",useUnmergedTree=true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text != paused
        }
        onNodeWithContentDescription("Close").performClick()
        onNodeWithTag("musicClock",useUnmergedTree=true).assertDoesNotExist()
        }
    }

    @Test fun selectingAFileCannotSendItUntilExplicitConfirmation() = runDesktopComposeUiTest(1120,720) {
        val gateway = DesktopFixture()
        val file = LocalDocument("/fixture/report.pdf","report.pdf")
        setContent { App(gateway, DocumentChooser { file }) }
        onNodeWithText("Inbox fixture").performClick()
        onNodeWithText("Attach file").performClick()
        onNodeWithText("report.pdf").assertIsDisplayed()
        runOnIdle { assertEquals(emptyList(),gateway.documents) }
        onNodeWithText("Remove file").performClick()
        onNodeWithText("Send file").assertDoesNotExist()
        runOnIdle { assertEquals(emptyList(),gateway.documents) }
        onNodeWithText("Attach file").performClick()
        onNodeWithText("Send file").performClick()
        runOnIdle { assertEquals(listOf(22L to "report.pdf"),gateway.documents) }
        onNodeWithText("report.pdf").assertIsDisplayed()
    }

    @Test fun launchesWorkspaceWithGatewayAndDisplaysDelayedSendFailure() = runDesktopComposeUiTest(1120,720) {
        val gateway = DesktopFixture()
        setContent { App(gateway) }
        onNodeWithText("Inbox fixture").performClick()
        onNodeWithText("Saved Messages fixture").assertIsDisplayed()
        onNodeWithText("Gateway history fixture").assertIsDisplayed()
        onNode(hasSetTextAction()).performTextInput("  Exact text  ")
        onNodeWithText("Send").performClick()
        onNodeWithText("Sending…").assertIsDisplayed()
        runOnIdle {
            assertEquals(listOf(22L to "  Exact text  "), gateway.sends)
            gateway.delivery = TextStatus.Failed
            check(gateway.changedChats.tryEmit(22))
        }
        onNodeWithText("Not sent").assertIsDisplayed()
        onNodeWithText("  Exact text  ").assertIsDisplayed()
    }
}
private class DesktopFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    val sends = mutableListOf<Pair<Long,String>>()
    val documents = mutableListOf<Pair<Long,String>>()
    var delivery = TextStatus.Pending
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Fixture cannot access Telegram")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Fixture cannot access Telegram")
    override suspend fun chats() = listOf(ChatRow(22,"Inbox fixture"), ChatRow(33,"Saved Messages fixture"))
    override suspend fun open(chat: Long) { check(chat == 22L) }
    override suspend fun history(chat: Long) = buildList {
        add(TextRow(1,"Gateway history fixture",false))
        sends.forEach { add(TextRow(2,it.second,true,delivery)) }
        documents.forEach { add(TextRow(3,it.second,true,delivery)) }
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long,text: String) { sends.add(chat to text) }
    override suspend fun sendDocument(chat: Long, document: LocalDocument) { documents.add(chat to document.displayName) }
    override suspend fun shutdown() {}
    override fun close() {}
}
