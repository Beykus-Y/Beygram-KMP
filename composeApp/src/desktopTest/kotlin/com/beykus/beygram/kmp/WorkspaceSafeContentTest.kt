package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.*
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class WorkspaceSafeContentTest {
    @Test fun safeInsetsAndChatSplitUseSame880dpBreakpoint() = runDesktopComposeUiTest(900, 600) {
        var sideInset by mutableStateOf(10.dp)
        var compact = true
        setContent {
            BeyGramTheme {
                WorkspaceSafeContent(insets = WindowInsets(left = sideInset, top = 0.dp, right = sideInset, bottom = 0.dp)) { usableCompact ->
                    SideEffect { compact = usableCompact }
                    CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(compactLayout = usableCompact)) {
                        ChatWorkspace(
                            ChatWorkspaceState(
                                listOf(UiChat(42, "Inbox"), UiChat(43, "Other")),
                                42,
                                listOf(UiMessage(1, "Synthetic", false)),
                            ),
                            ChatWorkspaceActions({}, {}, { _, _ -> }),
                        )
                    }
                }
            }
        }
        // 900 - 20 = 880dp: split retained, no compact Back decision.
        runOnIdle { assertFalse(compact) }
        onNodeWithText("Other").assertIsDisplayed()
        onNodeWithTag("chatHeaderOverflow").assertDoesNotExist()
        // 900 - 22 = 878dp: same outer width, actual chat and Back both compact.
        runOnIdle { sideInset = 11.dp }
        onNodeWithTag("chatHeaderOverflow").assertIsDisplayed()
        onNodeWithText("Other").assertDoesNotExist()
        runOnIdle { assertTrue(compact) }
        runOnIdle { sideInset = 10.dp }
        onNodeWithText("Other").assertIsDisplayed()
        runOnIdle { assertFalse(compact) }
    }
}
