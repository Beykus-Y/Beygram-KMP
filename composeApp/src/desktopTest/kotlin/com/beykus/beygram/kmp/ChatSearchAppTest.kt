package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatSearchAppTest {
    @Test fun retainedProfileBusinessActionRejectsClosedWrongAndReopenedRoute() {
        var currentChatId: Long? = -42L
        var token = Any()
        var dispatches = 0
        fun capture(id: Long) = guardedProfileAction(id, token, { currentChatId }, { token }) { dispatches++ }

        val old = capture(-42L)
        currentChatId = null
        old()
        currentChatId = -42L
        token = Any() // same ID, new route instance
        old()
        val fresh = capture(-42L)
        currentChatId = -43L
        fresh()
        assertEquals(0, dispatches)
        currentChatId = -42L
        fresh()
        assertEquals(1, dispatches)
        token = Any()
        fresh()
        assertEquals(1, dispatches)
    }

    @Test fun compactProfileUsesVerifiedChatSearchAndUnavailableMediaDoesNotNavigate() = runDesktopComposeUiTest(390, 844) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Profile fixture chat"
            contactUsers[42] = Triple("Profile", "fixture", "")
            val hit = tdMessageBase(7, 42, tdTextContent("profile needle"))
            chatHistories[42] = mutableListOf(hit, tdMessageBase(9, 42, tdTextContent("current history fixture")))
            chatSearchPages[Triple(42L, "", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(hit), 0)
            chatSearchPages[Triple(42L, "profile needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(hit), 0)
        }
        val gateway = TdGateway("fixture-compact-profile-search", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = SearchAppearanceFixture()
        var historyOpened = false
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "native owner verified and chat list ready", timeoutMillis = 8_000) {
                gateway.chatSearchIdentityVerified.value && exists("chatListRow-42")
            }
            onNodeWithTag("chatListRow-42", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("current history fixture").fetchSemanticsNodes().isNotEmpty() }
            historyOpened = true
            val anchoredReads = native.requestsOf("getChatHistory").count { (it["from_message_id"]?.jsonPrimitive?.long ?: 0L) == 7L }

            fun openProfile() {
                onNodeWithTag("chatHeaderOverflow").performClick()
                onNodeWithTag("chatOverflowProfile").assertIsEnabled().performClick()
                waitUntil(conditionDescription = "actual native profile and its shared media list loaded", timeoutMillis = 8_000) {
                    exists("workspaceCompactProfile") && exists("profileMediaTab-Media")
                }
                onNodeWithTag("workspaceCompactProfile").assertIsDisplayed()
            }
            openProfile()
            onNodeWithContentDescription("Поиск").assertIsEnabled()

            onNodeWithTag("profileMediaTab-Media").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("profileMediaTile-7") }
            onNodeWithTag("profileMediaTile-7").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            onNodeWithTag("profileMediaNavigationUnavailable").performScrollTo().assertIsDisplayed()
            onNodeWithContentDescription("К списку медиа").performScrollTo().performClick()
            onNodeWithTag("profileMediaTab-Files").performScrollTo().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("profileMediaRow-7") }
            onNodeWithTag("profileMediaRow-7").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            onNodeWithTag("workspaceCompactProfile").assertIsDisplayed()
            assertEquals(anchoredReads, native.requestsOf("getChatHistory").count {
                (it["from_message_id"]?.jsonPrimitive?.long ?: 0L) == 7L
            }, "No unverified shortcut to shared media message")
            onNodeWithTag("chatSearchLatest").assertDoesNotExist()
            onNodeWithContentDescription("Закрыть профиль").performClick()

            // Reopen the identical chat as a fresh profile. Detached Compose
            // semantics node callbacks are not valid input events; the exact
            // retained business action is exercised by the regression below.
            openProfile()
            onNodeWithTag("workspaceCompactProfile").assertIsDisplayed()
            onNodeWithTag("chatSearchQuery").assertDoesNotExist()

            onNodeWithContentDescription("Поиск").performScrollTo().performClick()
            waitUntil(conditionDescription = "scoped search dialog from profile", timeoutMillis = 8_000) { exists("chatSearchQuery") }
            onNodeWithTag("workspaceCompactProfile").assertDoesNotExist()
            onNodeWithTag("chatSearchQuery").performTextInput("profile needle")
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchResult-7") }
            val queries = native.requestsOf("searchChatMessages").filter { it["query"]?.jsonPrimitive?.content == "profile needle" }
            assertTrue(queries.isNotEmpty())
            assertTrue(queries.all { it["chat_id"]?.jsonPrimitive?.long == 42L })
            assertTrue(native.requestsOf("searchMessages").isEmpty(), "No hidden/global search")
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (historyOpened) waitUntil(timeoutMillis = 8_000) { native.requestsOf("closeChat").size >= opened }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun selectedChatSearchCancelsStaleQueryPagesAndJumpsToActualContextThenLatest() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 43L)
            chatTitles[42] = "Search fixture chat"
            chatTitles[43] = "Other chat fixture"
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("cloud draft"))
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
            chatHistories[42] = history.toMutableList().apply { this[89] = pinFixtureRow(90, 42, "Ordinary active pin") }
            chatSearchPages[Triple(42L, "old", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(history[17]), 0)
            chatSearchPages[Triple(42L, "needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(
                listOf(history[19], tdMessageBase(77, 43, tdTextContent("foreign hit"))), 19, 2)
            chatSearchPages[Triple(42L, "needle", 19L)] = EngineTdFixture.ChatSearchFixturePage(listOf(history[14]), 19, 2)
        }
        val gateway = TdGateway("fixture-chat-search-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = softwareSearchAppearance()
        val trace = SearchPhaseTrace(appearance != null)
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
            trace.phase("mount")
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, documentChooser = chooser, enableNotifications = false) }
            waitUntil(conditionDescription = "selected chat available in folder", timeoutMillis = 8_000) {
                hasText("Search fixture chat")
            }
            assertTrue(appearance == null || appearance.readObserved.get())
            if (appearance != null) {
                onNodeWithContentDescription("Оформление").performClick()
                onNodeWithTag("appearanceStyleMaterial").assertIsSelected()
                onNodeWithText("Готово").performClick()
                trace.phase("software Material style selected")
            }
            trace.phase("open chat")
            onNodeWithText("Search fixture chat").performClick()
            waitUntil(conditionDescription = "initial newest history visible", timeoutMillis = 8_000) { hasText("recent 100") }
            historyOpened = true
            onNodeWithText("recent 100").assertIsDisplayed()
            onNodeWithText("needle target").assertDoesNotExist()
            waitUntil(conditionDescription = "native pinned preview visible in latest", timeoutMillis = 8_000) { exists("pinnedPreview") }
            onNodeWithTag("pinnedPreview").assertIsDisplayed()
            waitUntil(conditionDescription = "native document owner verified before explicit picker", timeoutMillis = 8_000) {
                gateway.verifiedDocumentOwner.value != null
            }
            waitUntil(conditionDescription = "native plain draft restored", timeoutMillis = 8_000) { enabled("composerField") && hasText("cloud draft") }
            native.deferNextDraftWrite = true
            onNodeWithTag("composerField").performTextReplacement("local historical draft")
            waitUntil(conditionDescription = "draft native write admitted before anchor", timeoutMillis = 8_000) { native.pendingDraftWrite != null }
            onNodeWithContentDescription("Прикрепить файл").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "native picker held before returning the selected input", timeoutMillis = 8_000) {
                pickerStarted.isCompleted
            }
            onNodeWithContentDescription("Поиск по сообщениям").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "chat-scoped search dialog", timeoutMillis = 8_000) { exists("chatSearchQuery") }

            trace.phase("old query held")
            native.deferNextChatSearch = true
            onNodeWithTag("chatSearchQuery").performTextInput("old")
            waitUntil(conditionDescription = "old native query deliberately held", timeoutMillis = 8_000) {
                native.deferredChatSearch != null
            }
            trace.phase("replace query")
            onNodeWithTag("chatSearchQuery").performTextReplacement("needle")
            waitUntil(conditionDescription = "new scoped query result visible", timeoutMillis = 8_000) {
                enabled("chatSearchResult-20") && enabled("chatSearchMore")
            }
            native.answerDeferredChatSearch()
            onNodeWithTag("chatSearchResult-18", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("foreign hit").assertDoesNotExist()
            trace.phase("append page")
            onNodeWithTag("chatSearchMore").performClick()
            waitUntil(conditionDescription = "native continuation page appended", timeoutMillis = 8_000) {
                exists("chatSearchResult-15") && !exists("chatSearchMore") && enabled("chatSearchResult-20")
            }
            onNodeWithTag("chatSearchResult-18", useUnmergedTree = true).assertDoesNotExist()
            trace.phase("open actual context")
            onNodeWithTag("chatSearchResult-20").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "search dialog closed; actual historical target visible", timeoutMillis = 8_000) {
                !exists("chatSearchPane") && exists("chatSearchLatest") && hasText("needle target")
            }
            onNodeWithText("needle target").assertIsDisplayed()
            onNodeWithText("neighbor 19").assertIsDisplayed()
            onNodeWithText("recent 100").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            onNodeWithTag("composerField").assertTextContains("local historical draft")
            native.answerDeferredDraft()
            native.emitDraft(42, null, apply = false)
            onNodeWithTag("pinnedPreview").assertDoesNotExist()
            onNodeWithTag("pinnedListOpen").assertDoesNotExist()
            val nativeQueries = native.requestsOf("searchChatMessages").filterNot { it["filter"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "searchMessagesFilterPinned" }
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
            trace.phase("live update during history")
            fun pinCalls() = native.requestsOf("searchChatMessages").count { it["filter"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "searchMessagesFilterPinned" }
            val pinsBefore = pinCalls()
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
            assertEquals(pinsBefore, pinCalls(), "historical window must not re-open the active pin session")
            assertTrue(native.requestsOf("pinChatMessage").isEmpty() && native.requestsOf("unpinChatMessage").isEmpty())
            assertEquals(1, native.requestsOf("setChatDraftMessage").size)
            onNodeWithTag("composerField").assertTextContains("local historical draft")
            assertTrue(native.requestsOf("viewMessages").isEmpty())

            // File picker result arrives after the jump. Keep the explicit selection,
            // but its separate review panel must not allow a historical-window send.
            trace.phase("late picker result")
            pickedDocument.complete(LocalDocument("synthetic-document.txt", "synthetic-document.txt",
                started = { submissions++ }, discardCopy = { discards++ }))
            waitUntil(conditionDescription = "late selected document shown as a retained draft", timeoutMillis = 8_000) {
                hasText("synthetic-document.txt") && exists("attachmentSendBatch")
            }
            onNodeWithTag("attachmentSendBatch").assertIsNotEnabled()
            assertEquals(0, submissions)
            assertEquals(0, discards)
            assertTrue(native.requestsOf("sendMessage").isEmpty())

            trace.phase("return latest")
            onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(conditionDescription = "explicit return fetched and displayed newest history", timeoutMillis = 8_000) {
                !exists("chatSearchLatest") && hasText("recent live 101")
            }
            onNodeWithText("recent live 101").assertIsDisplayed()
            onNodeWithText("needle target").assertDoesNotExist()
            waitUntil(conditionDescription = "live composer resumed", timeoutMillis = 8_000) { enabled("composerField") }
            onNodeWithTag("composerField").assertIsEnabled()
            waitUntil(conditionDescription = "active pin preview restored only after return", timeoutMillis = 8_000) { exists("pinnedPreview") }
            assertTrue(pinCalls() > pinsBefore)
            onNodeWithTag("composerField").assertTextContains("local historical draft")
            assertTrue(latestCalls() > before)
            onNodeWithText("synthetic-document.txt").assertIsDisplayed()
            trace.phase("explicit send in latest")
            onNodeWithTag("attachmentSendBatch").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "explicit submission in latest view returned its native rejection", timeoutMillis = 8_000) {
                hasText("Файл не поставлен в очередь. Можно повторить отправку или убрать его.")
            }
            val sent = native.requestsOf("sendMessage").single()
            assertEquals(42L, sent.getValue("chat_id").jsonPrimitive.long)
            assertEquals("inputMessageDocument", sent.getValue("input_message_content").jsonObject
                .getValue("@type").jsonPrimitive.content)
            assertEquals("local historical draft", sent.getValue("input_message_content").jsonObject.getValue("caption").jsonObject.getValue("text").jsonPrimitive.content)
            onNodeWithTag("composerField").assertTextContains("local historical draft")
            assertEquals(1, submissions)
            assertEquals(0, discards)
            onNodeWithTag("attachmentRemove-0").performClick()
            assertEquals(1, discards)
            trace.phase("all assertions passed")
        } finally {
            try {
                trace.phase("unmount")
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (historyOpened) waitUntil(conditionDescription = "chat closed before native fixture", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally {
                    try { native.finish() }
                    finally { trace.phase("native fixture stopped"); trace.close() }
                }
            }
        }
    }
}

