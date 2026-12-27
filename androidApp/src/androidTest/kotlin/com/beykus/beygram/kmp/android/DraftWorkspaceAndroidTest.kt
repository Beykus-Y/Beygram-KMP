package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.drafts.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DraftWorkspaceAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactComposerRestoresIndependentDraftsAndClearsAfterExplicitSend() = with(compose) {
        val fixture = MobileDraftFixture()
        setContent { App(fixture, enableNotifications = false) }
        fun composerShows(text: String) = onAllNodes(hasTestTag("composerField") and hasText(text) and isEnabled(),
            useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(conditionDescription = "cloud A composer", timeoutMillis = 8_000) { composerShows("Cloud A") }
        onNodeWithTag("composerField").performTextReplacement("Edited A")
        waitUntil(conditionDescription = "local A editor", timeoutMillis = 8_000) { composerShows("Edited A") }
        onNodeWithTag("chatBackButton").performClick()
        onNodeWithTag("chatListRow-43").performClick()
        waitUntil(conditionDescription = "independent cloud B", timeoutMillis = 8_000) { composerShows("Cloud B") }
        onNodeWithTag("chatBackButton").performClick()
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(conditionDescription = "restored A", timeoutMillis = 8_000) { composerShows("Edited A") }
        runOnIdle {
            assertEquals("Edited A", fixture.drafts.getValue(42).value.text)
            assertEquals("Cloud B", fixture.drafts.getValue(43).value.text)
            assertTrue(fixture.sends.isEmpty())
        }
        onNodeWithTag("composerSend").performClick()
        waitUntil(conditionDescription = "accepted send clears exact A draft", timeoutMillis = 4_000) {
            fixture.drafts.getValue(42).value.text.isEmpty() &&
                onAllNodes(hasText("Edited A") and hasAnyAncestor(hasTestTag("chatTimeline")),
                    useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        runOnIdle {
            assertEquals(listOf(42L to "Edited A"), fixture.sends)
            assertEquals("Cloud B", fixture.drafts.getValue(43).value.text)
        }
    }
}

private class MobileDraftFixture : Telegram, ChatDraftGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val draftIdentityVerified = MutableStateFlow(true)
    override val draftOwnerRevision = MutableStateFlow(1L)
    val drafts = mapOf(42L to MutableStateFlow(TextDraftView("Cloud A", 1, TextDraftStatus.Synced)),
        43L to MutableStateFlow(TextDraftView("Cloud B", 1, TextDraftStatus.Synced)))
    val sends = mutableListOf<Pair<Long, String>>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(42, "Draft chat A"), ChatRow(43, "Draft chat B"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = buildList {
        add(TextRow(1, "History fixture", false))
        sends.filter { it.first == chat }.forEach { add(TextRow(2, it.second, true)) }
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) { sends += chat to text }
    override suspend fun shutdown() {}
    override fun close() {}
    override suspend fun openTextDraft(chatId: Long, ownerRevision: Long): TextDraftSession? {
        if (!draftIdentityVerified.value || ownerRevision != draftOwnerRevision.value) return null
        val draft = drafts[chatId] ?: return null
        return object : TextDraftSession {
            private var closed = false
            override val state = draft
            override fun isCurrent() = !closed && draftIdentityVerified.value && ownerRevision == draftOwnerRevision.value
            override fun edit(text: String) {
                if (isCurrent()) draft.value = TextDraftView(text, draft.value.revision + 1, TextDraftStatus.Synced)
            }
            override suspend fun submit(revision: Long, text: String, replyTo: Long?) {
                check(isCurrent() && draft.value.revision == revision && draft.value.text == text)
                send(chatId, text)
                if (isCurrent() && draft.value.revision == revision && draft.value.text == text)
                    draft.value = TextDraftView("", revision + 1, TextDraftStatus.Synced)
            }
            override fun retry() {}
            override fun close() { closed = true }
        }
    }
}
