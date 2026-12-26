package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ContactsAppTest {
    @Test fun headerAddressBookUsesNativeConfirmedContactCrud() = traceContactTest("crud") { trace ->
        runDesktopComposeUiTest(1280, 800) {
            trace.phase("Compose test body entered")
            val native = EngineTdFixture(autoReadyOnStart = true).apply {
                chatIds += 22L
                chatTitles[22L] = "Loaded chat"
                contactIds += 71L
                contactUsers[71L] = Triple("Unlisted contact", "", "+10000000071")
                chatTitles[71L] = "Unlisted private chat"
                importContactUserId = 73L
            }
            val gateway = TdGateway("fixture-contacts-crud-ui", native, GhostModeController())
            val mounted = mutableStateOf(true)
            val appearance = softwareContactsAppearance()
            fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            try {
                trace.phase("crud mount")
                setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
                waitUntil(conditionDescription = "native address-book entry", timeoutMillis = 8_000) { exists("contactsNavButton") }
                assertTrue(appearance == null || appearance.readObserved.get())
                if (appearance != null) {
                    // Verify the real supported style in the app, not an injected
                    // mock theme or disabled renderer.
                    onNodeWithContentDescription("Оформление").performClick()
                    onNodeWithTag("appearanceStyleMaterial").assertIsSelected()
                    onNodeWithText("Готово").performClick()
                    trace.phase("software Material style selected")
                }
                onNodeWithTag("contactsNavButton").performClick()
                waitUntil(conditionDescription = "unlisted contact loaded", timeoutMillis = 8_000) { exists("contactRow-71") }
                trace.phase("crud cancel editor")
                onNodeWithTag("contactsAdd").performClick()
                onNodeWithTag("contactFirstName").performTextInput("Cancelled")
                onNodeWithTag("contactPhone").performTextInput("+10000000073")
                onNodeWithTag("contactCancel").performClick()
                trace.phase("cancel add")
                assertTrue(native.requestsOf("importContacts").isEmpty())

                trace.phase("crud add editor")
                onNodeWithTag("contactsAdd").performClick()
                onNodeWithTag("contactFirstName").performTextInput("New contact")
                onNodeWithTag("contactPhone").performTextInput("+10000000073")
                onNodeWithTag("contactSave").assertIsEnabled().performClick()
                trace.phase("confirmed add dispatched")
                waitUntil(conditionDescription = "newly imported contact can be edited", timeoutMillis = 8_000) {
                    exists("contactRow-73") && enabled("contactEdit-73")
                }
                trace.phase("crud edit editor")
                onNodeWithTag("contactEdit-73").assertIsEnabled().performClick()
                onNodeWithTag("contactFirstName").performTextReplacement("Edited contact")
                onNodeWithTag("contactSave").assertIsEnabled().performClick()
                trace.phase("confirmed edit dispatched")
                waitUntil(conditionDescription = "edited contact refreshed and actionable", timeoutMillis = 8_000) {
                    onAllNodesWithText("Edited contact").fetchSemanticsNodes().isNotEmpty() &&
                        !exists("contactSave") && enabled("contactDelete-73")
                }
                trace.phase("crud delete confirmation")
                onNodeWithTag("contactDelete-73").assertIsEnabled().performClick()
                assertTrue(native.requestsOf("removeContacts").isEmpty())
                onNodeWithTag("contactDeleteConfirm").performClick()
                trace.phase("confirmed delete dispatched")
                waitUntil(conditionDescription = "deleted contact gone; remaining contact actionable", timeoutMillis = 8_000) {
                    !exists("contactRow-73") && enabled("contactRow-71")
                }

                trace.phase("crud complete")
                assertEquals(1, native.requestsOf("importContacts").size)
                assertEquals(1, native.requestsOf("addContact").size)
                assertEquals(1, native.requestsOf("removeContacts").size)
                assertTrue(native.requestsOf("createPrivateChat").isEmpty())
                trace.phase("crud all assertions passed")
            } finally {
                trace.phase("crud unmount")
                try {
                    runOnIdle { mounted.value = false }
                    waitForIdle()
                } finally { stopFixture(gateway, native) }
                trace.phase("crud stopped")
            }
        }
    }

    @Test fun headerAddressBookSearchOpensUnlistedChatAndKeepsHistoryWhenSelectedAgain() = traceContactTest("open-repeat") { trace ->
        runDesktopComposeUiTest(1280, 800) {
            trace.phase("Compose test body entered")
            val native = EngineTdFixture(autoReadyOnStart = true).apply {
                chatIds += 22L
                chatTitles[22L] = "Loaded chat"
                contactIds += 71L
                contactUsers[71L] = Triple("Unlisted contact", "", "+10000000071")
                chatTitles[71L] = "Unlisted private chat"
                chatHistories[71L] = mutableListOf(tdMessageBase(7, 71, tdTextContent("Unlisted private history")))
                searchContactIds += 71L
            }
            val gateway = TdGateway("fixture-contacts-ui", native, GhostModeController())
            val mounted = mutableStateOf(true)
            val appearance = softwareContactsAppearance()
            fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            try {
                trace.phase("open mount")
                setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
                waitUntil(conditionDescription = "native address-book entry", timeoutMillis = 8_000) { exists("contactsNavButton") }
                assertTrue(appearance == null || appearance.readObserved.get())
                if (appearance != null) trace.phase("software Material fixture read")
                onNodeWithText("Unlisted contact").assertDoesNotExist()
                onNodeWithTag("contactsNavButton").performClick()
                waitUntil(conditionDescription = "unlisted contact loaded", timeoutMillis = 8_000) { exists("contactRow-71") }
                onNodeWithText("Unlisted contact").assertIsDisplayed()
                trace.phase("open search")
                onNodeWithTag("contactsSearch").performTextInput("Unlisted")
                waitUntil(conditionDescription = "native contacts search request", timeoutMillis = 8_000) { native.requestsOf("searchContacts").isNotEmpty() }
                trace.phase("open query dispatched")
                onNodeWithTag("contactsSearch").performTextClearance()
                waitUntil(conditionDescription = "remaining contact actionable after search clearance", timeoutMillis = 8_000) { enabled("contactRow-71") }

                trace.phase("open request")
                onNodeWithTag("contactRow-71").assertIsEnabled().performClick()
                waitUntil(conditionDescription = "unlisted private chat native history visible", timeoutMillis = 8_000) {
                    onAllNodesWithText("Unlisted private history").fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithText("Unlisted private chat").assertIsDisplayed()
                onNodeWithTag("contactsPane").assertDoesNotExist()
                assertEquals(1, native.requestsOf("createPrivateChat").size)
                assertTrue(native.requestsOf("openChat").isNotEmpty())
                assertTrue(71L !in native.chatIds)

                // Reopen contacts in the split desktop layout and select the same
                // private chat again. It must keep its selected history, not blank it.
                trace.phase("open history loaded")
                val historyRequests = native.requestsOf("getChatHistory").size
                trace.phase("open repeat pane")
                onNodeWithTag("contactsNavButton").performClick()
                waitUntil(conditionDescription = "same contact actionable again", timeoutMillis = 8_000) {
                    enabled("contactRow-71")
                }
                onNodeWithTag("contactRow-71").performClick()
                waitUntil(conditionDescription = "second contact selection closes the pane", timeoutMillis = 8_000) {
                    !exists("contactsPane")
                }
                onNodeWithText("Unlisted private history").assertIsDisplayed()
                onNodeWithText("Unlisted private chat").assertIsDisplayed()
                trace.phase("repeat complete")
                assertEquals(2, native.requestsOf("createPrivateChat").size)
                assertEquals(historyRequests, native.requestsOf("getChatHistory").size)
                trace.phase("open all assertions passed")
            } finally {
                trace.phase("open unmount")
                try {
                    // App's selected-chat effect calls CloseChat during cancellation.
                    // Dispose it while the emulated TDLib can still answer that RPC,
                    // rather than shutting down the client underneath the effect.
                    val opened = native.requestsOf("openChat").size
                    runOnIdle { mounted.value = false }
                    if (opened > 0) {
                        waitUntil(conditionDescription = "unmounted App closed native chat before fixture shutdown", timeoutMillis = 8_000) {
                            native.requestsOf("closeChat").size >= opened
                        }
                    }
                    waitForIdle()
                } finally { stopFixture(gateway, native) }
                trace.phase("open stopped")
            }
        }
    }

    @Test fun identityHoldRemovesOldContactRowsAndUnsubmittedDialog() = traceContactTest("identity-hold") { trace ->
        runDesktopComposeUiTest(1280, 800) {
            trace.phase("Compose test body entered")
            val native = EngineTdFixture(autoReadyOnStart = true).apply {
                chatIds += 22L
                chatTitles[22L] = "Loaded fixture chat"
                contactIds += 71L
                contactUsers[71L] = Triple("Old contact", "", "+10000000071")
            }
            val gateway = TdGateway("fixture-contacts-identity-ui", native, GhostModeController())
            val mounted = mutableStateOf(true)
            val appearance = softwareContactsAppearance()
            fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            try {
                trace.phase("identity mount")
                setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
                waitUntil(conditionDescription = "address book and initial identity requests ready", timeoutMillis = 8_000) {
                    exists("contactsNavButton") && native.requestsOf("getMe").size >= 2 &&
                        native.requestsOf("getUserFullInfo").isNotEmpty()
                }
                assertTrue(appearance == null || appearance.readObserved.get())
                if (appearance != null) trace.phase("software Material fixture read")
                trace.phase("identity open address book")
                onNodeWithTag("contactsNavButton").performClick()
                waitUntil(conditionDescription = "old contact row visible", timeoutMillis = 8_000) { exists("contactRow-71") }
                onNodeWithTag("contactsAdd").performClick()
                onNodeWithTag("contactFirstName").performTextInput("Unsubmitted fixture")
                onNodeWithTag("contactPhone").performTextInput("+10000000073")
                onNodeWithTag("contactSave").assertIsEnabled()
                trace.phase("identity old editor ready")
                val oldEpoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                waitUntil(conditionDescription = "changed identity probe held", timeoutMillis = 8_000) {
                    native.deferredGetMe != null && !gateway.contactIdentityVerified.value
                }
                waitUntil(conditionDescription = "old row and editor removed during hold", timeoutMillis = 8_000) {
                    !exists("contactRow-71") && !exists("contactFirstName") && !exists("contactSave")
                }
                onNodeWithText("Old contact").assertDoesNotExist()
                assertTrue(native.requestsOf("importContacts").isEmpty())

                native.contactIds.clear()
                native.contactIds += 81L
                native.contactUsers[81L] = Triple("New account contact", "", "+10000000081")
                trace.phase("identity release held native probe")
                native.answerDeferredGetMe()
                waitUntil(conditionDescription = "new identity confirmed and old pane gone", timeoutMillis = 8_000) {
                    gateway.authEpoch.value > oldEpoch && gateway.contactIdentityVerified.value &&
                        exists("contactsNavButton") && !exists("contactsPane")
                }
                trace.phase("identity open fresh pane")
                onNodeWithTag("contactsNavButton").performClick()
                waitUntil(conditionDescription = "fresh account contact displayed", timeoutMillis = 8_000) { exists("contactRow-81") }
                onNodeWithText("New account contact").assertIsDisplayed()
                onNodeWithText("Old contact").assertDoesNotExist()
                onNodeWithTag("contactFirstName").assertDoesNotExist()
                assertTrue(native.requestsOf("importContacts").isEmpty())
                trace.phase("identity all assertions passed")
            } finally {
                trace.phase("identity unmount")
                try {
                    runOnIdle { mounted.value = false }
                    waitForIdle()
                } finally { stopFixture(gateway, native) }
                trace.phase("identity stopped")
            }
        }
    }

    private fun stopFixture(gateway: TdGateway, native: EngineTdFixture) {
        try {
            // A broken native close should fail this test, not leave the
            // entire coroutine-test scope waiting indefinitely.
            runBlocking { withTimeout(5_000) { gateway.shutdown() } }
        } finally { native.finish() }
    }
}

/**
 * Functional contact tests do not exercise the default Liquid Glass backdrop.
 * Exact Linux SOFTWARE runner dumps showed minutes in Skiko RenderNode drawing
 * while native TDLib workers were parked. Select an ordinary user-supported
 * Material style only on that software renderer. Windows retains the default
 * style, and product appearance + dedicated glass rendering tests are untouched.
 */
private fun softwareContactsAppearance(): ContactAppearanceFixture? =
    if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
        (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)
    ) ContactAppearanceFixture() else null

