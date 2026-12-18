package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.sessions.ActiveSessionsScreen
import com.beykus.beygram.kmp.ui.sessions.UiDeviceSession
import com.beykus.beygram.kmp.ui.sessions.UiSessionDeviceKind
import com.beykus.beygram.kmp.ui.sessions.UiSessionsActions
import com.beykus.beygram.kmp.ui.sessions.UiSessionsState
import com.beykus.beygram.kmp.ui.storage.StorageSettingsScreen
import com.beykus.beygram.kmp.ui.storage.UiStorageActions
import com.beykus.beygram.kmp.ui.storage.UiStorageState
import com.beykus.beygram.kmp.ui.storage.UiStorageUsage
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StorageAndSessionsUiTest {
    @Test
    fun storageShowsReadOnlyEstimatesAndRefresh() = runDesktopComposeUiTest(600, 900) {
        var refreshes = 0
        val state = UiStorageState(
            usage = UiStorageUsage(
                formattedTotal = "7.5 MB", formattedMedia = "7 MB", formattedDatabase = "500 KB",
                formattedLanguagePacks = "0 B", formattedLogs = "0 B", fileCount = 7,
            ),
            loading = false,
        )
        setContent {
            BeyGramTheme {
                StorageSettingsScreen(state, UiStorageActions(onRefresh = { refreshes++ }))
            }
        }
        onNodeWithText("7.5 MB").assertIsDisplayed()
        onNodeWithText("Cached file count").assertIsDisplayed()
        onNodeWithText("Clear All Cache").assertDoesNotExist()
        onNodeWithText("Clear cached stickers").assertDoesNotExist()
        onNodeWithText("Refresh").performClick()
        runOnIdle { assertEquals(1, refreshes) }
    }

    @Test
    fun privateDeviceDetailsAndExplicitIndividualConfirmation() = runDesktopComposeUiTest(600, 900) {
        val current = UiDeviceSession(1L, true, UiSessionDeviceKind.Windows, "ThinkPad", "Windows", "Active now")
        val other = UiDeviceSession(2L, false, UiSessionDeviceKind.Android, "Pixel", "Android", "Active today")
        val detail = other.copy(ip = "198.51.100.12", location = "Fixture city")
        var state by mutableStateOf(UiSessionsState(current = current, others = listOf(other), loading = false, canTerminate = true))
        var confirmed = 0
        setContent {
            BeyGramTheme {
                ActiveSessionsScreen(state, UiSessionsActions(
                    onOpenDetail = { id -> state = state.copy(detailSession = if (id == 1L) current else detail) },
                    onCloseDetail = { state = state.copy(detailSession = null) },
                    onAskTerminate = { state = state.copy(detailSession = null, targetSession = other) },
                    onDismissTerminate = { state = state.copy(targetSession = null) },
                    onConfirmTerminate = { confirmed++; state = state.copy(targetSession = null) },
                ))
            }
        }
        onNodeWithText("198.51.100.12").assertDoesNotExist()
        onNodeWithText("ThinkPad").performClick()
        onNodeWithText("Terminate Session").assertDoesNotExist()
        onNodeWithText("Close").performClick()
        onNodeWithText("Pixel").performClick()
        onNodeWithText("198.51.100.12").assertIsDisplayed()
        onNodeWithText("Terminate Session").performClick()
        onNodeWithText("Terminate session?").assertIsDisplayed()
        onNodeWithText("198.51.100.12").assertDoesNotExist()
        onNodeWithText("Cancel").performClick()
        runOnIdle { assertEquals(0, confirmed) }
        onNodeWithText("Terminate All Other Sessions").assertDoesNotExist()
        onNodeWithText("Pixel").performClick()
        onNodeWithText("Terminate Session").performClick()
        onNodeWithText("Terminate").performClick()
        runOnIdle { assertEquals(1, confirmed) }
    }
}
