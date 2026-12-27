package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.foundation.layout.Column
import com.beykus.beygram.kmp.notifications.*
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class TriggerWordsSettingsUiTest {
    @Test fun addDisableAndDeleteActualEditorRules() = runDesktopComposeUiTest(460,740) {
        val values = mutableMapOf<Long,String>()
        val owner = TriggerIdentity(7,1,1)
        val disk = object : TriggerDisk {
            override fun read(account: Long) = values[account]
            override fun write(account: Long,value: String) { values[account] = value }
        }
        val session = TriggerWordsSession(disk,{ owner },{ 10L })
        runBlocking { session.refreshIdentity() }
        setContent {
            BeyGramTheme {
                val state by session.state.collectAsState()
                Column { TriggerWordsEditor(session,state,owner) }
            }
        }
        onNodeWithTag("triggerPattern").performTextInput("fixture")
        onNodeWithTag("triggerAdd").performClick()
        waitUntil(timeoutMillis=4_000) { session.state.value.rules.size == 1 }
        waitUntil(timeoutMillis=4_000) {
            onAllNodesWithTag("triggerEnabled-0").fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        onNodeWithTag("triggerEnabled-0").assertIsOn()
        assertNotNull(session.matchRevision(owner,"Fixture"))
        onNodeWithTag("triggerEnabled-0").performClick()
        waitUntil(timeoutMillis=4_000) { session.state.value.rules.singleOrNull()?.enabled == false }
        waitUntil(timeoutMillis=4_000) {
            onAllNodesWithTag("triggerDelete-0").fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        onNodeWithTag("triggerEnabled-0").assertIsOff()
        assertNull(session.matchRevision(owner,"fixture"))
        onNodeWithTag("triggerDelete-0").performClick()
        waitUntil(timeoutMillis=4_000) { session.state.value.rules.isEmpty() }
        onNodeWithTag("triggerDelete-0").assertDoesNotExist()
    }
}
