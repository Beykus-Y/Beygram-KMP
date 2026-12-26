package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ContactsAppTest {
    @Test fun headerAddressBookUsesNativeContactsAndConfirmedCrudThenOpensUnlistedChat() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 22L
            chatTitles[22L] = "Loaded chat"
            contactIds += 71L
            contactUsers[71L] = Triple("Unlisted contact", "", "+10000000071")
            chatTitles[71L] = "Unlisted private chat"
            chatHistories[71L] = mutableListOf(tdMessageBase(7, 71, tdTextContent("Unlisted private history")))
            searchContactIds += 71L
            importContactUserId = 73L
        }
        val gateway = TdGateway("fixture-contacts-ui", native, GhostModeController())
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { App(gateway, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { exists("contactsNavButton") }
            onNodeWithText("Unlisted contact").assertDoesNotExist()
            onNodeWithTag("contactsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("contactRow-71") }
            onNodeWithText("Unlisted contact").assertIsDisplayed()
            onNodeWithTag("contactsSearch").performTextInput("Unlisted")
            waitUntil(timeoutMillis = 8_000) { native.requestsOf("searchContacts").isNotEmpty() }
            onNodeWithTag("contactsSearch").performTextClearance()

            onNodeWithTag("contactsAdd").performClick()
            onNodeWithTag("contactFirstName").performTextInput("Cancelled")
            onNodeWithTag("contactPhone").performTextInput("+10000000073")
            onNodeWithTag("contactCancel").performClick()
            assertTrue(native.requestsOf("importContacts").isEmpty())

            onNodeWithTag("contactsAdd").performClick()
            onNodeWithTag("contactFirstName").performTextInput("New contact")
            onNodeWithTag("contactPhone").performTextInput("+10000000073")
            onNodeWithTag("contactSave").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("contactRow-73") }
            onNodeWithTag("contactEdit-73").performClick()
            onNodeWithTag("contactFirstName").performTextReplacement("Edited contact")
            onNodeWithTag("contactSave").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Edited contact").fetchSemanticsNodes().isNotEmpty() && !exists("contactSave")
            }
            onNodeWithTag("contactDelete-73").performClick()
            assertTrue(native.requestsOf("removeContacts").isEmpty())
            onNodeWithTag("contactDeleteConfirm").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("contactRow-73") }

            onNodeWithTag("contactRow-71").performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Unlisted private history").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Unlisted private chat").assertIsDisplayed()
            onNodeWithTag("contactsPane").assertDoesNotExist()
            assertEquals(1, native.requestsOf("importContacts").size)
            assertEquals(1, native.requestsOf("addContact").size)
            assertEquals(1, native.requestsOf("removeContacts").size)
            assertEquals(1, native.requestsOf("createPrivateChat").size)
            assertTrue(71L !in native.chatIds)
        } finally { runBlocking { gateway.shutdown() }; native.finish() }
    }
}
