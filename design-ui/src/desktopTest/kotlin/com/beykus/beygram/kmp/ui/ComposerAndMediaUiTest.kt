package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderActions
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderState
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderInlineDock
import com.beykus.beygram.kmp.ui.voicerecorder.liveWaveformLevel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ComposerAndMediaUiTest {
    private val chat = UiChat(42, "Studio", "Hi")

    @Test
    fun composerInlineRecordingReplacesInputRowWithoutDuplicatingControls() = runDesktopComposeUiTest(560, 460) {
        var recording by mutableStateOf(false)
        var started = 0
        var sent = 0
        var cancelled = 0
        setContent {
            BeyGramTheme {
                ChatWorkspace(
                    state = ChatWorkspaceState(listOf(chat), 42, listOf(UiMessage(1, "Hello", false))),
                    actions = ChatWorkspaceActions({}, {}, { _, _ -> }, startVoiceMessage = { started++ }),
                    hooks = ChatWorkspaceHooks(
                        composerVoiceActive = recording,
                        voiceRecorderSlot = {
                            VoiceRecorderInlineDock(
                                state = UiVoiceRecorderState(
                                    active = true,
                                    locked = true,
                                    elapsedMs = 7_000L,
                                    liveAmplitudes = listOf(0.2f, 0.9f, 0.4f, 0.7f, 0.55f, 0.85f),
                                ),
                                actions = UiVoiceRecorderActions(
                                    onStart = {},
                                    onLock = {},
                                    onCanceling = {},
                                    onRelease = {},
                                    onFinishLocked = { sent++; recording = false },
                                    onDiscardLocked = { cancelled++; recording = false },
                                ),
                            )
                        },
                    ),
                )
            }
        }
        // The recorder slot is not rendered above the composer while idle.
        onNodeWithTag("voiceRecorderInline").assertDoesNotExist()
        onNodeWithContentDescription("Голосовое сообщение").performClick()
        runOnIdle { assertEquals(1, started); recording = true }
        waitForIdle()
        // Recording replaces the composer contents in place: text input and mic button are gone.
        onNode(hasSetTextAction()).assertDoesNotExist()
        onNodeWithContentDescription("Голосовое сообщение").assertDoesNotExist()
        onNodeWithTag("voiceRecorderInline").assertIsDisplayed()
        onNodeWithText("0:07").assertIsDisplayed()
        onNodeWithTag("voiceRecorderTimer").assertIsDisplayed()
        onNodeWithTag("voiceRecorderCancel").assertIsDisplayed()
        onNodeWithTag("voiceRecorderSend").assertIsDisplayed()
        onNodeWithTag("voiceRecorderSend").performClick()
        runOnIdle { assertEquals(1, sent) }
        waitForIdle()
        onNode(hasSetTextAction()).assertIsDisplayed()
        onNodeWithTag("voiceRecorderInline").assertDoesNotExist()
    }

    @Test
    fun inlineRecorderShowsLiveWaveformAndPulsingDot() = runDesktopComposeUiTest(460, 110) {
        setContent {
            BeyGramTheme {
                Box(Modifier.padding(16.dp)) {
                    VoiceRecorderInlineDock(
                        state = UiVoiceRecorderState(
                            active = true,
                            locked = true,
                            elapsedMs = 4_200L,
                            liveAmplitudes = listOf(0.3f, 0.85f, 0.5f, 0.95f, 0.4f, 0.7f),
                        ),
                        actions = UiVoiceRecorderActions({}, {}, {}, {}, {}, {}),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithContentDescription("Уровень записи").assertIsDisplayed()
        onNodeWithText("0:04").assertIsDisplayed()
        // The waveform phase and pulse use an infinite transition in the live app; the pure
        // level function proves bar heights respond to both amplitude and animation phase.
        val phaseA = (0 until 12).map { i -> liveWaveformLevel(0.7f, phase = 0.2f, index = i) }
        val phaseB = (0 until 12).map { i -> liveWaveformLevel(0.7f, phase = 1.6f, index = i) }
        assertTrue(phaseA.toSet().size > 3, "Bars must vary in height, not be flat sticks")
        assertTrue(phaseA.indices.any { kotlin.math.abs(phaseA[it] - phaseB[it]) > 0.05f }, "Waveform must change with phase")
    }

    @Test
    fun photoBubbleRendersThumbnailCaptionBelowAndOpensViewer() = runDesktopComposeUiTest(620, 520) {
        val image = ImageBitmap(120, 80).also {
            val canvas = Canvas(it)
            canvas.drawRect(Rect(0f, 0f, 120f, 80f), Paint().apply { color = Color.Blue })
            canvas.drawRect(Rect(0f, 0f, 60f, 80f), Paint().apply { color = Color.Red })
        }
        val thumbRef = UiMediaRef(42, 3, UiMediaKind.Thumbnail, 1_000, 120, 80, allowed = true)
        val fileRef = UiMediaRef(42, 2, UiMediaKind.Photo, 5_000, 120, 80, allowed = true)
        val loads = mutableListOf<Int>()
        val fullState = MutableStateFlow<UiMediaState>(UiMediaState.Cached(image))
        val thumbState = MutableStateFlow<UiMediaState>(UiMediaState.Downloading(5,100))
        val loader = UiMediaLoader { ref ->
            loads += ref.file
            if (ref == fileRef) fullState else thumbState
        }
        setContent {
            CompositionLocalProvider(LocalChatMediaLoader provides loader) {
                BeyGramTheme {
                    ChatWorkspace(
                        state = ChatWorkspaceState(
                            listOf(chat), 42,
                            listOf(
                                UiMessage(
                                    10, "Photo caption below", false,
                                    media = UiChatMedia(UiMediaKind.Photo, fileRef, thumbRef, null, null),
                                ),
                            ),
                        ),
                        actions = ChatWorkspaceActions({}, {}, { _, _ -> }),
                    )
                }
            }
        }
        onNodeWithTag("photoPreviewPlaceholder").assertIsDisplayed()
        val loadingBounds = onNodeWithTag("photoPreviewPlaceholder").fetchSemanticsNode().boundsInRoot
        runOnIdle { thumbState.value = UiMediaState.Cached(image) }
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithContentDescription("Фото").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithContentDescription("Фото").assertIsDisplayed()
        onNodeWithText("Photo caption below").assertIsDisplayed()
        onNodeWithText("View photo").assertDoesNotExist()
        onNodeWithText("Photo").assertDoesNotExist()
        val previewBounds = onNodeWithContentDescription("Фото").fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(loadingBounds.width-previewBounds.width) <= 1f)
        assertTrue(kotlin.math.abs(loadingBounds.height-previewBounds.height) <= 1f)
        val captionBounds = onNodeWithText("Photo caption below").fetchSemanticsNode().boundsInRoot
        assertTrue(captionBounds.top >= previewBounds.bottom - 1f, "Caption must sit below the photo preview")
        runOnIdle {
            assertTrue(3 in loads, "Thumbnail should load for the preview")
            assertTrue(2 !in loads, "Full photo should wait for the viewer")
        }
        onNodeWithContentDescription("Фото").performClick()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("photoViewerImage").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("photoViewerImage").assertIsDisplayed()
        runOnIdle { assertEquals(1, loads.count { it == 2 }, "Opening the viewer loads only the full photo") }
        onNodeWithTag("photoZoomLevel").assertIsDisplayed()
        onNodeWithText("100%").assertIsDisplayed()
        onNodeWithTag("photoZoomOut").assertIsNotEnabled()
        onNodeWithTag("photoZoomIn").assertIsEnabled().performClick()
        onNodeWithText("150%").assertIsDisplayed()
        onNodeWithTag("photoZoomIn").performClick()
        onNodeWithText("225%").assertIsDisplayed()

        // Actual rendered pixels, not just a state label: drag the zoomed split-color
        // synthetic photo right so a point on the blue half becomes red.
        val viewport = onNodeWithTag("photoZoomViewport")
        fun sampleColor(): Int {
            val frame = viewport.captureToImage()
            val pixels = IntArray(1)
            frame.readPixels(pixels, startX = (frame.width * 0.55f).toInt(),
                startY = frame.height / 2, width = 1, height = 1)
            return pixels[0]
        }
        fun red(pixel: Int) = (pixel ushr 16) and 255
        fun blue(pixel: Int) = pixel and 255
        val before = sampleColor()
        assertTrue(blue(before) > red(before), "Before dragging, the sampled point is blue")
        viewport.performMouseInput {
            moveTo(center)
            press()
            moveTo(center + Offset(width * 0.12f, 0f))
            moveTo(center + Offset(width * 0.30f, 0f))
            release()
        }
        waitForIdle()
        val after = sampleColor()
        assertTrue(red(after) > blue(after), "Mouse pan moves the actual rendered photo")
        runOnIdle { assertEquals(1, loads.count { it == 2 }, "Zoom/pan must not fetch again") }

        // Revocation through the current loader immediately removes the drawable and
        // its transform. A later allowed state (even the same bitmap) starts at 1x.
        runOnIdle { fullState.value = UiMediaState.Unavailable }
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("photoViewerError").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("photoViewerImage").assertDoesNotExist()
        onNodeWithTag("photoZoomLevel").assertDoesNotExist()
        runOnIdle { fullState.value = UiMediaState.Cached(image) }
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("photoZoomLevel").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("100%").assertIsDisplayed()
        onNodeWithTag("photoZoomOut").assertIsNotEnabled()
        onNodeWithTag("photoZoomIn").performClick()
        onNodeWithText("150%").assertIsDisplayed()
        onNodeWithText("Закрыть фото").performClick()
        onNodeWithTag("photoZoomLevel").assertDoesNotExist()
        onNodeWithTag("photoPreviewImage").performClick()
        waitUntil(timeoutMillis = 3_000) {
            onAllNodesWithTag("photoZoomLevel").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("100%").assertIsDisplayed()
    }

    @Test
    fun voiceMessageBubbleShowsRoundPlayPauseWaveformAndDuration() = runDesktopComposeUiTest(560, 360) {
        val ref = UiMediaRef(42, 9, UiMediaKind.Voice, 5_000, 0, 0, allowed = true, message = 11)
        var toggles = 0
        var voiceState by mutableStateOf(UiVoiceState())
        setContent {
            CompositionLocalProvider(
                LocalChatVoiceControls provides UiVoiceControls(active = ref, state = voiceState) { toggles++ },
            ) {
                BeyGramTheme {
                    ChatWorkspace(
                        state = ChatWorkspaceState(
                            listOf(chat), 42,
                            listOf(UiMessage(11, "", false, media = UiChatMedia(UiMediaKind.Voice, ref, null, null, 5))),
                        ),
                        actions = ChatWorkspaceActions({}, {}, { _, _ -> }),
                    )
                }
            }
        }
        // Idle bubble: round Play control, waveform, duration from the message.
        onNodeWithContentDescription("Воспроизвести голосовое сообщение").assertIsDisplayed()
        onNodeWithTag("voiceNotePlayPause").assertIsDisplayed()
        val transportBounds = onNodeWithTag("voiceNotePlayPause").fetchSemanticsNode().boundsInRoot
        val density = onNodeWithTag("voiceNotePlayPause").fetchSemanticsNode().layoutInfo.density
        assertTrue(transportBounds.width >= with(density) { 48.dp.toPx() } - 1f)
        assertTrue(transportBounds.height >= with(density) { 48.dp.toPx() } - 1f)
        onNodeWithContentDescription("Аудиодорожка").assertIsDisplayed()
        onNodeWithText("0:05").assertIsDisplayed()
        onNodeWithText("Голосовое сообщение").assertDoesNotExist()
        onNodeWithText("Воспроизвести голосовое сообщение").assertDoesNotExist()
        onNodeWithContentDescription("Воспроизвести голосовое сообщение").performClick()
        runOnIdle { assertEquals(1, toggles) }

        // Playing bubble: Pause icon + position / duration clock.
        runOnIdle { voiceState = UiVoiceState(playing = true, positionMs = 1_000, durationMs = 5_000) }
        waitForIdle()
        onNodeWithContentDescription("Пауза голосового сообщения").assertIsDisplayed()
        onNodeWithText("0:01 / 0:05").assertIsDisplayed()
        onNodeWithContentDescription("Пауза голосового сообщения").performClick()
        runOnIdle { assertEquals(2, toggles) }
    }

    @Test
    fun emptyMessagesWithoutSupportedMediaRenderFallbackInsteadOfEmptyBubbles() = runDesktopComposeUiTest(520, 380) {
        setContent {
            BeyGramTheme {
                ChatWorkspace(
                    state = ChatWorkspaceState(
                        listOf(chat), 42,
                        listOf(
                            UiMessage(20, "", false, timeLabel = "10:42"),
                            UiMessage(21, "", true, timeLabel = "10:43", read = true),
                        ),
                    ),
                    actions = ChatWorkspaceActions({}, {}, { _, _ -> }),
                    hooks = ChatWorkspaceHooks(messageCustomMedia = { false }),
                )
            }
        }
        onAllNodesWithText("Вложение").assertCountEquals(2)
        onNodeWithText("10:42").assertIsDisplayed()
        onNodeWithText("10:43").assertIsDisplayed()
    }
}
