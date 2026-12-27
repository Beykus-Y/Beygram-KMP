package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class CompactHistoryDateUiTest {
    @Test fun visibleChaptersUseOriginalGeometryAndDoNotConsumeMessageIndices() = runDesktopComposeUiTest(360,780) {
        val one = UiChat(42,"Лена")
        val before = UiMessageDay("2026-12-26","Вчера")
        val today = UiMessageDay("2026-12-27","Сегодня")
        val messages = listOf(
            UiMessage(1,"Снимем бухту?",false,day = before),
            UiMessage(2,"Договорились.",true,day = before),
            UiMessage(3,"Встречаемся у маяка.",true,day = today),
            UiMessage(4,"Я уже на берегу.",false,day = today),
        )
        var style by mutableStateOf(BeyGramStyle.LiquidGlass)
        var mode by mutableStateOf(BeyGramThemeMode.Light)
        var oldest by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        var jump by mutableStateOf<Long?>(null)
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,fontScale)) {
                BeyGramTheme(mode,style) {
                    ChatWorkspace(
                        ChatWorkspaceState(listOf(one),one.id,messages,historyStartKnown = oldest,scrollToMessageId = jump),
                        ChatWorkspaceActions({},{},{_,_->}),
                    )
                }
            }
        }
        onNodeWithTag("historyDateLabel-1",useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("historyDateLabel-3",useUnmergedTree = true).assertTextEquals("Сегодня").assertIsDisplayed()
        for(requestedStyle in BeyGramStyle.entries) for(requestedMode in listOf(BeyGramThemeMode.Light,BeyGramThemeMode.Dark)) {
            runOnIdle { style = requestedStyle; mode = requestedMode; oldest = true }
            val label = onNodeWithTag("historyDateLabel-3",useUnmergedTree = true)
                .assertTextEquals("Сегодня").assertIsDisplayed().fetchSemanticsNode()
            assertFalse(label.config.contains(SemanticsActions.OnClick))
            val bounds = label.boundsInRoot
            val row = onNodeWithText("Встречаемся у маяка.",useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.bottom <= row.top,"Chapter must precede its own message")
            val rail = onNodeWithTag("historyDateRail-3-start",useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(rail.width > 10f && rail.height > 0f && rail.height < bounds.height)
            assertTrue(rail.right < bounds.left)
            onNodeWithTag("historyDateLabel-1",useUnmergedTree = true).assertTextEquals("Вчера").assertIsDisplayed()
            onNodeWithTag("historyDateLabel-2",useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("historyDateLabel-4",useUnmergedTree = true).assertDoesNotExist()
        }
        runOnIdle { jump = 3L }
        onNodeWithText("Встречаемся у маяка.",useUnmergedTree = true).assertIsDisplayed()
        runOnIdle { fontScale = 2f }
        onNodeWithTag("chatTimeline").performScrollToIndex(1) // still message 3 in newest-first list
        onNodeWithTag("historyDateLabel-3",useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("historyDateRail-3-start",useUnmergedTree = true).assertDoesNotExist()
    }
}
