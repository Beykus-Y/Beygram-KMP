package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.search.*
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

class TdChatSearchTest {
    @Test fun scopedNativeQueryFiltersCursorAndLoadsActualWindowWithoutForeignRows() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Selected chat"
                val target = tdMessageBase(20, 42, tdTextContent("needle target"))
                val older = tdMessageBase(19, 42, tdTextContent("older context"))
                val newer = tdMessageBase(21, 42, tdTextContent("newer context"))
                val foreign = tdMessageBase(22, 43, tdTextContent("foreign message"))
                chatHistories[42] = mutableListOf(older, target, newer, foreign)
                chatSearchPages[Triple(42L, "needle", 0L)] = EngineTdFixture.ChatSearchFixturePage(
                    listOf(target, foreign, target), 20, total = 2)
                chatSearchPages[Triple(42L, "needle", 20L)] = EngineTdFixture.ChatSearchFixturePage(
                    listOf(foreign), 19, total = 2)
                chatSearchPages[Triple(42L, "", 0L)] = EngineTdFixture.ChatSearchFixturePage(
                    listOf(tdVoiceMessageJson(25, 42)), 0)
            }
            val gateway = TdGateway("fixture-chat-search", native, GhostModeController())
            try {
                login(gateway)
                val session = assertNotNull(gateway.openChatSearch(42))
                assertEquals(42L, session.chatId)
                assertTrue(session.search(ChatSearchCriteria()).hits.isEmpty())
                assertTrue(native.requestsOf("searchChatMessages").isEmpty())
                val first = session.search(ChatSearchCriteria(" needle "))
                assertEquals(listOf(20L), first.hits.map { it.messageId })
                assertEquals("needle target", first.hits.single().text)
                assertEquals(20L, first.nextFromMessageId)
                val initial = native.requestsOf("searchChatMessages").single()
                assertEquals(42L, initial.getValue("chat_id").jsonPrimitive.long)
                assertEquals("needle", initial.getValue("query").jsonPrimitive.content)
                assertEquals(50, initial.getValue("limit").jsonPrimitive.int)
                assertEquals(0, initial["offset"]?.jsonPrimitive?.int ?: 0)
                val emptyPage = session.search(ChatSearchCriteria("needle"), first.nextFromMessageId)
                assertTrue(emptyPage.hits.isEmpty())
                assertEquals(19L, emptyPage.nextFromMessageId, "filtered pages preserve the native cursor")
                assertEquals(20L, native.requestsOf("searchChatMessages")[1].getValue("from_message_id").jsonPrimitive.long)
                assertEquals(0L, nextChatSearchCursor(20, 20, emptySet()))
                assertEquals(0L, nextChatSearchCursor(19, 20, setOf(20L)))

                val voice = session.search(ChatSearchCriteria(kind = ChatSearchKind.Voice))
                assertEquals(listOf(25L), voice.hits.map { it.messageId })
                val filter = native.requestsOf("searchChatMessages").last().getValue("filter").jsonObject
                assertEquals("searchMessagesFilterVoiceNote", filter.getValue("@type").jsonPrimitive.content)
                assertTrue(native.requestsOf("searchMessages").isEmpty())

                val window = assertNotNull(session.window(20))
                assertEquals(42L, window.chatId)
                assertEquals(20L, window.targetId)
                assertEquals(listOf(19L, 20L, 21L), window.page.rows.map { it.id })
                val history = native.requestsOf("getChatHistory").single()
                assertEquals(42L, history.getValue("chat_id").jsonPrimitive.long)
                assertEquals(20L, history.getValue("from_message_id").jsonPrimitive.long)
                assertEquals(-15, history.getValue("offset").jsonPrimitive.int)
                assertEquals(40, history.getValue("limit").jsonPrimitive.int)
                assertFalse(history["only_local"]?.jsonPrimitive?.boolean ?: false)
                val target = native.requestsOf("getMessage").single()
                assertEquals(42L, target.getValue("chat_id").jsonPrimitive.long)
                assertEquals(20L, target.getValue("message_id").jsonPrimitive.long)
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                native.removeHistoryMessage(42, 20)
                assertNull(session.window(20), "a deleted/unavailable target cannot masquerade as an adjacent one")
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun searchContextOlderAndEditedRowsNeverIssueMusicAuthorityForEligibleAudio() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            fun audio(id: Long, fileId: Int, title: String): JsonObject = tdMessageBase(id, 42, buildJsonObject {
                put("@type", "messageAudio")
                put("audio", buildJsonObject {
                    put("@type", "audio")
                    put("duration", 4)
                    put("title", title)
                    put("performer", "Fixture")
                    put("file_name", "tone.wav")
                    put("mime_type", "audio/wav")
                    put("audio", tdFileJson(fileId, size = 100))
                })
                put("caption", tdFormattedText())
            })
            val native = EngineTdFixture().apply {
                chatHistories[42] = mutableListOf(audio(10L, 26, "Older synthetic tone"), audio(20L, 27, "Synthetic tone"))
            }
            val gateway = TdGateway("fixture-chat-search-audio", native, GhostModeController())
            try {
                login(gateway)
                val music = gateway.telegramMusicGateway
                assertNotNull(gateway.verifiedDocumentOwner.first { it != null })
                val identity = if (music.supported) assertNotNull(music.identity.first { it != null }) else {
                    assertNull(music.currentIdentity())
                    null
                }
                fun assertHistorical(live: ChatMediaRef, historical: ChatMediaRef) {
                    assertEquals(ChatMediaKind.Audio, live.kind)
                    assertEquals(live.fileId, historical.fileId)
                    assertEquals(live.messageId, historical.messageId)
                    assertEquals(live.canDownload, historical.canDownload)
                    assertNull(historical.musicProbe)
                    if (identity != null) {
                        assertEquals(identity.probe, live.musicProbe)
                        assertTrue(music.validClick(identity, live.workspaceRef()))
                        assertFalse(music.validClick(identity, historical.workspaceRef()))
                    } else assertNull(music.currentIdentity())
                }
                val session = assertNotNull(gateway.openChatSearch(42))
                val latest = assertNotNull(gateway.timelineRow(42, 20)?.media?.file)
                val initial = assertNotNull(session.window(20)?.page?.rows?.single { it.id == 20L }?.media?.file)
                assertHistorical(latest, initial)
                assertTrue(session.supportsHistoricalPaging)
                val olderLive = assertNotNull(gateway.olderHistoryPage(42, 15).rows.single { it.id == 10L }.media?.file)
                val older = assertNotNull(session.olderPage(15).rows.single { it.id == 10L }.media?.file)
                assertHistorical(olderLive, older)
                val edited = audio(20L, 28, "Edited synthetic tone")
                native.chatHistories[42] = mutableListOf(audio(10L, 26, "Older synthetic tone"), edited)
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateMessageContent"); put("chat_id", 42L); put("message_id", 20L)
                    put("new_content", edited.getValue("content"))
                })
                native.emitConnectionState("connectionStateConnecting")
                gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                val editedLive = assertNotNull(gateway.timelineRow(42, 20)?.media?.file)
                val editedHistorical = assertNotNull(session.refreshRow(20)?.media?.file)
                assertEquals(28, editedHistorical.fileId)
                assertHistorical(editedLive, editedHistorical)
                assertTrue(native.requestsOf("downloadFile").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun protectedAndSecretContextNeverIssuesDownloadableMedia() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                chatProtected += 42L
                chatSecret += 43L
                for (id in listOf(42L, 43L)) {
                    chatHistories[id] = mutableListOf(tdPhotoMessageJson(20, id, fileId = 27))
                    chatSearchPages[Triple(id, "", 0L)] = EngineTdFixture.ChatSearchFixturePage(chatHistories.getValue(id), 0)
                }
            }
            val gateway = TdGateway("fixture-chat-search-protection", native, GhostModeController())
            try {
                login(gateway)
                for (id in listOf(42L, 43L)) {
                    val session = assertNotNull(gateway.openChatSearch(id))
                    assertEquals(20L, session.search(ChatSearchCriteria(kind = ChatSearchKind.Media)).hits.single().messageId)
                    val row = assertNotNull(session.window(20)).page.rows.single()
                    val older = session.olderPage(21L).rows.single { it.id == 20L }
                    val edited = assertNotNull(session.refreshRow(20L))
                    for (projected in listOf(row, older, edited)) {
                        val media = assertNotNull(projected.media)
                        assertEquals(ChatMediaKind.Photo, media.kind)
                        assertFalse(assertNotNull(media.file).canDownload)
                        assertFalse(assertNotNull(media.thumbnail).canDownload)
                    }
                }
                assertTrue(native.requestsOf("downloadFile").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun cancelledSearchAndHeldIdentityRejectOldSearchAndContext() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture().apply {
                val msg = tdMessageBase(20, 42, tdTextContent("old account"))
                chatHistories[42] = mutableListOf(msg)
                chatSearchPages[Triple(42L, "old", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(msg), 0)
            }
            val gateway = TdGateway("fixture-chat-search-owner", native, GhostModeController())
            try {
                login(gateway)
                native.awaitRequest("getMe")
                val old = assertNotNull(gateway.openChatSearch(42))
                native.deferNextChatSearch = true
                val cancelled = async { old.search(ChatSearchCriteria("old")) }
                await { native.deferredChatSearch != null }
                cancelled.cancelAndJoin()
                native.answerDeferredChatSearch()
                assertTrue(cancelled.isCancelled)

                native.deferNextChatSearch = true
                val staleSearch = async { runCatching { old.search(ChatSearchCriteria("old")) } }
                await { native.deferredChatSearch != null }
                native.deferNextContextHistory = true
                val staleContext = async { runCatching { old.window(20) } }
                await { native.deferredContextHistory != null }
                val epoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                await { native.deferredGetMe != null }
                assertFalse(old.isCurrent())
                assertNull(gateway.openChatSearch(42))
                assertFailsWith<ChatSearchOwnerChanged> { old.search(ChatSearchCriteria("late query")) }
                assertFailsWith<ChatSearchOwnerChanged> { old.window(20) }
                assertFailsWith<ChatSearchOwnerChanged> { old.olderPage(20) }
                assertFailsWith<ChatSearchOwnerChanged> { old.refreshRow(20) }
                assertEquals(2, native.requestsOf("searchChatMessages").size)
                assertEquals(1, native.requestsOf("getChatHistory").size)
                native.answerDeferredChatSearch()
                native.answerDeferredContextHistory()
                assertIs<ChatSearchOwnerChanged>(staleSearch.await().exceptionOrNull())
                assertIs<ChatSearchOwnerChanged>(staleContext.await().exceptionOrNull())
                assertTrue(native.requestsOf("getMessage").isEmpty())

                val freshMessage = tdMessageBase(30, 42, tdTextContent("new account"))
                native.chatHistories[42] = mutableListOf(freshMessage)
                native.chatSearchPages[Triple(42L, "new", 0L)] = EngineTdFixture.ChatSearchFixturePage(listOf(freshMessage), 0)
                native.answerDeferredGetMe()
                gateway.authEpoch.first { it > epoch }
                gateway.chatSearchIdentityVerified.first { it }
                val fresh = assertNotNull(gateway.openChatSearch(42))
                assertEquals("new account", fresh.search(ChatSearchCriteria("new")).hits.single().text)
                assertEquals(30L, assertNotNull(fresh.window(30)).targetId)
                assertFalse(old.isCurrent())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun timelineReplacesDistantContextAndRetainsDeletionGuardsOnReturn() {
        val timeline = ChatTimeline()
        timeline.refresh(listOf(TextRow(100, "latest", false), TextRow(101, "latest next", false)))
        val oldEdit = assertNotNull(timeline.beginEdit(100, 8))
        timeline.remove(listOf(18))
        val window = HistoryPage(listOf(TextRow(18, "deleted", false), TextRow(19, "before", false),
            TextRow(20, "target", false), TextRow(21, "after", false)))
        assertTrue(timeline.replaceWindow(window, 20))
        timeline.completeEdit(100, oldEdit, TextRow(100, "late edit from newest window", false, contentRevision = 8))
        assertEquals(listOf(19L, 20L, 21L), timeline.rows.map { it.id })
        assertFalse(timeline.replaceWindow(window, 18))
        assertEquals(listOf(19L, 20L, 21L), timeline.rows.map { it.id })
        assertNotNull(timeline.beginEdit(20, 9))
        assertFalse(timeline.replaceWindow(window, 20), "stale target under pending edit cannot erase current window")
        assertEquals(listOf(19L, 20L, 21L), timeline.rows.map { it.id })
        timeline.resetWindow()
        timeline.refresh(listOf(TextRow(100, "latest", false, contentRevision = 8), TextRow(101, "latest next", false)))
        assertEquals(listOf(100L, 101L), timeline.rows.map { it.id })
    }

    @Test fun historicalDispatchGuardRechecksAfterFileSubmissionCallbackBeforeNativeSend() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val native = EngineTdFixture()
            val gateway = TdGateway("fixture-search-document-dispatch", native, GhostModeController())
            try {
                login(gateway)
                assertNotNull(gateway.verifiedDocumentOwner.first { it != null })
                val epoch = gateway.authEpoch.value
                var latest = true
                var marked = 0
                var rejected = 0
                val delayed = LocalDocument("/fixture/history-guard.txt", "history-guard.txt",
                    started = { marked++; latest = false }, rejected = { rejected++ })
                assertFailsWith<DocumentNotQueuedException> {
                    gateway.sendDocument(42L, delayed, epoch) { latest }
                }
                // Owner is still valid; the temporary view hold, not an account
                // failure, must stop actual native dispatch after reservation/mark.
                assertEquals(1, marked)
                assertEquals(1, rejected)
                assertEquals(epoch, gateway.authEpoch.value)
                assertTrue(native.requestsOf("sendMessage").isEmpty())

                latest = true
                val allowed = LocalDocument("/fixture/latest.txt", "latest.txt", started = { marked++ })
                // This scripted native rejects document uploads explicitly; prove
                // actual dispatch reaches it only after the live gate is reopened.
                assertFailsWith<DocumentNotQueuedException> {
                    gateway.sendDocument(42L, allowed, epoch) { latest }
                }
                assertEquals(2, marked)
                val sent = native.requestsOf("sendMessage").single()
                assertEquals(42L, sent.getValue("chat_id").jsonPrimitive.long)
                assertEquals("inputMessageDocument", sent.getValue("input_message_content").jsonObject
                    .getValue("@type").jsonPrimitive.content)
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