private class ContactAppearanceFixture : AppearanceStore {
    private var record = "1:Dark:Material"
    val readObserved = AtomicBoolean(false)
    override fun read(): String {
        readObserved.set(true)
        return record
    }
    override fun write(record: String) { this.record = record }
}

/** Observe the synthetic test runner, not application data. No timeout or test scheduler changes. */
private fun traceContactTest(scenario: String, run: (ContactsPhaseTrace) -> Unit) {
    val trace = ContactsPhaseTrace(scenario)
    try {
        trace.phase("Compose framework entered")
        run(trace)
    } finally {
        try { trace.phase("Compose framework exited") }
        finally { trace.close() }
    }
}

private class ContactsPhaseTrace(private val scenario: String) : AutoCloseable {
    private val began = System.nanoTime()
    private val owner = Thread.currentThread()
    private val last = AtomicReference("initial")
    private val done = CountDownLatch(1)
    // Only the explicit Linux CI diagnostic enables bounded worker snapshots.
    // The test itself and all system/default coroutine deadlines are unchanged.
    private val watchdog = if (System.getenv("BEYGRAM_CONTACTS_DIAGNOSTICS") == "1") {
        Thread({
            var remaining = 2
            while (remaining > 0 && !done.await(45, TimeUnit.SECONDS)) {
                dumpWorkers()
                remaining--
            }
        }, "contacts-smoke-watchdog").apply { isDaemon = true; start() }
    } else null

