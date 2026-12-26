package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.sessions.ActiveSessionsScreen
import com.beykus.beygram.kmp.ui.sessions.UiDeviceSession
import com.beykus.beygram.kmp.ui.sessions.UiSessionDeviceKind
import com.beykus.beygram.kmp.ui.sessions.UiSessionsActions
import com.beykus.beygram.kmp.ui.sessions.UiSessionsLabels
import com.beykus.beygram.kmp.ui.sessions.UiSessionsState
import com.beykus.beygram.kmp.ui.storage.StorageSettingsScreen
import com.beykus.beygram.kmp.ui.storage.UiStorageActions
import com.beykus.beygram.kmp.ui.storage.UiStorageCategory
import com.beykus.beygram.kmp.ui.storage.UiStorageLabels
import com.beykus.beygram.kmp.ui.storage.UiStorageRetention
import com.beykus.beygram.kmp.ui.storage.UiStorageSizeLimit
import com.beykus.beygram.kmp.ui.storage.UiStorageState
import com.beykus.beygram.kmp.ui.storage.UiStorageUsage
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StorageAndSessionsUiTest {

    @Test
    fun storageSettingsScreenRendersUsageConfirmClearAndPolicySwitches() = runDesktopComposeUiTest(600, 900) {
        var clearedSelected = 0
        var selectedLimit: UiStorageSizeLimit? = null
        var state by mutableStateOf(
            UiStorageState(
                usage = UiStorageUsage(
                    bytesByCategory = mapOf(
                        UiStorageCategory.Photos to 2_000_000L,
                        UiStorageCategory.Stickers to 500_000L,
                    ),
                    databaseBytes = 1_000_000L,
                    uploadBytes = 0L,
                    formattedByCategory = mapOf(
                        UiStorageCategory.Photos to "1.9 MB",
                        UiStorageCategory.Stickers to "488.3 KB",
                    ),
                    formattedTotal = "3.3 MB",
                    formattedDatabase = "976.6 KB",
                    formattedUploads = "0 B",
                    formattedSelected = "1.9 MB",
                ),
                selected = setOf(UiStorageCategory.Photos),
                loading = false,
            )
        )

        var style by mutableStateOf(BeyGramStyle.Material)
        setContent {
            BeyGramTheme(style = style) {
                StorageSettingsScreen(
                    state = state,
                    actions = UiStorageActions(
                        onClearSelected = { clearedSelected++ },
                        onSelectSizeLimit = {
                            selectedLimit = it
                            state = state.copy(sizeLimit = it)
                        },
                    ),
                    labels = UiStorageLabels.English,
                )
            }
        }

        for (candidate in BeyGramStyle.entries) {
            runOnIdle { style = candidate }
            onNodeWithText("3.3 MB").assertIsDisplayed()
        }
        onNodeWithText("Photos").assertIsDisplayed()
        onNodeWithText("Stickers").assertIsDisplayed()

        onNodeWithText("Clear Selected").performClick()
        onNodeWithText("Clear selected categories?").assertIsDisplayed()
        onNodeWithText("Clear").performClick()
        runOnIdle { assertEquals(1, clearedSelected) }

        onNodeWithText("5 GB").performScrollTo().performClick()
        runOnIdle { assertEquals(UiStorageSizeLimit.FiveGigabytes, selectedLimit) }
    }

    @Test
    fun activeSessionsScreenRendersDevicesDetailsAndUncertainTerminateGuard() = runDesktopComposeUiTest(600, 900) {
        val current = UiDeviceSession(
            id = 1L,
            current = true,
            kind = UiSessionDeviceKind.Windows,
            title = "ThinkPad X1",
            subtitle = "BeyGram Desktop 1.0 · Windows 11",
            activityText = "Last active: just now",
            statusText = "This device",
            device = "ThinkPad X1",
        )
        val other = UiDeviceSession(
            id = 2L,
            current = false,
            kind = UiSessionDeviceKind.Android,
            title = "Pixel 9",
            subtitle = "BeyGram 2.1 · Android 15",
            activityText = "Last active: 2h ago",
            statusText = "Unconfirmed",
            device = "Pixel 9",
            ip = "198.51.100.12",
            location = "Berlin, Germany",
            unconfirmed = true,
        )

        var state by mutableStateOf(
            UiSessionsState(
                current = current,
                others = listOf(other),
                inactiveTtlDays = 90,
                loading = false,
            )
        )
        var pickedTtl: Int? = null
        var confirmedDeviceId: Long? = null

        var style by mutableStateOf(BeyGramStyle.Material)
        setContent {
            BeyGramTheme(style = style) {
                ActiveSessionsScreen(
                    state = state,
                    actions = UiSessionsActions(
                        onOpenDetail = { id ->
                            val found = listOf(current, other).first { it.id == id }
                            state = state.copy(detailSession = found)
                        },
                        onCloseDetail = { state = state.copy(detailSession = null) },
                        onConfirmDevice = { confirmedDeviceId = it },
                        onAskTerminate = { id ->
                            state = state.copy(
                                detailSession = null,
                                targetSession = listOf(current, other).first { it.id == id },
                            )
                        },
                        onOpenTtlSheet = { state = state.copy(ttlOpen = true) },
                        onCloseTtlSheet = { state = state.copy(ttlOpen = false) },
                        onPickTtl = { days ->
                            pickedTtl = days
                            state = state.copy(ttlOpen = false, inactiveTtlDays = days)
                        },
                        onDismissTerminate = { state = state.copy(targetSession = null) },
                    ),
                    labels = UiSessionsLabels.English,
                )
            }
        }

        for (candidate in BeyGramStyle.entries) {
            runOnIdle { style = candidate }
            onNodeWithText("ThinkPad X1").assertIsDisplayed()
        }
        onNodeWithText("Pixel 9").performClick()
        onNodeWithText("198.51.100.12").assertIsDisplayed()
        onNodeWithText("Yes, it's me").performClick()
        runOnIdle { assertEquals(2L, confirmedDeviceId) }

        onNodeWithText("Terminate Session").performClick()
        onNodeWithText("Terminate session?").assertIsDisplayed()
        onNodeWithText("Terminate").assertIsEnabled()

        runOnIdle { state = state.copy(uncertain = true) }
        onNodeWithText("Terminate").assertIsNotEnabled()
        onNodeWithText("Cancel").performClick()

        onNodeWithText("If inactive for").performClick()
        onNodeWithText("6 months").performClick()
        runOnIdle { assertEquals(180, pickedTtl) }
    }
}
