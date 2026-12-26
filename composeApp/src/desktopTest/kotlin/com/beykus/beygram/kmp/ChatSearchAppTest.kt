package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatSearchAppTest {
    @Test fun selectedChatSearchCancelsStaleQueryPagesAndJumpsToActualContextThenLatest() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 43L)
            chatTitles[42] = "Search fixture chat"
            chatTitles[43] = "Other chat fixture"
            val history = (1L..100L).map { id ->
                tdMessageBase(id, 42, tdTextContent(when (id) {
                    20L -> "needle target"
                    19L -> "neighbor 19"
                    18L -> "stale result"
                    15L -> "needle older result"
                    100L -> "recent 100"
                    // The target is well outside the first visible viewport of
                    // the context: actual scrolling is necessary, not just load.
                    in 22L..35L -> "newer context $id\nline two\nline three\nline four\nline five\nline six"
                    else -> "message $id"
                }))
            }
            chatHistories[42] = history.toMutableList()
            chatSearchPages[Triple(42L, "old", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(history[17]), 0)
            chatSearchPages[Triple(42L, "needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(
                listOf(history[19], tdMessageBase(77, 43, tdTextContent("foreign hit"))), 19, 2)
            chatSearchPages[Triple(42L, "needle", 19L)] = EngineTdFixture.ChatSearchFixturePage(listOf(history[14]), 19, 2)
        }
        val gateway = TdGateway("fixture-chat-search-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        var historyOpened = false
        val pickerStarted = CompletableDeferred<Unit>()
        val pickedDocument = CompletableDeferred<LocalDocument?>()
        var submissions = 0
        var discards = 0
        val chooser = DocumentChooser {
            pickerStarted.complete(Unit)
            pickedDocument.await()
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled(), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        fun hasText(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        fun latestCalls() = native.requestsOf("getChatHistory").count {
            it["chat_id"]?.jsonPrimitive?.long == 42L && (it["from_message_id"]?.jsonPrimitive?.long ?: 0L) == 0L
        }
        try {
            setContent { if (mounted.value) App(gateway, documentChooser = chooser, enableNotifications = false) }
            waitUntil(conditionDescription = "selected chat available in folder", timeoutMillis = 8_000) {
                hasText("Search fixture chat")
            }
            onNodeWithText("Search fixture chat").performClick()
            waitUntil(conditionDescription = "initial newest history visible", timeoutMillis = 8_000) { hasText("recent 100") }
            historyOpened = true
            onNodeWithText("recent 100").assertIsDisplayed()
            onNodeWithText("needle target").assertDoesNotExist()
            waitUntil(conditionDescription = "native document owner verified before explicit picker", timeoutMillis = 8_000) {
                gateway.verifiedDocumentOwner.value != null
            }
            onNodeWithContentDescription("Прикрепить файл").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "native picker held before returning the selected input", timeoutMillis = 8_000) {
                pickerStarted.isCompleted
            }
            onNodeWithContentDescription("Поиск по сообщениям").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "chat-scoped search dialog", timeoutMillis = 8_000) { exists("chatSearchQuery") }

            native.deferNextChatSearch = true
            onNodeWithTag("chatSearchQuery").performTextInput("old")
            waitUntil(conditionDescription = "old native query deliberately held", timeoutMillis = 8_000) {
                native.deferredChatSearch != null
            }
            onNodeWithTag("chatSearchQuery").performTextReplacement("needle")
            waitUntil(conditionDescription = "new scoped query result visible", timeoutMillis = 8_000) {
                enabled("chatSearchResult-20") && enabled("chatSearchMore")
            }
            native.answerDeferredChatSearch()
            onNodeWithTag("chatSearchResult-18", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("foreign hit").assertDoesNotExist()
            onNodeWithTag("chatSearchMore").performClick()
            waitUntil(conditionDescription = "native continuation page appended", timeoutMillis = 8_000) {
                exists("chatSearchResult-15") && !exists("chatSearchMore") && enabled("chatSearchResult-20")
            }
            onNodeWithTag("chatSearchResult-18", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("chatSearchResult-20").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "search dialog closed; actual historical target visible", timeoutMillis = 8_000) {
                !exists("chatSearchPane") && exists("chatSearchLatest") && hasText("needle target")
            }
            onNodeWithText("needle target").assertIsDisplayed()
            onNodeWithText("neighbor 19").assertIsDisplayed()
            onNodeWithText("recent 100").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            val nativeQueries = native.requestsOf("searchChatMessages")
            assertEquals(listOf("old", "needle", "needle"), nativeQueries.map { it["query"]?.jsonPrimitive?.content })
            assertTrue(nativeQueries.all { it["chat_id"]?.jsonPrimitive?.long == 42L })
            assertEquals(19L, nativeQueries.last().getValue("from_message_id").jsonPrimitive.long)
            assertTrue(native.requestsOf("searchMessages").isEmpty())
            assertTrue(native.requestsOf("getChatHistory").any {
                it["chat_id"]?.jsonPrimitive?.long == 42L &&
                    it["from_message_id"]?.jsonPrimitive?.long == 20L &&
                    it["offset"]?.jsonPrimitive?.int == -15
            })
            assertTrue(native.requestsOf("getMessage").any {
                it["chat_id"]?.jsonPrimitive?.long == 42L && it["message_id"]?.jsonPrimitive?.long == 20L
            })

            // A real update arrives while the old context is open: latest
            // history must remain suspended until the explicit return action.
            val before = latestCalls()
            val incoming = tdMessageBase(101, 42, tdTextContent("recent live 101"))
            native.chatHistories.getValue(42).add(incoming)
            native.emitUpdate(buildJsonObject { put("@type", "updateNewMessage"); put("message", incoming) })
            native.emitConnectionState("connectionStateReady")
            waitUntil(conditionDescription = "native update collector processed live arrival", timeoutMillis = 8_000) {
                gateway.connectionState.value == TdConnectionStatus.Ready
            }
            waitForIdle()
            onNodeWithText("needle target").assertIsDisplayed()
            onNodeWithText("recent live 101").assertDoesNotExist()
            assertEquals(before, latestCalls(), "historical window must not fetch latest on new-message update")

            // File picker result arrives after the jump. Keep the explicit selection,
            // but its separate review panel must not allow a historical-window send.
            pickedDocument.complete(LocalDocument("synthetic-document.txt", "synthetic-document.txt",
                started = { submissions++ }, discardCopy = { discards++ }))
            waitUntil(conditionDescription = "late selected document shown as a retained draft", timeoutMillis = 8_000) {
                hasText("synthetic-document.txt") && hasText("Отправить файл")
            }
            onNodeWithText("Отправить файл").assertIsNotEnabled()
            assertEquals(0, submissions)
            assertEquals(0, discards)
            assertTrue(native.requestsOf("sendMessage").isEmpty())

            onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(conditionDescription = "explicit return fetched and displayed newest history", timeoutMillis = 8_000) {
                !exists("chatSearchLatest") && hasText("recent live 101")
            }
            onNodeWithText("recent live 101").assertIsDisplayed()
            onNodeWithText("needle target").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsEnabled()
            assertTrue(latestCalls() > before)
            onNodeWithText("synthetic-document.txt").assertIsDisplayed()
            onNodeWithText("Отправить файл").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "explicit submission in latest view returned its native rejection", timeoutMillis = 8_000) {
                hasText("Файл не поставлен в очередь. Можно повторить отправку или убрать его.")
            }
            val sent = native.requestsOf("sendMessage").single()
            assertEquals(42L, sent.getValue("chat_id").jsonPrimitive.long)
            assertEquals("inputMessageDocument", sent.getValue("input_message_content").jsonObject
                .getValue("@type").jsonPrimitive.content)
            assertEquals(1, submissions)
            assertEquals(0, discards)
            onNodeWithText("Убрать файл").performClick()
            assertEquals(1, discards)
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (historyOpened) waitUntil(conditionDescription = "chat closed before native fixture", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }
}
