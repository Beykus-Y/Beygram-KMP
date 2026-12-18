package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderLabels
import com.beykus.beygram.kmp.voicerecorder.RecordedVoiceNote
import com.beykus.beygram.kmp.voicerecorder.VoiceDraftReview
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class VoiceDraftReviewDesktopTest {
    @Test fun reviewingAndDiscardingNeverSend() = runDesktopComposeUiTest(320, 220) {
        var sent = 0
        var discarded = 0
        setContent {
            VoiceDraftReview(RecordedVoiceNote("synthetic", durationSeconds = 12, waveform = byteArrayOf(17)),
                UiVoiceRecorderLabels.English, true, onDiscard = { discarded++ }, onSend = { sent++ })
        }
        onNodeWithText("0:12").assertIsDisplayed()
        runOnIdle { assertEquals(0, sent) }
        onNodeWithText("Cancel").performClick()
        runOnIdle { assertEquals(1, discarded); assertEquals(0, sent) }
        onNodeWithText("Send").performClick()
        runOnIdle { assertEquals(1, sent) }
    }
}
