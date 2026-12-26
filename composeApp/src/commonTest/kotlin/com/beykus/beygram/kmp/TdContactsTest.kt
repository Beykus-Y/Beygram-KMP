package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.contacts.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class TdContactsTest {
    @Test fun addressBookLoadsNonChatUsersSearchesAndUsesRealSingleContactRequests() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatIds += 22L
                contactIds += listOf(71L, 72L, 71L, 999L) // duplicate and one missing user are legitimate fixture cases
                contactUsers[71L] = Triple("Zeta", "", "+10000000071")
                contactUsers[72L] = Triple("Alpha", "Person", "+10000000072")
                searchContactIds += listOf(71L, 72L)
                chatTitles[71L] = "Zeta private chat"
            }
            val gateway = TdGateway("fixture-address-book", native, GhostModeController())
            try {
                login(gateway)
                val book = assertNotNull(gateway.openAddressBook())
                val entries = book.load()
                assertEquals(listOf(72L, 71L), entries.map { it.userId })
                assertEquals(listOf("Alpha Person", "Zeta"), entries.map { it.title })
                assertTrue(native.requestsOf("getChats").isEmpty(), "address book must not be a chat-list derivation")
                assertEquals(1, native.requestsOf("getContacts").size)
                assertEquals(1, native.requestsOf("getUser").count { it["user_id"]?.jsonPrimitive?.long == 71L })
                val found = book.search("Z", 5)
                assertEquals(listOf(71L, 72L), found.entries.map { it.userId })
                assertEquals(2, found.total)
                val search = native.requestsOf("searchContacts").single()
                assertEquals("Z", search.getValue("query").jsonPrimitive.content)
                assertEquals(5, search.getValue("limit").jsonPrimitive.int)

                assertFailsWith<ContactInputError> { book.add("", "", "+10000000000") }
                assertTrue(native.requestsOf("importContacts").isEmpty())
                native.importContactUserId = 73L
                book.add(" New ", " Person ", "+1 (000) 000-0073")
                val imported = native.requestsOf("importContacts").single().getValue("contacts").jsonArray.single().jsonObject
                assertEquals("+10000000073", imported.getValue("phone_number").jsonPrimitive.content)
                assertEquals("New", imported.getValue("first_name").jsonPrimitive.content)
                assertTrue(book.load().any { it.userId == 73L })
                book.update(73L, "Edited", "", "")
                val edited = native.requestsOf("addContact").single()
                assertEquals(73L, edited.getValue("user_id").jsonPrimitive.long)
                assertFalse(edited["share_phone_number"]?.jsonPrimitive?.boolean ?: false)
                assertEquals("Edited", edited.getValue("contact").jsonObject.getValue("first_name").jsonPrimitive.content)
                assertTrue(book.load().any { it.userId == 73L && it.title == "Edited" })

                val row = book.openPrivateChat(71L)
                assertEquals(ChatRow(71L, "Zeta private chat"), row)
                val open = native.requestsOf("createPrivateChat").single()
                assertEquals(71L, open.getValue("user_id").jsonPrimitive.long)
                assertFalse(open["force"]?.jsonPrimitive?.boolean ?: false)
                assertFalse(71L in native.chatIds)

                book.remove(73L)
                val removed = native.requestsOf("removeContacts").single().getValue("user_ids").jsonArray
                assertEquals(listOf(73L), removed.map { it.jsonPrimitive.long })
                assertFalse(book.load().any { it.userId == 73L })
                assertTrue(native.requestsOf("deleteChat").isEmpty())
                assertTrue(native.requestsOf("deleteChatHistory").isEmpty())
                assertTrue(native.requestsOf("blockUser").isEmpty())

                native.importContactUserId = 0L
                assertFailsWith<ContactInputError> { book.add("Missing", "", "+10000000074") }
                assertEquals(2, native.requestsOf("importContacts").size)
                assertFailsWith<ContactInputError> { book.openPrivateChat(999L) }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun cancelledAndStaleOwnerRequestsCannotPublishOrMutateNewAccount() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                contactIds += 71L
                contactUsers[71L] = Triple("Old contact", "", "+10000000071")
            }
            val gateway = TdGateway("fixture-address-book-owner", native, GhostModeController())
            try {
                login(gateway)
                val old = assertNotNull(gateway.openAddressBook())
                native.deferNextContacts = true
                val cancelled = async { old.load() }
                await { native.deferredContacts != null }
                cancelled.cancelAndJoin()
                native.answerDeferredContacts()
                assertTrue(native.requestsOf("getUser").isEmpty())
                assertTrue(old.isCurrent())

                native.deferNextContacts = true
                val stale = async { runCatching { old.load() } }
                await { native.deferredContacts != null }
                native.awaitRequest("getMe")
                val epoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                await { native.deferredGetMe != null }
                assertFalse(gateway.contactIdentityVerified.value)
                assertFalse(old.isCurrent())
                assertNull(gateway.openAddressBook())
                assertFailsWith<ContactOwnerChanged> { old.add("Old attempt", "", "+10000000072") }
                assertFailsWith<ContactOwnerChanged> { old.update(71L, "Old edit", "", "") }
                assertFailsWith<ContactOwnerChanged> { old.remove(71L) }
                assertFailsWith<ContactOwnerChanged> { old.search("Old") }
                assertFailsWith<ContactOwnerChanged> { old.openPrivateChat(71L) }
                native.answerDeferredContacts()
                assertIs<ContactOwnerChanged>(stale.await().exceptionOrNull())
                assertTrue(native.requestsOf("getUser").isEmpty())
                assertTrue(native.requestsOf("searchContacts").isEmpty())
                assertTrue(native.requestsOf("importContacts").isEmpty())
                assertTrue(native.requestsOf("addContact").isEmpty())
                assertTrue(native.requestsOf("removeContacts").isEmpty())
                assertTrue(native.requestsOf("createPrivateChat").isEmpty())

                native.contactIds.clear()
                native.contactIds += 81L
                native.contactUsers[81L] = Triple("New account entry", "", "+10000000081")
                native.answerDeferredGetMe()
                gateway.authEpoch.first { it > epoch }
                gateway.contactIdentityVerified.first { it }
                val fresh = assertNotNull(gateway.openAddressBook())
                assertEquals(listOf("New account entry"), fresh.load().map { it.title })
                assertFalse(old.isCurrent())
                assertEquals(81L, fresh.openPrivateChat(81L).id)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    private suspend fun login(gateway: TdGateway) {
        gateway.start()
        gateway.login.first { it == LoginStep.AppKeys }
        gateway.configure(123, "fixture-api-key")
        gateway.login.first { it == LoginStep.Phone }
        gateway.authenticate(LoginStep.Phone, "+10000000000")
        gateway.login.first { it == LoginStep.Code }
        gateway.authenticate(LoginStep.Code, "12345")
        gateway.login.first { it == LoginStep.Ready }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(4_000) {
        while (!condition()) delay(10)
    }
}
