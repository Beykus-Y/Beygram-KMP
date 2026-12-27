package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.*

/** Actual compact App, actual TdGateway and synthetic TDLib transport.
 * Text fixture is the Russian source of Android AppearancePreview at 776251b.
 * Unlike that decorative preview, the quote is an exact substring. */
@OptIn(ExperimentalTestApi::class)
class TimelineReplyAppTest {
    @Test fun compactReplyShowsInsideBubbleAndDisappearsOnTargetDelete(): Unit = runDesktopComposeUiTest(360, 780) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Анна"
            contactUsers[5] = Triple("Анна", "", "")
            chatHistories[42] = mutableListOf(
                tdMessageBase(100, 42, tdTextContent(REPLY_FIXTURE_INCOMING)),
                JsonObject(localReplyFixture(101, 42, 100) + ("date" to JsonPrimitive(1_700_086_400))),
            )
        }
        val gateway = TdGateway("fixture-compact-timeline-reply", native, GhostModeController())
        val mounted = mutableStateOf(true)
        // Supply the same explicit picker contract as a production host; cancellation
        // must not stage or send any document in the offline fixture.
        val chooserCalls = AtomicInteger()
        val chooser = DocumentChooser { chooserCalls.incrementAndGet(); null }
        val appearance = object : AppearanceStore {
            override fun read() = "1:Light:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, documentChooser = chooser, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                exists("chatListRow-42") && gateway.replyOwner.value == 99L
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("timelineReplyQuote") }
            onNodeWithTag("timelineReplyTitle", useUnmergedTree = true).assertTextEquals("Анна")
            onNodeWithTag("timelineReplyText", useUnmergedTree = true).assertTextEquals(REPLY_FIXTURE_QUOTE)
            // The compact M3 source style is applied to the real native-verified
            // quote; explicit 13sp/17sp overrides stay intact.
            fun quoteLayout(tag: String): TextLayoutResult {
                val layouts = mutableListOf<TextLayoutResult>()
                onNodeWithTag(tag, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
                return layouts.single()
            }
            for (tag in listOf("timelineReplyTitle", "timelineReplyText")) {
                val style = quoteLayout(tag).layoutInput.style
                assertEquals(FontFamily.Default, style.fontFamily)
                assertEquals(0.5.sp, style.letterSpacing)
                assertEquals(13.sp, style.fontSize)
            }
            assertEquals(17.sp, quoteLayout("timelineReplyText").layoutInput.style.lineHeight)
            // Native timestamps cross a real message-day boundary. The actual
            // compact date and quote must use the same source typography.
            val chapter = quoteLayout("historyDateLabel-101").layoutInput.style
            assertEquals(FontFamily.Default, chapter.fontFamily)
            assertEquals(0.5.sp, chapter.letterSpacing)
            assertEquals(13.sp, chapter.fontSize)
            onNodeWithText("RAW_CACHED_REPLY_MUST_NOT_LEAK").assertDoesNotExist()
            onNodeWithTag("timelineReplyQuote", useUnmergedTree = true).assertIsDisplayed().assertHasNoClickAction()
            val quote = onNodeWithTag("timelineReplyQuote", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            // Exercise the real #69 compact renderer and metadata measurement,
            // not a wide bubble which happens to show the same text.
            fun compactBounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val bubble = compactBounds("compactMessageBubble-101")
            val chapterBounds = compactBounds("historyDate-101")
            assertTrue(chapterBounds.bottom <= bubble.top + 1f, "Day chapter precedes its reply bubble")
            val body = compactBounds("compactMessageText-101")
            val meta = compactBounds("compactMessageMeta-101")
            assertEquals(346f, bubble.right, 1f)
            assertTrue(bubble.width <= 292f)
            assertTrue(quote.bottom <= body.top && quote.left <= body.left,
                "Quote is inside the same outgoing bubble before its text")
            for (bounds in listOf(quote, body, meta)) {
                assertTrue(bounds.left >= bubble.left && bounds.right <= bubble.right &&
                    bounds.top >= bubble.top && bounds.bottom <= bubble.bottom,
                    "Reply, body and metadata must remain inside the measured bubble")
            }
            assertTrue(meta.top >= body.bottom - 1f || meta.left >= body.right + 4f,
                "The #69 time/check row must not overlap the text")
            assertTrue(meta.top >= quote.bottom)
            compactBounds("compactComposerPill")
            val attach = compactBounds("compactComposerAttach")
            assertEquals(48f, attach.width, 1f)
            assertEquals(48f, attach.height, 1f)
            val attachButton = onNodeWithTag("compactComposerAttach", useUnmergedTree = true)
                .assertHasClickAction().assertIsEnabled()
            attachButton.performClick()
            waitUntil(conditionDescription = "actual picker invoked once", timeoutMillis = 8_000) { chooserCalls.get() == 1 }
            waitForIdle()
            assertEquals(1, chooserCalls.get())
            onNodeWithTag("composerField").assertIsDisplayed()
            waitForIdle()
            capture(onRoot(useUnmergedTree = true).captureToImage())

            val before = native.requestsOf("getUser").count { it["user_id"]?.toString() == "5" }
            runBlocking {
                val receipt = async(start = CoroutineStart.UNDISPATCHED) { gateway.changedChats.first { it == 88L } }
                native.emitContent(88, 100, "Unrelated synthetic update")
                withTimeout(3_000) { receipt.await() }
            }
            waitForIdle()
            onNodeWithTag("timelineReplyText", useUnmergedTree = true).assertTextEquals(REPLY_FIXTURE_QUOTE)
            assertEquals(before, native.requestsOf("getUser").count { it["user_id"]?.toString() == "5" },
                "Unrelated traffic cannot force another reply hydration")
            native.emitDelete(42, listOf(100))
            waitUntil(timeoutMillis = 8_000) { !exists("timelineReplyQuote") }
            onNodeWithText(REPLY_FIXTURE_OUTGOING).assertIsDisplayed()
            onNodeWithTag("composerField").assertIsDisplayed()
            assertTrue(native.requestsOf("sendMessage").isEmpty())
            assertTrue(native.requestsOf("downloadFile").isEmpty())
            assertTrue(native.requestsOf("getRepliedMessage").isEmpty())
        } finally {
            try { runOnIdle { mounted.value = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    private fun capture(frame: ImageBitmap) {
        val dir = System.getenv("BEYGRAM_REPLY_EVIDENCE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        check(ImageIO.write(rgb, "png", File(dir, "compact-timeline-reply.png")))
    }
}
