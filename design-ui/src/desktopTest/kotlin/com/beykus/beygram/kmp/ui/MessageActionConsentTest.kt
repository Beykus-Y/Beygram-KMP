package com.beykus.beygram.kmp.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.interactions.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MessageActionConsentTest {
    @Test fun forwardSelectionIsNotSendingAndScopeChangeClearsIt() = runDesktopComposeUiTest(780, 600) {
        val calls = mutableListOf<UiForwardConfirmation>()
        var scope by mutableStateOf(UiMessageActionScope(1, 42, 8))
        var isOpen by mutableStateOf(true)
        setContent {
            BeyGramTheme {
                if (isOpen) ForwardChatDialog(
                    scope, listOf(UiForwardTarget(99, "Saved room")),
                    onForward = { calls += it }, onDismiss = { isOpen = false },
                )
            }
        }
        onNodeWithText("Forward").assertIsNotEnabled()
        onNodeWithText("Saved room").performClick()
        runOnIdle { assertTrue(calls.isEmpty()); scope = UiMessageActionScope(2, 42, 8) }
        onNodeWithText("Forward").assertIsNotEnabled()
        onNodeWithText("Saved room").performClick()
        onNodeWithText("Forward").assertIsEnabled().performClick()
        runOnIdle { assertEquals(listOf(UiForwardConfirmation(scope, 99)), calls) }
        onNodeWithText("Cancel").performClick()
        onNodeWithText("Forward").assertDoesNotExist()
    }

    @Test fun deleteWaitsForChosenScopeAndSeparateConfirmation() = runDesktopComposeUiTest(780, 600) {
        val scope = UiMessageActionScope(1, 42, 8)
        val calls = mutableListOf<UiDeleteConfirmation>()
        setContent {
            BeyGramTheme {
                DeleteMessageDialog(scope, setOf(UiDeleteScope.LocalOnly, UiDeleteScope.Everyone), { calls += it }, {})
            }
        }
        onNodeWithText("Delete").assertIsNotEnabled()
        onNodeWithText("For everyone").performClick()
        runOnIdle { assertTrue(calls.isEmpty()) }
        onNodeWithText("Only for me").performClick()
        onNodeWithText("Delete").assertIsEnabled().performClick()
        runOnIdle { assertEquals(listOf(UiDeleteConfirmation(scope, UiDeleteScope.LocalOnly)), calls) }
    }

    @Test fun paidAndCustomChipsHaveNoClickWhileOrdinaryCanBeToggled() = runDesktopComposeUiTest(780, 600) {
        val toggled = mutableListOf<UiReaction>()
        val ordinary = UiReaction("👍", 1)
        setContent {
            BeyGramTheme {
                MessageReactionBar(listOf(
                    ordinary, UiReaction("", 1, customEmojiId = 77, kind = UiReactionKind.Custom),
                    UiReaction("", 1, kind = UiReactionKind.Paid),
                ), { toggled += it }, canToggleOrdinary = true)
            }
        }
        onNode(hasText("⭐") and hasClickAction()).assertDoesNotExist()
        onNode(hasText("☺") and hasClickAction()).assertDoesNotExist()
        onNode(hasText("👍") and hasClickAction()).performClick()
        runOnIdle { assertEquals(listOf(ordinary), toggled) }
    }

    @Test fun unavailableMenuDoesNotCaptureChildPlaybackClick() = runDesktopComposeUiTest(780, 600) {
        var played = false
        setContent {
            BeyGramTheme {
                MessageContextMenuAnchor(UiMessageActionScope(1, 42, 8), {}, {}) {
                    Button(onClick = { played = true }) { Text("Play voice") }
                }
            }
        }
        onNodeWithText("Play voice").performClick()
        runOnIdle { assertTrue(played) }
        onNodeWithText("Forward").assertDoesNotExist()
    }
}
