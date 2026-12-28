package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class GlobalMessageNavigationAppTest {
    @Test fun wideGlobalHitOpensDistantContextAndRetainsDraft() = exercise(1280)
    @Test fun compactGlobalHitOpensDistantContextAndBackReturnsLatestThenSearch() = exercise(430)

    @Test fun mountedProtectedContextIsRetiredWithoutLatestOrDraftMutation() = exercise(430, "protected")
    @Test fun mountedTtlContextIsRetiredWithoutLatestOrDraftMutation() = exercise(430, "ttl")
    @Test fun mountedEphemeralContextIsRetiredWithoutLatestOrDraftMutation() = exercise(430, "ephemeral")

    @Test fun afterLatestNewPrivacyDenialCannotRepublishCachedGlobalResultOnBack() = exercise(430, lateDenialAfterLatest = true)

    private fun exercise(width: Int, revokeEvent: String? = null, lateDenialAfterLatest: Boolean = false) = runDesktopComposeUiTest(width, 800) {
        val history = (1L..100L).map { id -> tdMessageBase(id, 43, tdTextContent(when (id) {
            20L -> "global target"
            19L -> "global neighbor"
            15L -> "old query result"
            100L -> "target latest fixture"
            in 22L..35L -> "context $id\nsecond\nthird\nfourth"
            else -> "message $id"
        })) }
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Source fixture"
            chatTitles[43] = "Other target fixture"
            chatHistories[42] = mutableListOf(tdMessageBase(100, 42, tdTextContent("source latest")))
            chatHistories[43] = history.toMutableList()
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("source cloud draft"), 43L to tdPlainDraftFixture("target cloud draft"))
            musicSearchPages["stale query" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(history[14]))
            musicSearchPages["fresh query" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(history[19]))
            musicSearchPages["missing query" to ""] = EngineTdFixture.MusicSearchFixturePage(
                listOf(tdMessageBase(999, 43, tdTextContent("missing target"))))
        }
        val root = Files.createTempDirectory("global-message-fixture").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        fun targetLatestCalls() = native.requestsOf("getChatHistory").count {
            it["chat_id"]?.jsonPrimitive?.long == 43L && (it["from_message_id"]?.jsonPrimitive?.long ?: 0L) == 0L
        }
        fun targetOpened() = native.requestsOf("openChat").count { it["chat_id"]?.jsonPrimitive?.long == 43L }
        fun result(id: Long) = onNodeWithTag("globalMessageResult-43-$id", useUnmergedTree = true)
        fun enter(query: String, id: Long) {
            onNodeWithTag("globalSearchField").performTextReplacement(query)
            waitUntil(timeoutMillis = 8_000) { exists("globalMessageResult-43-$id") }
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.verifiedDocumentOwner.value != null && exists("chatListRow-42") }
            if (width >= 600) {
                onNodeWithTag("chatListRow-42").performClick()
                waitUntil(timeoutMillis = 8_000) { hasText("source latest") && hasText("source cloud draft") }
            }
            if (width < 600) onNodeWithTag("compactChatListSearch").performClick()
            else onNodeWithContentDescription("Поиск").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }

            enter("missing query", 999L)
            result(999).performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalMessageNavigationError") && !exists("globalMessageOpening") }
            onNodeWithTag("globalSearchField").assertIsDisplayed()
            assertEquals(0, targetOpened(), "Missing target cannot open its chat or a nearby message")

            enter("stale query", 15L)
            native.deferNextContextHistory = true
            result(15).performClick()
            waitUntil(timeoutMillis = 8_000) { native.deferredContextHistory != null }
            enter("fresh query", 20L)
            native.answerDeferredContextHistory()
            waitForIdle()
            assertEquals(0, targetOpened())
            onNodeWithTag("chatSearchLatest").assertDoesNotExist()
            result(15).assertDoesNotExist()

            val downloadsBefore = native.requestsOf("downloadFile").size
            result(20).performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchLatest") && hasText("global target") && !exists("globalMessageOpening") }
            onNodeWithText("global target").assertIsDisplayed()
            onNodeWithText("global neighbor").assertIsDisplayed()
            onNodeWithText("target latest fixture").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            // Responsive layout also applies to a narrow conversation pane on
            // desktop. Keep the wide inline action, and stack on compact.
            val banner = onNodeWithTag("chatSearchHistoricalBanner", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val note = onNodeWithTag("chatSearchHistoricalText", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val latest = onNodeWithTag("chatSearchLatest", useUnmergedTree = true)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
            if (width < 600) {
                assertTrue(note.width >= banner.width * 0.85f, "Compact explanation has its full width")
                assertTrue(latest.top >= note.bottom - 1f, "Compact action is stacked beneath the text")
            } else {
                assertTrue(latest.left >= note.right - 1f && latest.top < note.bottom,
                    "Wide action remains inline, next to the explanation")
            }
            assertEquals(0, targetLatestCalls(), "No ordinary timeline fetch before explicit Latest")
            assertEquals(downloadsBefore, native.requestsOf("downloadFile").size)
            assertTrue(native.requestsOf("getChatHistory").any {
                it["chat_id"]?.jsonPrimitive?.long == 43L && it["from_message_id"]?.jsonPrimitive?.long == 20L &&
                    it["offset"]?.jsonPrimitive?.int == -15 && it["limit"]?.jsonPrimitive?.int == 40
            })
            assertTrue(native.requestsOf("getMessage").any {
                it["chat_id"]?.jsonPrimitive?.long == 43L && it["message_id"]?.jsonPrimitive?.long == 20L
            })
            val imageFile = File("build/reports/chat-media-frames/global-message-${revokeEvent ?: if (lateDenialAfterLatest) "late-denial" else if (width < 600) "compact" else "wide"}.png")
            imageFile.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onRoot(useUnmergedTree = true).captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { imageFile.writeBytes(it.bytes) }
            }
            assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
            if (revokeEvent != null) {
                val before = targetLatestCalls()
                native.emitUpdate(globalMessagePrivacyEvent("ephemeral", 42, 20))
                native.emitConnectionState("connectionStateConnecting")
                waitUntil(timeoutMillis = 8_000) { gateway.connectionState.value == TdConnectionStatus.Connecting }
                onNodeWithText("global target").assertIsDisplayed()
                onNodeWithTag("globalMessageRevoked").assertDoesNotExist()
                native.emitUpdate(globalMessagePrivacyEvent(revokeEvent, 43, 20))
                waitUntil(timeoutMillis = 8_000) { exists("globalMessageRevoked") && !hasText("global target") && !hasText("global neighbor") }
                val revokedNote = onNodeWithTag("globalMessageRevoked", useUnmergedTree = true)
                    .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val revokedLatest = onNodeWithTag("chatSearchLatest", useUnmergedTree = true)
                    .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
                assertTrue(revokedNote.width >= banner.width * 0.85f && revokedLatest.top >= revokedNote.bottom - 1f,
                    "Revoked context remains legible and the deliberate Latest action stays accessible")
                onNodeWithTag("composerField").assertIsNotEnabled()
                onNodeWithText("target latest fixture").assertDoesNotExist()
                assertEquals(before, targetLatestCalls())
                assertEquals(tdPlainDraftFixture("source cloud draft"), native.draftMessages.value.getValue(42L))
                assertEquals(tdPlainDraftFixture("target cloud draft"), native.draftMessages.value.getValue(43L))
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                // Explicit Latest is still an intentional user action. A cached
                // search result must not reappear after going back from it.
                onNodeWithTag("chatSearchLatest").performClick()
                waitUntil(timeoutMillis = 8_000) { !exists("chatSearchLatest") && targetLatestCalls() > before }
                onNodeWithContentDescription("Назад").performClick()
                waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
                onNodeWithTag("globalMessageResult-43-20").assertDoesNotExist()
                return@runDesktopComposeUiTest
            }
            if (width < 600) onNodeWithContentDescription("Назад").performClick()
            else onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(timeoutMillis = 8_000) {
                !exists("chatSearchLatest") && hasText("target latest fixture") && hasText("target cloud draft")
            }
            onNodeWithTag("composerField").assertIsEnabled().assertTextContains("target cloud draft")
            assertTrue(targetLatestCalls() > 0)
            assertEquals(tdPlainDraftFixture("source cloud draft"), native.draftMessages.value.getValue(42L))
            assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("viewMessages").isEmpty())

            if (width < 600) {
                if (lateDenialAfterLatest) {
                    val before = native.requestsOf("searchMessages").count { it["query"]?.jsonPrimitive?.content == "fresh query" }
                    native.emitUpdate(globalMessagePrivacyEvent("protected", 43, 20))
                    native.emitConnectionState("connectionStateConnecting")
                    waitUntil(timeoutMillis = 8_000) { gateway.connectionState.value == TdConnectionStatus.Connecting }
                    // No admitted watch now. Back must clear the old preview
                    // before showing the preserved search view and refetch.
                    onNodeWithContentDescription("Назад").performClick()
                    waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
                    onNodeWithTag("globalSearchField").assertTextContains("fresh query")
                    onNodeWithTag("globalMessageResult-43-20").assertDoesNotExist()
                    waitUntil(timeoutMillis = 8_000) {
                        native.requestsOf("searchMessages").count { it["query"]?.jsonPrimitive?.content == "fresh query" } > before
                    }
                    waitForIdle()
                    onNodeWithTag("globalMessageResult-43-20").assertDoesNotExist()
                    return@runDesktopComposeUiTest
                }
                onNodeWithContentDescription("Назад").performClick()
                waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") && exists("globalMessageResult-43-20") }
                onNodeWithTag("globalSearchField").assertTextContains("fresh query")
                native.deferNextContextHistory = true
                result(20).performClick()
                waitUntil(timeoutMillis = 8_000) { native.deferredContextHistory != null }
                val epoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                waitUntil(timeoutMillis = 8_000) { native.deferredGetMe != null && !gateway.chatSearchIdentityVerified.value }
                native.answerDeferredContextHistory()
                native.answerDeferredGetMe()
                waitUntil(timeoutMillis = 8_000) { gateway.authEpoch.value > epoch && gateway.verifiedDocumentOwner.value == 101L }
                onNodeWithTag("chatSearchLatest").assertDoesNotExist()
                onNodeWithTag("globalSearchField").assertDoesNotExist()
                assertFalse(hasText("global target"))
                assertEquals(1, targetOpened(), "Held old-account hit cannot navigate the new account")
            }
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
    @Test fun wideSearchRepopulatesAfterLatestAndBackCannotExposeCachedDeniedHit() = runDesktopComposeUiTest(1280, 800) {
        val history = (1L..100L).map { id ->
            tdMessageBase(id, 43, tdTextContent(if (id == 20L) "wide cached target" else if (id == 100L) "wide latest" else "message $id"))
        }
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Source fixture"
            chatTitles[43] = "Other target fixture"
            chatHistories[42] = mutableListOf(tdMessageBase(100, 42, tdTextContent("source latest")))
            chatHistories[43] = history.toMutableList()
            musicSearchPages["wide needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(history[19]))
        }
        val root = Files.createTempDirectory("wide-global-cached-back").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        val width = mutableStateOf(1280)
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        fun searchCalls() = native.requestsOf("searchMessages").count { it["query"]?.jsonPrimitive?.content == "wide needle" }
        try {
            setContent { if (mounted.value) Box(Modifier.width(width.value.dp).fillMaxHeight()) {
                App(gateway, enableNotifications = false)
            } }
            waitUntil(timeoutMillis = 8_000) { gateway.verifiedDocumentOwner.value != null && exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { hasText("source latest") }
            onNodeWithContentDescription("Поиск").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
            onNodeWithTag("globalSearchField").performTextInput("wide needle")
            waitUntil(timeoutMillis = 8_000) { exists("globalMessageResult-43-20") }
            onNodeWithTag("globalMessageResult-43-20").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchLatest") && hasText("wide cached target") }
            onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("chatSearchLatest") && hasText("wide latest") }

            // Wide list search can repopulate its page while the target chat
            // remains selected, after the historical watch was already closed.
            val beforeRefresh = searchCalls()
            onNodeWithContentDescription("Поиск").performClick()
            waitUntil(timeoutMillis = 8_000) {
                exists("globalSearchField") && exists("globalMessageResult-43-20") && searchCalls() > beforeRefresh
            }
            onNodeWithTag("globalSearchField").assertTextContains("wide needle")
            onNodeWithText("Назад").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("globalSearchField") && hasText("wide latest") }
            val beforeBack = searchCalls()
            native.emitUpdate(globalMessagePrivacyEvent("protected", 43, 20))
            native.emitConnectionState("connectionStateConnecting")
            waitUntil(timeoutMillis = 8_000) { gateway.connectionState.value == TdConnectionStatus.Connecting }

            // Resize to the compact route without changing App/account/chat.
            // Back must clear even this newly repopulated cached search page.
            runOnIdle { width.value = 430 }
            waitUntil(timeoutMillis = 8_000) { exists("chatBackButton") }
            onNodeWithTag("chatBackButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
            onNodeWithTag("globalSearchField").assertTextContains("wide needle")
            onNodeWithTag("globalMessageResult-43-20").assertDoesNotExist()
            waitUntil(timeoutMillis = 8_000) { searchCalls() > beforeBack }
            waitForIdle()
            onNodeWithTag("globalMessageResult-43-20").assertDoesNotExist()
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }

    @Test fun sameChatRichMediaIsNotRenderedByReadOnlyGlobalContextAndReturnsOnLatest() = runDesktopComposeUiTest(1280, 800) {
        val videoRow = tdMessageBase(20, 42, buildJsonObject {
            put("@type", "messageVideoNote"); put("is_viewed", false); put("is_secret", false)
            put("video_note", buildJsonObject {
                put("@type", "videoNote"); put("duration", 14); put("waveform", ""); put("length", 384)
                put("video", tdFileJson(304, size = 100))
            })
        })
        val target = tdMessageBase(20, 42, tdTextContent("same id text-only historical target"))
        val neighbor = tdMessageBase(19, 42, tdTextContent("ordinary neighbor"))
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Rich fixture"
            chatHistories[42] = mutableListOf(neighbor, videoRow)
            musicSearchPages["rich needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(target))
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("unchanged rich draft"))
        }
        val root = Files.createTempDirectory("global-rich-cache").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.verifiedDocumentOwner.value != null && exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("videoNoteBubble") && hasText("unchanged rich draft") }
            onNodeWithTag("videoNoteBubble").assertIsDisplayed()
            val downloadsBefore = native.requestsOf("downloadFile").size
            // Keep the already-mounted rich slot for numeric ID 20. The
            // explicit historical native reads now verify text with that same
            // ID; no update is sent that could clear the UI's cached rich map.
            native.chatHistories[42] = mutableListOf(neighbor, target)
            onNodeWithContentDescription("Поиск").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
            onNodeWithTag("globalSearchField").performTextInput("rich needle")
            waitUntil(timeoutMillis = 8_000) { exists("globalMessageResult-42-20") }
            onNodeWithTag("globalMessageResult-42-20").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchLatest") && hasText("same id text-only historical target") }
            onNodeWithTag("videoNoteBubble").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            assertEquals(downloadsBefore, native.requestsOf("downloadFile").size)
            assertTrue(native.requestsOf("viewMessages").isEmpty())
            assertTrue(native.requestsOf("openMessageContent").isEmpty())
            assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())

            // Explicit Latest is the sole route that may restore ordinary rich
            // presentation for this conversation and leave the draft editable.
            native.chatHistories[42] = mutableListOf(neighbor, videoRow)
            onNodeWithTag("chatSearchLatest").performClick()
            waitUntil(timeoutMillis = 8_000) { !exists("chatSearchLatest") && exists("videoNoteBubble") &&
                onAllNodes(hasTestTag("composerField") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("videoNoteBubble").assertIsDisplayed()
            onNodeWithTag("composerField").assertIsEnabled().assertTextContains("unchanged rich draft")
            assertEquals(tdPlainDraftFixture("unchanged rich draft"), native.draftMessages.value.getValue(42L))
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }

}
