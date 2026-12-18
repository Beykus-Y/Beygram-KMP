package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DesktopAppTest {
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
