package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.awt.image.BufferedImage
import java.io.File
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
                localReplyFixture(101, 42, 100),
            )
        }
        val gateway = TdGateway("fixture-compact-timeline-reply", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read() = "1:Light:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(timeoutMillis = 8_000) {
                exists("chatListRow-42") && gateway.replyOwner.value == 99L
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("timelineReplyQuote") }
            onNodeWithTag("timelineReplyTitle", useUnmergedTree = true).assertTextEquals("Анна")
            onNodeWithTag("timelineReplyText", useUnmergedTree = true).assertTextEquals(REPLY_FIXTURE_QUOTE)
            onNodeWithText("RAW_CACHED_REPLY_MUST_NOT_LEAK").assertDoesNotExist()
            onNodeWithTag("timelineReplyQuote", useUnmergedTree = true).assertIsDisplayed().assertHasNoClickAction()
            val quote = onNodeWithTag("timelineReplyQuote", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val body = onNodeWithText(REPLY_FIXTURE_OUTGOING, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Quote is inside the same outgoing body before its text", quote.bottom <= body.top && quote.left <= body.left)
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
