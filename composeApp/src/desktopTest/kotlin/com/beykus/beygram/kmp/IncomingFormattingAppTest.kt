package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*

/** Actual App + actual TdGateway receiving the TDLib JSON fixture on both
 * adaptive layouts. TextLayoutResult is from the platform text engine, not a
 * test-only styled span projection. */
@OptIn(ExperimentalTestApi::class)
class IncomingFormattingAppTest {
    @Test fun compactNativeFormattingPreservesTypographyAndConcealsText(): Unit = proof(360, 780, true)
    @Test fun wideNativeFormattingPreservesTypographyAndConcealsText(): Unit = proof(1520, 850, false)

    private fun proof(width: Int, height: Int, compact: Boolean): Unit = runDesktopComposeUiTest(width, height) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Тест форматирования"
            contactUsers[5] = Triple("Анна", "", "")
            chatHistories[42] = mutableListOf(
                tdMessageBase(100, 42, richFormattingFixture()),
                richCaptionFixture(),
                tdMessageBase(102, 42, formattingTextContent("Мой СЕКРЕТ", listOf(
                    formattingEntity(4, 6, "textEntityTypeSpoiler"),
                )), outgoing = true),
                tdMessageBase(103, 42, tdTextContent("Позже скрыто")),
            )
        }
        val gateway = TdGateway("fixture-incoming-formatting-app", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun bodyTag(id: Long) = if (compact && id != 101L) "compactMessageText-$id" else "messageText-$id"
        fun layout(tag: String): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(result)) }
            return result.single()
        }
        fun assertNoSpoilerBytes() {
            onAllNodesWithText("СЕКРЕТ", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithContentDescription("СЕКРЕТ", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("hidden.invalid", substring = true, useUnmergedTree = true).assertCountEquals(0)
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                exists("chatListRow-42") && gateway.replyOwner.value == 99L
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatTimeline") && exists(bodyTag(102L)) }
            onNodeWithTag("chatTimeline").performScrollToKey(100L)
            waitUntil(timeoutMillis = 8_000) { exists(bodyTag(100L)) }
            val rich = layout(bodyTag(100L)).layoutInput.text
            assertEquals(FORMATTING_FIXTURE_MASKED, rich.text)
            val bold = rich.spanStyles.single { it.start == 3 && it.end == 5 }.item
            assertEquals(FontWeight.Bold, bold.fontWeight)
            assertEquals(TextDecoration.Underline, bold.textDecoration)
            val overlap = rich.spanStyles.single { it.start == 5 && it.end == 9 }.item
            assertEquals(FontWeight.Bold, overlap.fontWeight)
            assertEquals(FontStyle.Italic, overlap.fontStyle)
            assertEquals(TextDecoration.Underline + TextDecoration.LineThrough, overlap.textDecoration)
            val monospace = rich.spanStyles.single { it.start == 10 && it.end == 13 }.item
            assertEquals(FontFamily.Monospace, monospace.fontFamily)
            assertEquals("liga=0", monospace.fontFeatureSettings)
            onNodeWithTag(bodyTag(100L), useUnmergedTree = true).assertTextEquals(FORMATTING_FIXTURE_MASKED)
            if (compact) {
                val body = onNodeWithTag(bodyTag(100L), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val meta = onNodeWithTag("compactMessageMeta-100", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertTrue(meta.top >= body.bottom - 1f || meta.left >= body.right + 4f)
            }
            onNodeWithTag("chatTimeline").performScrollToKey(101L)
            waitUntil(timeoutMillis = 8_000) { exists(bodyTag(101L)) }
            val caption = layout(bodyTag(101L)).layoutInput.text
            assertEquals(FORMATTING_FIXTURE_CAPTION, caption.text)
            assertEquals(FontWeight.Bold, caption.spanStyles.single().item.fontWeight)
            assertNoSpoilerBytes()
            waitForIdle()
            capture(onRoot(useUnmergedTree = true).captureToImage(), compact)

            // Outgoing concealed native text must not open the plain editor.
            onNodeWithTag("chatTimeline").performScrollToKey(102L)
            waitUntil(timeoutMillis = 8_000) { exists(bodyTag(102L)) }
            onNodeWithTag(bodyTag(102L), useUnmergedTree = true).performMouseInput { rightClick() }
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Копировать", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Изменить").assertDoesNotExist()
            onNodeWithText("Ответить").assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Отмена", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertNoSpoilerBytes()
            onNodeWithText("Отмена").performClick()

            // The currently opened reply bar must also stop exposing a body
            // that a subsequent native content update conceals.
            onNodeWithTag("chatTimeline").performScrollToKey(103L)
            waitUntil(timeoutMillis = 8_000) { exists(bodyTag(103L)) }
            onNodeWithTag(bodyTag(103L), useUnmergedTree = true).performMouseInput { rightClick() }
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Ответить", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Ответить").performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Позже скрыто", useUnmergedTree = true).fetchSemanticsNodes().size >= 2
            }
            val concealed = formattingTextContent("Позже скрыто", listOf(
                formattingEntity(0, "Позже скрыто".length, "textEntityTypeSpoiler"),
            ))
            native.chatHistories[42] = native.chatHistories.getValue(42).map {
                if (it["id"]?.jsonPrimitive?.long == 103L) tdMessageBase(103, 42, concealed) else it
            }.toMutableList()
            native.emitUpdate(buildJsonObject {
                put("@type", "updateMessageContent")
                put("chat_id", 42L)
                put("message_id", 103L)
                put("new_content", concealed)
            })
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Позже скрыто", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty()
            }
            onNodeWithText("Отмена").assertIsDisplayed().performClick()
            onNodeWithTag("composerField").assertIsDisplayed()
            assertTrue(native.requestsOf("editMessageText").isEmpty())
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("downloadFile").none {
                it["file_id"]?.toString() == "888"
            })
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun concealedNativeEditCancelsItsAutoFillAndRestoresOrdinaryDraft(): Unit = runDesktopComposeUiTest(360, 780) {
        val rawBody = "Сначала обычный текст"
        val ordinaryDraft = "Независимый черновик"
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Изменение форматирования"
            chatHistories[42] = mutableListOf(tdMessageBase(100, 42, tdTextContent(rawBody), outgoing = true))
            draftMessages.value = mapOf(42L to tdPlainDraftFixture(ordinaryDraft))
        }
        val gateway = TdGateway("fixture-concealed-open-editor", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun composerShows(text: String) = onAllNodes(hasTestTag("composerField") and hasText(text) and isEnabled(),
            useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun beginEdit() {
            onNodeWithTag("compactMessageText-100", useUnmergedTree = true).performMouseInput { rightClick() }
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithText("Изменить", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Изменить").performClick()
            waitUntil(timeoutMillis = 8_000) { composerShows(rawBody) }
            onNodeWithText("Редактирование").assertIsDisplayed()
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                gateway.draftIdentityVerified.value &&
                    onAllNodesWithTag("chatListRow-42").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { composerShows(ordinaryDraft) }
            beginEdit()
            // Normal cancellation also restores the unrelated ordinary draft.
            onNodeWithText("Отмена").performClick()
            waitUntil(timeoutMillis = 8_000) { composerShows(ordinaryDraft) }
            beginEdit()
            // Raw edit auto-fill was actually displayed above. A real content
            // receipt must retire it, not just redact the preview strip.
            val content = formattingTextContent(rawBody, listOf(formattingEntity(0, rawBody.length, "textEntityTypeSpoiler")))
            native.chatHistories[42] = mutableListOf(tdMessageBase(100, 42, content, outgoing = true))
            native.emitUpdate(buildJsonObject {
                put("@type", "updateMessageContent")
                put("chat_id", 42L)
                put("message_id", 100L)
                put("new_content", content)
            })
            waitUntil(timeoutMillis = 8_000) {
                composerShows(ordinaryDraft) &&
                    onAllNodesWithText(rawBody, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            onAllNodesWithContentDescription(rawBody, substring = true, useUnmergedTree = true).assertCountEquals(0)
            onNodeWithText("Редактирование").assertDoesNotExist()
            onNodeWithTag("composerField", useUnmergedTree = true).assertIsEnabled()
            assertTrue(native.requestsOf("editMessageText").isEmpty())
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            // Explicit ordinary send is allowed, but only the independent
            // restored draft may reach the transport, never the old edit body.
            onNodeWithTag("composerSend", useUnmergedTree = true).assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { native.requestsOf("sendMessage").size == 1 }
            val sent = native.requestsOf("sendMessage").single().getValue("input_message_content").jsonObject
                .getValue("text").jsonObject.getValue("text").jsonPrimitive.content
            assertEquals(ordinaryDraft, sent)
            assertTrue(native.requestsOf("editMessageText").isEmpty())
            assertTrue(native.requestsOf("setChatDraftMessage").none { it.toString().contains(rawBody) })
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    private fun capture(frame: ImageBitmap, compact: Boolean) {
        val path = File("build/reports/chat-media-frames",
            if (compact) "incoming-formatting-compact.png" else "incoming-formatting-wide.png")
        path.parentFile.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        check(ImageIO.write(rgb, "png", path))
    }
}
