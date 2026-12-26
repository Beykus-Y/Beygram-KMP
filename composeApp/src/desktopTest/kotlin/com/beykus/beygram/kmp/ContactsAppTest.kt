package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ContactsAppTest {
    @Test fun headerAddressBookUsesNativeConfirmedContactCrud() = runDesktopComposeUiTest(1280, 800) {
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
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        try {
            phase("crud mount")
            setContent { if (mounted.value) App(gateway, enableNotifications = false) }
            waitUntil(conditionDescription = "native address-book entry", timeoutMillis = 8_000) { exists("contactsNavButton") }
            onNodeWithTag("contactsNavButton").performClick()
            waitUntil(conditionDescription = "unlisted contact loaded", timeoutMillis = 8_000) { exists("contactRow-71") }
            phase("crud cancel editor")
            onNodeWithTag("contactsAdd").performClick()
            onNodeWithTag("contactFirstName").performTextInput("Cancelled")
            onNodeWithTag("contactPhone").performTextInput("+10000000073")
            onNodeWithTag("contactCancel").performClick()
            phase("cancel add")
            assertTrue(native.requestsOf("importContacts").isEmpty())

            phase("crud add editor")
            onNodeWithTag("contactsAdd").performClick()
            onNodeWithTag("contactFirstName").performTextInput("New contact")
            onNodeWithTag("contactPhone").performTextInput("+10000000073")
            onNodeWithTag("contactSave").assertIsEnabled().performClick()
            phase("confirmed add dispatched")
            waitUntil(conditionDescription = "newly imported contact can be edited", timeoutMillis = 8_000) {
                exists("contactRow-73") && enabled("contactEdit-73")
            }
            phase("crud edit editor")
            onNodeWithTag("contactEdit-73").assertIsEnabled().performClick()
            onNodeWithTag("contactFirstName").performTextReplacement("Edited contact")
            onNodeWithTag("contactSave").assertIsEnabled().performClick()
            phase("confirmed edit dispatched")
            waitUntil(conditionDescription = "edited contact refreshed and actionable", timeoutMillis = 8_000) {
                onAllNodesWithText("Edited contact").fetchSemanticsNodes().isNotEmpty() &&
                    !exists("contactSave") && enabled("contactDelete-73")
            }
            phase("crud delete confirmation")
            onNodeWithTag("contactDelete-73").assertIsEnabled().performClick()
            assertTrue(native.requestsOf("removeContacts").isEmpty())
            onNodeWithTag("contactDeleteConfirm").performClick()
            phase("confirmed delete dispatched")
            waitUntil(conditionDescription = "deleted contact gone; remaining contact actionable", timeoutMillis = 8_000) {
                !exists("contactRow-73") && enabled("contactRow-71")
            }

            phase("crud complete")
            assertEquals(1, native.requestsOf("importContacts").size)
            assertEquals(1, native.requestsOf("addContact").size)
            assertEquals(1, native.requestsOf("removeContacts").size)
            assertTrue(native.requestsOf("createPrivateChat").isEmpty())
        } finally {
            phase("crud unmount")
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally { stopFixture(gateway, native) }
            phase("crud stopped")
        }
    }

    @Test fun headerAddressBookSearchOpensUnlistedChatAndKeepsHistoryWhenSelectedAgain() = runDesktopComposeUiTest(1280, 800) {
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
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        try {
            phase("open mount")
            setContent { if (mounted.value) App(gateway, enableNotifications = false) }
            waitUntil(conditionDescription = "native address-book entry", timeoutMillis = 8_000) { exists("contactsNavButton") }
            onNodeWithText("Unlisted contact").assertDoesNotExist()
            onNodeWithTag("contactsNavButton").performClick()
            waitUntil(conditionDescription = "unlisted contact loaded", timeoutMillis = 8_000) { exists("contactRow-71") }
            onNodeWithText("Unlisted contact").assertIsDisplayed()
            phase("open search")
            onNodeWithTag("contactsSearch").performTextInput("Unlisted")
            waitUntil(conditionDescription = "native contacts search request", timeoutMillis = 8_000) { native.requestsOf("searchContacts").isNotEmpty() }
            phase("open query dispatched")
            onNodeWithTag("contactsSearch").performTextClearance()
            waitUntil(conditionDescription = "remaining contact actionable after search clearance", timeoutMillis = 8_000) { enabled("contactRow-71") }

            phase("open request")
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
            phase("open history loaded")
            val historyRequests = native.requestsOf("getChatHistory").size
            phase("open repeat pane")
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
            phase("repeat complete")
            assertEquals(2, native.requestsOf("createPrivateChat").size)
            assertEquals(historyRequests, native.requestsOf("getChatHistory").size)
        } finally {
            phase("open unmount")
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
            phase("open stopped")
        }
    }

    @Test fun identityHoldRemovesOldContactRowsAndUnsubmittedDialog() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 22L
            chatTitles[22L] = "Loaded fixture chat"
            contactIds += 71L
            contactUsers[71L] = Triple("Old contact", "", "+10000000071")
        }
        val gateway = TdGateway("fixture-contacts-identity-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, enableNotifications = false) }
            waitUntil(conditionDescription = "address book and initial identity requests ready", timeoutMillis = 8_000) {
                exists("contactsNavButton") && native.requestsOf("getMe").size >= 2 &&
                    native.requestsOf("getUserFullInfo").isNotEmpty()
            }
            onNodeWithTag("contactsNavButton").performClick()
            waitUntil(conditionDescription = "old contact row visible", timeoutMillis = 8_000) { exists("contactRow-71") }
            onNodeWithTag("contactsAdd").performClick()
            onNodeWithTag("contactFirstName").performTextInput("Unsubmitted fixture")
            onNodeWithTag("contactPhone").performTextInput("+10000000073")
            onNodeWithTag("contactSave").assertIsEnabled()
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
            native.answerDeferredGetMe()
            waitUntil(conditionDescription = "new identity confirmed and old pane gone", timeoutMillis = 8_000) {
                gateway.authEpoch.value > oldEpoch && gateway.contactIdentityVerified.value &&
                    exists("contactsNavButton") && !exists("contactsPane")
            }
            onNodeWithTag("contactsNavButton").performClick()
            waitUntil(conditionDescription = "fresh account contact displayed", timeoutMillis = 8_000) { exists("contactRow-81") }
            onNodeWithText("New account contact").assertIsDisplayed()
            onNodeWithText("Old contact").assertDoesNotExist()
            onNodeWithTag("contactFirstName").assertDoesNotExist()
            assertTrue(native.requestsOf("importContacts").isEmpty())
        } finally {
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally { stopFixture(gateway, native) }
        }
    }

    // Static phase labels only: enough to locate a stalled native/Compose step
    // in the exact synthetic test XML, never names, phone values or message text.
    private fun phase(label: String) {
        println("contacts-smoke: $label")
        System.out.flush()
    }

    private fun stopFixture(gateway: TdGateway, native: EngineTdFixture) {
        try {
            // A broken native close should fail this test, not leave the
            // entire coroutine-test scope waiting indefinitely.
            runBlocking { withTimeout(5_000) { gateway.shutdown() } }
        } finally { native.finish() }
    }
}
