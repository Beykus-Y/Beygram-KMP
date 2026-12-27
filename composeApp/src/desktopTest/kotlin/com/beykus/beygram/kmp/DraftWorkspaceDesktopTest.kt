package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class DraftWorkspaceDesktopTest {
    @Test fun realNativeComposerRestoresDraftAcrossChatSwitchAndFlushesOnlyText() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L, 43L)
            chatTitles[42] = "Draft chat A"
            chatTitles[43] = "Draft chat B"
            draftMessages.value = mapOf(42L to tdPlainDraftFixture("Cloud A"), 43L to tdPlainDraftFixture("Cloud B"))
        }
        val gateway = TdGateway("fixture-desktop-drafts", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
            (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)
        ) object : AppearanceStore {
            private var record = "1:Dark:Material"
            override fun read(): String = record
            override fun write(record: String) { this.record = record }
        } else null
        fun composerShows(text: String) = onAllNodes(hasTestTag("composerField") and hasText(text) and isEnabled(),
            useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "native owner and chat list ready", timeoutMillis = 8_000) {
                gateway.draftIdentityVerified.value &&
                    onAllNodesWithTag("chatListRow-42").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(conditionDescription = "actual native cloud A draft", timeoutMillis = 8_000) { composerShows("Cloud A") }
            onNodeWithTag("composerField").performTextReplacement("Edited A")
            waitUntil(conditionDescription = "locally entered A draft", timeoutMillis = 8_000) { composerShows("Edited A") }
            onNodeWithTag("chatListRow-43").performClick()
            waitUntil(conditionDescription = "independent native cloud B draft and close flush", timeoutMillis = 8_000) {
                composerShows("Cloud B") && native.requestsOf("setChatDraftMessage").any {
                    it["chat_id"]?.jsonPrimitive?.long == 42L && it.draftText() == "Edited A"
                }
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(conditionDescription = "return to A restores edited native draft", timeoutMillis = 8_000) {
                composerShows("Edited A")
            }
            assertTrue(native.requestsOf("setChatDraftMessage").all { it["chat_id"]?.jsonPrimitive?.long == 42L })
            assertTrue(native.requestsOf("sendMessage").isEmpty(), "typing and switching are never sends")
            assertTrue(native.requestsOf("getChat").any { it["chat_id"]?.jsonPrimitive?.long == 43L })
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (opened > 0) waitUntil(conditionDescription = "chat closed before native fixture shutdown", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }
}
