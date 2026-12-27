package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.contacts.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactsAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactChatListOpensAddressBookAndNavigatesToNonloadedPrivateChat(): Unit = with(compose) {
        val gateway = MobileContactsFixture()
        setContent { App(gateway, enableNotifications = false) }
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("contactsNavButton").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Contact not in chats").assertDoesNotExist()
        onNodeWithTag("contactsNavButton").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("contactRow-71").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("contactRow-71").assertIsDisplayed()
        onNodeWithTag("contactsNavButton").assertIsSelected()
        onNodeWithTag("compactChatsTab").performClick()
        onNodeWithTag("contactsPane").assertDoesNotExist()
        onNodeWithTag("compactChatsTab").assertIsSelected()
        onNodeWithTag("contactsNavButton").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("contactRow-71").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("contactRow-71").assertIsDisplayed()
        onNodeWithTag("contactsAdd").performClick()
        onNodeWithTag("contactFirstName").performTextInput("Cancelled")
        onNodeWithTag("contactPhone").performTextInput("+10000000073")
        onNodeWithTag("contactCancel").performClick()
        runOnIdle { assertEquals(0, gateway.imports) }
        onNodeWithTag("contactRow-71").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Private history fixture").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Contact private chat").assertIsDisplayed()
        onNodeWithTag("contactsPane").assertDoesNotExist()
        runOnIdle { assertEquals(listOf(71L), gateway.openedUsers) }
        onNodeWithTag("chatBackButton").performClick()
        onNodeWithTag("contactsNavButton").assertIsDisplayed()
    }
}

private class MobileContactsFixture : Telegram, ContactDirectoryGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val contactIdentityVerified = MutableStateFlow(true)
    override val contactOwnerRevision = MutableStateFlow(1L)
    val openedUsers = mutableListOf<Long>()
    var imports = 0
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(22, "Loaded chat fixture"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(TextRow(7, "Private history fixture", false))
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun openAddressBook(): ContactAddressBook = object : ContactAddressBook {
        override fun isCurrent() = contactIdentityVerified.value
        override suspend fun load() = listOf(ContactEntry(71, "Contact not in chats", "", "Fixture", "", ""))
        override suspend fun search(query: String, limit: Int) = ContactSearchPage(load(), 1)
        override suspend fun add(firstName: String, lastName: String, phone: String) { imports++ }
        override suspend fun update(userId: Long, firstName: String, lastName: String, phone: String) = error("Not used")
        override suspend fun remove(userId: Long) = error("Not used")
        override suspend fun openPrivateChat(userId: Long): ChatRow {
            openedUsers += userId
            return ChatRow(userId, "Contact private chat")
        }
    }
}
