package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderActions
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderState
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderBar
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class VoiceRecorderUiTest {

    @Test
    fun voiceRecorderBarDisplaysDockWaveformTimerAndSendCancelWhenLocked() = runDesktopComposeUiTest(480, 140) {
        var state by mutableStateOf(UiVoiceRecorderState())
        var lockedSendCount = 0
        var lockedCancelCount = 0

        setContent {
            BeyGramTheme {
                VoiceRecorderBar(
                    state = state,
                    actions = UiVoiceRecorderActions(
                        onStart = { state = state.copy(active = true) },
                        onAccessibleStart = { state = state.copy(active = true, locked = true, elapsedMs = 5_200L, liveAmplitudes = listOf(0.2f, 0.8f, 0.5f)) },
                        onLock = { state = state.copy(locked = true) },
                        onCanceling = { state = state.copy(canceling = it) },
                        onRelease = {},
                        onFinishLocked = {
                            lockedSendCount++
                            state = UiVoiceRecorderState()
                        },
                        onDiscardLocked = {
                            lockedCancelCount++
                            state = UiVoiceRecorderState()
                        },
                    ),
                )
            }
        }

        // Accessible click starts and locks recording
        onNodeWithTag("voice_recording_control_button").performClick()
        onNodeWithText("0:05").assertIsDisplayed()
        onNodeWithText("Отправить").assertIsDisplayed()
        onNodeWithText("Отмена").assertIsDisplayed()

        onNodeWithText("Отправить").performClick()
        runOnIdle { assertEquals(1, lockedSendCount) }

        onNodeWithTag("voice_recording_control_button").performClick()
        onNodeWithText("Отмена").performClick()
        runOnIdle { assertEquals(1, lockedCancelCount) }
    }
}
