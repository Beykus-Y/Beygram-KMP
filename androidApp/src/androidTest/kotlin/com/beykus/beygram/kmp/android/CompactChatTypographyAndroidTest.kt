package com.beykus.beygram.kmp.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Calendar

/**
 * Actual Android Compose App, offline gateway, same authored seven-message
 * fixture from CompactNativeHistoryDateAppTest and original editorial harness.
 * Font resolution belongs to this Android emulator; not a Linux-font mock.
 */
@RunWith(AndroidJUnit4::class)
class CompactChatTypographyAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactLiquidGlassUsesSourceFamilyTrackingAndReadableMetadata(): Unit = with(compose) {
        val gateway = TypographyFixture()
        val fontScale = mutableStateOf(1f)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Light:LiquidGlass"
            override fun write(record: String) {}
        }
        setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,fontScale.value)) {
                App(gateway,appearanceStore=appearance,enableNotifications=false)
            }
        }
        fun exists(tag: String) = onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        fun layout(tag: String): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(result)) }
            return result.single()
        }
        fun checkStyle(result: TextLayoutResult, size: androidx.compose.ui.unit.TextUnit) {
            assertEquals(FontFamily.Default,result.layoutInput.style.fontFamily)
            assertEquals((-0.05).sp,result.layoutInput.style.letterSpacing)
            assertEquals(size,result.layoutInput.style.fontSize)
        }
        waitUntil(timeoutMillis=8_000) { exists("chatListRow-42") }
        checkStyle(layout("compactListTitle-42"),16.sp)
        onNodeWithTag("chatListRow-42").performClick()
        waitUntil(timeoutMillis=8_000) { exists("compactMessageText-7") && exists("compactMessageTime-7") }
        val text = layout("compactMessageText-7")
        val time = layout("compactMessageTime-7")
        checkStyle(text,16.sp)
        assertEquals(22.sp,text.layoutInput.style.lineHeight)
        checkStyle(time,12.sp)
        assertEquals(FontWeight.Medium,time.layoutInput.style.fontWeight)
        checkStyle(layout("chatHeaderTitle"),17.sp)
        checkStyle(layout("chatHeaderStatus"),13.sp)
        onNodeWithTag("compactComposerPill").assertIsDisplayed()
        waitForIdle()
        val capture = onRoot(useUnmergedTree=true).captureToImage().asAndroidBitmap()
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.filesDir,"compact-chat-typography-android.png").outputStream().use {
                check(capture.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { capture.recycle() }
        // Large-font stress uses the real Android text/layout engine and the
        // actual compact viewport. No system font scale mutation.
        runOnIdle { fontScale.value=2f }
        waitForIdle()
        checkStyle(layout("chatHeaderTitle"),17.sp)
        val minHitPx = 48f * activity.resources.displayMetrics.density
        for (tag in listOf("chatBackButton","chatHeaderOverflow","chatHeaderProfile")) {
            val target = onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Target $tag keeps a 48dp hit area",target.width >= minHitPx-0.5f && target.height >= minHitPx-0.5f)
        }
        onNodeWithTag("chatTimeline").performScrollToNode(hasTestTag("compactMessageText-7"))
        val body = onNodeWithTag("compactMessageText-7",useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val meta = onNodeWithTag("compactMessageMeta-7",useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Large-font metadata never overlaps the message",meta.top >= body.bottom-1f || meta.left >= body.right)
    }
}

private class TypographyFixture : Telegram {
    private val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY,10); set(Calendar.MINUTE,0); set(Calendar.SECOND,0); set(Calendar.MILLISECOND,0)
    }
    private val dayB = today.timeInMillis / 1000L
    private val dayA = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR,-1) }.timeInMillis/1000L
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity=1)
    override val supportsOlderHistory: Boolean get() = true
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline typography fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline typography fixture")
    override suspend fun chats() = listOf(ChatRow(42,"Лена"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = listOf(
        TextRow(1,"Снимем бухту?",false,sentAtEpochSeconds=dayA),
        TextRow(2,"И лес у воды.",false,sentAtEpochSeconds=dayA+26),
        TextRow(3,"Договорились.",true,sentAtEpochSeconds=dayA+69),
        TextRow(4,"Встречаемся у маяка.",true,sentAtEpochSeconds=dayB+10),
        TextRow(5,"Камеру беру.",true,sentAtEpochSeconds=dayB+52),
        TextRow(6,"Я уже на берегу.",false,sentAtEpochSeconds=dayB+110),
        TextRow(7,"Свет отличный 🌊",false,sentAtEpochSeconds=dayB+147),
    )
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline typography fixture")
    override suspend fun shutdown() {}
    override fun close() {}
}
