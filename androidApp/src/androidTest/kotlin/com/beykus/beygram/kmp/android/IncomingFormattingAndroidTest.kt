package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ui.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Actual Android text/layout engine and App, already-redacted projection
 * matching NativeMessageTextTest's decoded TDLib input. No real account. */
@RunWith(AndroidJUnit4::class)
class IncomingFormattingAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactNativeProjectionRendersOverlappingStylesAndMaskedText(): Unit = with(compose) {
        val gateway = FormattingProjectionFixture()
        val appearance = object : AppearanceStore {
            override fun read() = "1:Dark:Material"
            override fun write(record: String) {}
        }
        setContent { App(gateway, appearanceStore = appearance, enableNotifications = false) }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") }
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("compactMessageText-100") }
        val node = onNodeWithTag("compactMessageText-100", useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        node.assertIsDisplayed().assertTextEquals("🙂 Жирный код ••••••")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        val annotated = layouts.single().layoutInput.text
        assertEquals("🙂 Жирный код ••••••", annotated.text)
        val overlap = annotated.spanStyles.single { it.start == 5 && it.end == 9 }.item
        assertEquals(FontWeight.Bold, overlap.fontWeight)
        assertEquals(FontStyle.Italic, overlap.fontStyle)
        assertEquals(TextDecoration.Underline + TextDecoration.LineThrough, overlap.textDecoration)
        assertEquals(FontFamily.Monospace, annotated.spanStyles.single { it.start == 10 && it.end == 13 }.item.fontFamily)
        onAllNodesWithText("СЕКРЕТ", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithContentDescription("СЕКРЕТ", substring = true, useUnmergedTree = true).assertCountEquals(0)
        val body = node.fetchSemanticsNode().boundsInRoot
        val meta = onNodeWithTag("compactMessageMeta-100", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Text and actual metadata do not overlap", meta.top >= body.bottom - 1f || meta.left >= body.right)
        onNodeWithTag("composerField").assertIsDisplayed()
        waitForIdle()
        val bitmap = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.filesDir, "compact-incoming-formatting.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }
}

private class FormattingProjectionFixture : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = emptyFlow<Long>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline formatting fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline formatting fixture")
    override suspend fun chats() = listOf(ChatRow(42, "Тест форматирования"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(
        TextRow(100, "🙂 Жирный код ••••••", false, sentAtEpochSeconds = 1_700_000_000L,
            textStyles = listOf(
                TimelineTextSpan(3, 9, TimelineTextStyle.Bold),
                TimelineTextSpan(5, 9, TimelineTextStyle.Italic),
                TimelineTextSpan(3, 9, TimelineTextStyle.Underline),
                TimelineTextSpan(5, 9, TimelineTextStyle.Strike),
                TimelineTextSpan(10, 13, TimelineTextStyle.Code),
            ), hasConcealedText = true),
    )
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline formatting fixture")
    override suspend fun shutdown() {}
    override fun close() {}
}
