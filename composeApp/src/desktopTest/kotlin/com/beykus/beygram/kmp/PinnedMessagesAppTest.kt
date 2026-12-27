package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class PinnedMessagesAppTest {
    @Test fun actualNativePinnedPreviewJumpsOnlyOnClickAndUnpinsOnlyAfterConfirmation() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42L] = "Fixture chat"
            chatHistories[42L] = mutableListOf(pinFixtureRow(8, 42, "Pinned distant fixture"),
                pinFixtureRow(9, 42, "Nearby fixture", false), pinFixtureRow(101, 42, "Latest fixture", false))
            // Explicit context is independent of the current/latest timeline.
            pinnedContextPages.value = mapOf((42L to 8L) to chatHistories.getValue(42).filter { it.getValue("id").jsonPrimitive.long < 100 })
            pinPermissions.value = setOf(42L to 8L)
        }
        val gateway = TdGateway("fixture-pins-app", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
            (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)) object : AppearanceStore {
                private var record = "1:Dark:Material"
                override fun read(): String = record
                override fun write(record: String) { this.record = record }
            } else null
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        fun explicitWindows() = native.requestsOf("getChatHistory").filter { (it["offset"]?.jsonPrimitive?.int ?: 0) < 0 }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "real native owner and list", timeoutMillis = 8_000) {
                gateway.pinnedOwner.value != null && exists("chatListRow-42")
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(conditionDescription = "native pinned preview and latest timeline", timeoutMillis = 8_000) {
                exists("pinnedPreview") && onAllNodesWithText("Latest fixture").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(explicitWindows().isEmpty())
            val opens = native.requestsOf("openChat").size
            val marks = native.requestsOf("viewMessages").size
            onNodeWithTag("pinnedPreview").performClick()
            waitUntil(conditionDescription = "explicit native context target", timeoutMillis = 8_000) { exists("pinnedContextTarget") }
            onNodeWithTag("pinnedContextTarget").assertIsDisplayed()
            onNode(hasText("Pinned distant fixture") and hasAnyAncestor(hasTestTag("pinnedContextTarget")), useUnmergedTree = true).assertIsDisplayed()
            assertEquals(8L, explicitWindows().single().getValue("from_message_id").jsonPrimitive.long)
            assertEquals(opens, native.requestsOf("openChat").size)
            assertEquals(marks, native.requestsOf("viewMessages").size)
            assertTrue(native.requestsOf("downloadFile").isEmpty())
            onNodeWithTag("pinnedContextClose").performClick()
            onNodeWithText("Latest fixture").assertIsDisplayed()
            onNodeWithTag("pinnedListOpen").performClick()
            waitUntil(conditionDescription = "native list", timeoutMillis = 8_000) { exists("pinnedManage-8") }
            onNodeWithTag("pinnedManage-8").performClick()
            waitUntil(conditionDescription = "native rights confirmation", timeoutMillis = 8_000) { exists("pinnedConfirm") }
            assertTrue(native.requestsOf("unpinChatMessage").isEmpty())
            onNodeWithText("Отмена").performClick()
            assertTrue(native.requestsOf("unpinChatMessage").isEmpty())
            onNodeWithTag("pinnedListOpen").performClick()
            onNodeWithTag("pinnedManage-8").performClick()
            waitUntil(conditionDescription = "second native confirmation", timeoutMillis = 8_000) { exists("pinnedConfirm") }
            val searchesBefore = native.requestsOf("searchChatMessages").size
            onNodeWithTag("pinnedConfirm").performClick()
            waitUntil(conditionDescription = "actual unpin and no stale preview", timeoutMillis = 8_000) {
                native.requestsOf("unpinChatMessage").size == 1 && native.requestsOf("searchChatMessages").size > searchesBefore && !exists("pinnedPreview")
            }
            assertEquals(8L, native.requestsOf("unpinChatMessage").single().getValue("message_id").jsonPrimitive.long)
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (opened > 0) waitUntil(conditionDescription = "native chat closed on unmount", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally { try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } } finally { native.finish() } }
        }
    }
}
