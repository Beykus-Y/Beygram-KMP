package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class ReactionParticipantsAppTest {
    @Test fun nativeReactionLongPressFiltersPagesAndHidesNamesOnRevocation() = runDesktopComposeUiTest(430, 850) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply { installReactionParticipants() }
        val root = Files.createTempDirectory("reaction-participant-fixture").toFile()
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        val mounted = mutableStateOf(true)
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) { gateway.reactionParticipantsOwner.value != null && exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("reactionParticipants-0-👍") }
            onNodeWithTag("reactionParticipants-0-⭐", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("reactionParticipants-0-👍", useUnmergedTree = true).performTouchInput { longClick() }
            waitUntil(timeoutMillis = 8_000) { hasText("Fixture Alice") && exists("reactionParticipantsMore") }
            onNodeWithTag("reactionParticipantsMore").performClick()
            waitUntil(timeoutMillis = 8_000) { hasText("Fixture Bob") && !exists("reactionParticipantsMore") }
            assertEquals(1, onAllNodesWithText("Fixture Alice", useUnmergedTree = true).fetchSemanticsNodes().size)
            onNodeWithTag("reactionParticipantsAll").performClick()
            waitUntil(timeoutMillis = 8_000) { hasText("Fixture channel") && !hasText("Fixture Alice") && !hasText("Fixture Bob") }
            val requests = native.requestsOf("getMessageAddedReactions")
            assertEquals(3, requests.size)
            assertEquals("next", requests[1]["offset"]?.jsonPrimitive?.content)
            native.emitUpdate(buildJsonObject {
                put("@type", "updateChatHasProtectedContent"); put("chat_id", 42L); put("has_protected_content", true)
            })
            waitUntil(timeoutMillis = 8_000) { !hasText("Fixture channel") && !hasText("Fixture Alice") && !hasText("Fixture Bob") }
            assertTrue(native.requestsOf("getMessageAddedReactions").size == 3)
            for (rpc in listOf("addMessageReaction", "removeMessageReaction", "addPaidMessageReaction", "viewMessages",
                "downloadFile", "openMessageContent", "sendMessage", "setChatDraftMessage"))
                assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected reaction read RPC $rpc")
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