    private fun elapsedMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)

    fun phase(label: String) {
        last.set(label)
        println("contacts-smoke[$scenario] +${elapsedMs()}ms phase=$label")
        System.out.flush()
    }

    private fun category(thread: Thread): String? = when {
        thread === owner -> "test-owner"
        thread.name.startsWith("AWT-EventQueue") -> "AWT-event"
        thread.name.startsWith("DefaultDispatcher-worker") -> "default-dispatcher"
        thread.name.startsWith("kotlinx.coroutines.DefaultExecutor") -> "coroutine-timeout"
        thread.name.contains("Skiko", ignoreCase = true) -> "Skiko"
        thread.name.contains("Compose", ignoreCase = true) -> "Compose"
        thread.name == "Test worker" -> "test-worker"
        else -> null
    }

    private fun dumpWorkers() {
        try {
            val all = Thread.getAllStackTraces()
            val workers = all.entries.mapNotNull { entry ->
                category(entry.key)?.let { label -> Triple(label, entry.key.state, entry.value) }
            }.sortedWith(compareBy<Triple<String, Thread.State, Array<StackTraceElement>>> {
                when (it.first) {
                    "test-owner" -> 0
                    "AWT-event" -> 1
                    "coroutine-timeout" -> 2
                    "test-worker" -> 3
                    else -> 4
                }
            }.thenBy { it.first }).take(12)
            System.err.println("contacts-smoke[$scenario] +${elapsedMs()}ms watchdog phase=${last.get()}")
            for ((label, state, frames) in workers) {
                // Static categories and code locations only: no thread-name
                // payloads, arguments, local variables, fixture IDs or message data.
                System.err.println("worker=$label state=$state")
                frames.take(24).forEach { frame ->
                    System.err.println("  at ${frame.className}.${frame.methodName}(${frame.fileName ?: "unknown"}:${frame.lineNumber})")
                }
            }
            System.err.flush()
        } catch (_: RuntimeException) {
            System.err.println("contacts-smoke[$scenario] worker snapshot unavailable")
        }
    }

    override fun close() {
        done.countDown()
        try { watchdog?.join(500) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }
}
