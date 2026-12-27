package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.profiles.SharedMediaKind
import com.beykus.beygram.kmp.search.ChatSearchCriteria
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun EngineTdFixture.emitFormattingContent(chat: Long, id: Long, content: JsonObject) =
    emitUpdate(buildJsonObject {
        put("@type", "updateMessageContent")
        put("chat_id", chat)
        put("message_id", id)
        put("new_content", content)
    })

internal fun EngineTdFixture.emitFormattingLastMessage(chat: Long, message: JsonObject) =
    emitUpdate(buildJsonObject {
        put("@type", "updateChatLastMessage")
        put("chat_id", chat)
        put("last_message", message)
        put("positions", chatJson(chat).getValue("positions"))
    })

class PreviewConcealmentTest {
    @Test fun exactReceiptsAndBoundedOverflowKeepOldCachesConcealed() {
        val first = emptyPreviewConcealment.record(42, 100, true)
        assertTrue(first.masks(42, 100, 0))
        assertTrue(first.masks(42, 100, first.version))
        assertFalse(first.masks(43, 100, 0))
        assertFalse(first.masks(42, 101, 0))
        val revealedByNative = first.record(42, 100, false)
        assertTrue(revealedByNative.masks(42, 100, 0))
        assertFalse(revealedByNative.masks(42, 100, revealedByNative.version))
        // A held request may begin at the very receipt version later evicted.
        val atBoundary = (101L..612L).fold(first) { snapshot, id -> snapshot.record(42, id, true) }
        assertTrue(atBoundary.masks(42, 100, first.version))
        assertFalse(atBoundary.masks(999, 999, first.version + 1))
        val full = (101L..613L).fold(revealedByNative) { snapshot, id -> snapshot.record(42, id, true) }
        assertTrue(full.masks(999, 999, 0), "Forgotten receipts must fail closed for older pages")
        assertFalse(full.masks(999, 999, full.version))
        val reset = full.reset()
        assertTrue(reset.masks(42, 100, full.version))
        assertFalse(reset.masks(42, 100, reset.version))
    }

    private suspend fun barrier(fixture: EngineTdFixture, gateway: TdGateway) {
        val next = if (gateway.connectionState.value == TdConnectionStatus.Ready)
            TdConnectionStatus.Connecting else TdConnectionStatus.Ready
        fixture.emitConnectionState(if (next == TdConnectionStatus.Ready) "connectionStateReady" else "connectionStateConnecting")
        withTimeout(3_000) { gateway.connectionState.first { it == next } }
    }

    @Test fun nativeHeldSearchAndCachedLastPreviewCannotResurrectConcealedText() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val raw = "https://old.invalid/secret"
            val old = tdMessageBase(100, 42, formattingTextContent(raw, listOf(
                formattingEntity(0, raw.length, "textEntityTypeUrl"),
            )))
            val other = tdMessageBase(101, 43, tdTextContent("Unrelated preview"))
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 43L)
                chatTitles[42] = "Preview chat"
                chatTitles[43] = "Other chat"
                chatHistories[42] = mutableListOf(old)
                chatHistories[43] = mutableListOf(other)
                chatSearchPages[Triple(42L, "needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(old), 99)
                chatSearchPages[Triple(42L, "", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(old), 99)
                musicSearchPages["needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(old), "next")
            }
            val gateway = TdGateway("fixture-preview-concealment", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.replyOwner.first { it == 99L }
                gateway.loadMoreMainChats(50).getOrThrow()
                native.emitFormattingLastMessage(42, old)
                native.emitFormattingLastMessage(43, other)
                val before = gateway.activeChats.first { rows ->
                    rows.any { it.id == 42L && it.lastMessage == raw } &&
                        rows.any { it.id == 43L && it.lastMessage == "Unrelated preview" }
                }
                val session = assertNotNull(gateway.openChatSearch(42))
                assertEquals(raw, session.search(ChatSearchCriteria("needle")).hits.single().text)
                assertEquals(raw, gateway.searchGlobalMessages("needle").getOrThrow().messages.single().text)
                assertEquals(raw, gateway.profiles().sharedMedia(42, SharedMediaKind.Links).items.single().url)

                native.deferNextChatSearch = true
                val heldScoped = async { runCatching { session.search(ChatSearchCriteria("needle")) } }
                withTimeout(4_000) { while (native.deferredChatSearch == null) delay(10) }
                native.deferredGetChatIds += 42L
                val heldGlobal = async { gateway.searchGlobalMessages("needle", filter = GlobalSearchFilter()) }
                native.awaitDeferredGetChat(42)
                val concealed = formattingTextContent(raw, listOf(
                    formattingEntity(0, raw.length, "textEntityTypeUrl"),
                    formattingEntity(0, raw.length, "textEntityTypeSpoiler"),
                ))
                native.chatHistories[42] = mutableListOf(tdMessageBase(100, 42, concealed))
                native.emitFormattingContent(42, 100, concealed)
                barrier(native, gateway)
                native.answerDeferredChatSearch()
                native.answerDeferredGetChat(42)
                assertIs<SearchPreviewChanged>(heldScoped.await().exceptionOrNull())
                assertIs<SearchPreviewChanged>(heldGlobal.await().exceptionOrNull())

                val after = gateway.activeChats.first { rows ->
                    rows.any { it.id == 42L && it.lastMessage != raw && it.lastMessage.isNotBlank() }
                }
                val first = after.single { it.id == 42L }
                assertFalse(first.lastMessage.contains(raw))
                assertEquals(before.single { it.id == 42L }.order, first.order)
                assertEquals(before.single { it.id == 42L }.unreadCount, first.unreadCount)
                val unaffected = after.single { it.id == 43L }
                assertEquals("Unrelated preview", unaffected.lastMessage)
                assertEquals(before.single { it.id == 43L }.order, unaffected.order)
                assertEquals(before.single { it.id == 43L }.unreadCount, unaffected.unreadCount)

                // Deliberately retain stale native page fixture data even after
                // the receipt: a currently concealed key cannot surface its
                // former raw snippet/URL, and native continuations stay intact.
                val freshScoped = session.search(ChatSearchCriteria("needle"))
                assertEquals(CONCEALED_MESSAGE_TEXT, freshScoped.hits.single().text)
                assertEquals(99L, freshScoped.nextFromMessageId)
                val freshGlobal = gateway.searchGlobalMessages("needle").getOrThrow()
                assertEquals(CONCEALED_MESSAGE_TEXT, freshGlobal.messages.single().text)
                assertEquals("next", freshGlobal.nextOffset)
                val freshProfile = gateway.profiles().sharedMedia(42, SharedMediaKind.Links)
                assertEquals(CONCEALED_MESSAGE_TEXT, freshProfile.items.single().title)
                assertNull(freshProfile.items.single().url)
                assertEquals(99L, freshProfile.nextFromMessageId)
                assertTrue(native.requestsOf("downloadFile").isEmpty())
                assertTrue(native.requestsOf("sendMessage").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