/**
 * Scope the known Linux SOFTWARE RenderNode stall workaround to this
 * functional UI fixture. Real default Glass remains on Windows, and
 * the dedicated geometry/Glass/appearance tests are unchanged.
 */
private fun softwareSearchAppearance(): SearchAppearanceFixture? =
    if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
        (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)
    ) SearchAppearanceFixture() else null

private class SearchAppearanceFixture : AppearanceStore {
    private var record = "1:Dark:Material"
    val readObserved = AtomicBoolean(false)
    override fun read(): String {
        readObserved.set(true)
        return record
    }
    override fun write(record: String) { this.record = record }
}

/** Synthetic phases and bounded thread locations only; no request/message payloads. */
private class SearchPhaseTrace(diagnostics: Boolean) : AutoCloseable {
    private val began = System.nanoTime()
    private val owner = Thread.currentThread()
    private val last = AtomicReference("initial")
    private val done = CountDownLatch(1)
    private val watchdog = if (diagnostics) Thread({
        repeat(2) {
            if (done.await(45, TimeUnit.SECONDS)) return@Thread
            try {
                System.err.println("chat-search-smoke +${elapsed()}ms watchdog phase=${last.get()}")
                Thread.getAllStackTraces().entries.mapNotNull { (thread, frames) ->
                    val category = when {
                        thread === owner -> "test-owner"
                        thread.name.startsWith("AWT-EventQueue") -> "AWT-event"
                        thread.name.startsWith("DefaultDispatcher-worker") -> "default-dispatcher"
                        thread.name.startsWith("kotlinx.coroutines.DefaultExecutor") -> "coroutine-timeout"
                        thread.name.contains("Skiko", ignoreCase = true) -> "Skiko"
                        else -> null
                    } ?: return@mapNotNull null
                    Triple(category, thread.state, frames)
                }.sortedBy {
                    when (it.first) {
                        "test-owner" -> 0
                        "AWT-event" -> 1
                        "coroutine-timeout" -> 2
                        else -> 3
                    }
                }.take(12).forEach { (category, state, frames) ->
                    System.err.println("worker=$category state=$state")
                    frames.take(24).forEach { frame ->
                        System.err.println("  at ${frame.className}.${frame.methodName}(${frame.fileName ?: "unknown"}:${frame.lineNumber})")
                    }
                }
                System.err.flush()
            } catch (_: RuntimeException) {
                System.err.println("chat-search-smoke worker snapshot unavailable")
            }
        }
    }, "chat-search-smoke-watchdog").apply { isDaemon = true; start() } else null

    private fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)

    fun phase(label: String) {
        last.set(label)
        println("chat-search-smoke +${elapsed()}ms phase=$label")
        System.out.flush()
    }

    override fun close() {
        done.countDown()
        try { watchdog?.join(500) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}
