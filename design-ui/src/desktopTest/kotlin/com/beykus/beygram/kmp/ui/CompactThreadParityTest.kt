package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.interactions.MessageReplyEditBar
import com.beykus.beygram.kmp.ui.interactions.UiReplyPreview
import kotlin.test.*
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class CompactThreadParityTest {
    @Test fun sourceShapesAndCadenceKeepExactThreeImplementedStyles() {
        assertEquals(RoundedCornerShape(6.dp,6.dp,2.dp,6.dp),compactThreadBubbleShape(true,classicGeometry))
        assertEquals(RoundedCornerShape(18.dp,18.dp,18.dp,4.dp),compactThreadBubbleShape(false,material3Geometry))
        assertEquals(RoundedCornerShape(20.dp,20.dp,8.dp,20.dp),compactThreadBubbleShape(true,glassGeometry))
        assertEquals(0.dp,compactThreadCadence(true,false))
        assertEquals(8.dp,compactThreadCadence(false,false))
        assertEquals(12.dp,compactThreadCadence(false,true))
        val classic = compactChatTextStyle(classicGeometry)
        val material = compactChatTextStyle(material3Geometry)
        val glass = compactChatTextStyle(glassGeometry)
        assertEquals(listOf(0.sp,0.5.sp,(-0.05).sp),listOf(classic.letterSpacing,material.letterSpacing,glass.letterSpacing))
        assertEquals(listOf(24.sp,24.sp,21.sp),listOf(classic.lineHeight,material.lineHeight,glass.lineHeight))
        listOf(classic,material,glass).forEach {
            assertEquals(FontFamily.Default,it.fontFamily)
            assertEquals(FontWeight.Normal,it.fontWeight)
        }
    }

    @Test fun compactThreadUsesSourceBubbleGeometryMeasuredTimesAndSeparateComposerControls() = runDesktopComposeUiTest(360,780) {
        val chat = UiChat(42,"Anna","Fixture",statusText="online")
        var style by mutableStateOf(BeyGramStyle.Material)
        var mode by mutableStateOf(BeyGramThemeMode.Light)
        var fontScale by mutableStateOf(1f)
        var width by mutableStateOf(360)
        var messages by mutableStateOf(listOf(
            UiMessage(1,"Hi! What do you think of the new theme?",false,timeLabel="12:40"),
            UiMessage(2,"Still looking, it feels calm",true,timeLabel="12:41",read=true),
            UiMessage(3,"Here is the first mockup",false,timeLabel="12:41"),
            UiMessage(4,"OK",true,timeLabel="12:42"),
        ))
        var reply by mutableStateOf<UiReplyPreview?>(null)
        var attach = 0
        var voice = 0
        val sent = mutableListOf<String>()
        var expectedIncoming = 0
        var expectedOutgoing = 0
        setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,fontScale)) {
                BeyGramTheme(mode,style) {
                    val palette = compactChatPalette(workspacePalette.current)
                    SideEffect { expectedIncoming=palette.incomingBubble.toArgb(); expectedOutgoing=palette.outgoingBubble.toArgb() }
                    Box(Modifier.width(width.dp).fillMaxHeight()) {
                        ChatWorkspace(
                            ChatWorkspaceState(listOf(chat),chat.id,messages),
                            ChatWorkspaceActions({},{},{_,text -> sent.add(text); Unit},
                                attachDocument={ attach++ },startVoiceMessage={ voice++ }),
                            labels=ChatLabels.English,
                            hooks=ChatWorkspaceHooks(composerTopSlot={ MessageReplyEditBar(reply,{ reply=null }) }),
                        )
                    }
                }
            }
        }
        fun bounds(tag: String) = onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun layout(tag: String): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                check(it(result))
            }
            return result.single()
        }
        for (requested in BeyGramStyle.entries) {
            runOnIdle { style=requested }
            val tracking = when (requested) {
                BeyGramStyle.MaterialClassic -> 0.sp
                BeyGramStyle.Material -> 0.5.sp
                BeyGramStyle.LiquidGlass -> (-0.05).sp
            }
            val textStyle = layout("compactMessageText-4").layoutInput.style
            val metaStyle = layout("compactMessageTime-4").layoutInput.style
            val titleStyle = layout("chatHeaderTitle").layoutInput.style
            val statusStyle = layout("chatHeaderStatus").layoutInput.style
            for (typography in listOf(textStyle,metaStyle,titleStyle,statusStyle)) {
                assertEquals(tracking,typography.letterSpacing)
                assertEquals(FontFamily.Default,typography.fontFamily)
            }
            assertEquals(16.sp,textStyle.fontSize)
            assertEquals(22.sp,textStyle.lineHeight)
            assertEquals(12.sp,metaStyle.fontSize)
            assertEquals(FontWeight.Medium,metaStyle.fontWeight)
            assertEquals(17.sp,titleStyle.fontSize)
            assertEquals(13.sp,statusStyle.fontSize)
            val first = bounds("compactMessageBubble-1")
            val second = bounds("compactMessageBubble-2")
            val longBody = bounds("compactMessageText-1")
            val longMeta = bounds("compactMessageMeta-1")
            val shortBody = bounds("compactMessageText-4")
            val shortMeta = bounds("compactMessageMeta-4")
            assertEquals(14f,first.left,1f)
            assertEquals(346f,second.right,1f)
            assertEquals(12f,second.top-first.bottom,1f)
            assertTrue(first.width <= 292f && second.width <= 292f)
            assertTrue(longMeta.top >= longBody.bottom - 1f,"Long text must reserve its own metadata row")
            assertTrue(shortMeta.left >= shortBody.right + 4f,"Short text and timestamp fit without overlap")
            val paperclip = bounds("compactComposerAttach")
            val field = bounds("compactComposerPill")
            val record = onNodeWithContentDescription("Голосовое сообщение",useUnmergedTree=true).assertIsEnabled().fetchSemanticsNode().boundsInRoot
            assertEquals(48f,paperclip.width,1f)
            assertEquals(48f,record.width,1f)
            assertTrue(field.left-paperclip.right >= 7f && record.left-field.right >= 7f)
            assertEquals(paperclip.bottom,record.bottom,1f)
            // Actual composed pixels, not a mockup: the straight bubble edge is
            // filled with its role and not a bright desktop GLASS control rim.
            onRoot().captureToImage()
            val frame = onRoot().captureToImage()
            val pixels = IntArray(1)
            frame.readPixels(pixels,startX=first.left.toInt()+2,startY=((first.top+first.bottom)/2).toInt(),width=1,height=1)
            assertEquals(expectedIncoming,pixels.single())
            frame.readPixels(pixels,startX=second.left.toInt()+2,startY=((second.top+second.bottom)/2).toInt(),width=1,height=1)
            assertEquals(expectedOutgoing,pixels.single())
            capture("compact-thread-${requested.name.lowercase()}-light",frame)
        }
        runOnIdle { mode=BeyGramThemeMode.Dark; style=BeyGramStyle.LiquidGlass }
        bounds("compactMessageBubble-4")
        capture("compact-thread-glass-dark",onRoot().captureToImage())
        onNodeWithTag("compactComposerAttach").performClick()
        onNodeWithContentDescription("Голосовое сообщение").performClick()
        runOnIdle { assertEquals(1,attach); assertEquals(1,voice); reply=UiReplyPreview("Anna","What do you think of this theme?") }
        bounds("compactReplyPreview")
        onNodeWithTag("composerField").performTextInput("Actual fixture reply")
        val send = bounds("composerSend")
        assertEquals(48f,send.width,1f)
        capture("compact-thread-reply-composer",onRoot().captureToImage())
        onNodeWithText("Отмена").performClick()
        onNodeWithTag("composerField").assertTextContains("Actual fixture reply")
        onNodeWithTag("composerSend").performClick()
        runOnIdle { assertEquals(listOf("Actual fixture reply"),sent) }
        runOnIdle {
            width=320; fontScale=2f
            messages=listOf(UiMessage(5,"A long message at enlarged font scale",true,timeLabel="12:43"))
        }
        val text=bounds("compactMessageText-5")
        val meta=bounds("compactMessageMeta-5")
        val bubble=bounds("compactMessageBubble-5")
        assertTrue(meta.top >= text.bottom-1f || meta.left >= text.right)
        assertTrue(bubble.width <= 292f && meta.right <= bubble.right)
        val largeField=bounds("compactComposerPill")
        assertTrue(largeField.width > 100f)
        capture("compact-thread-320-200percent",onRoot().captureToImage())
        Unit
    }

    @Test fun wideThreadKeepsExistingDesktopBubbleAndComposerSurface() = runDesktopComposeUiTest(1120,700) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark,BeyGramStyle.LiquidGlass) {
                val chat=UiChat(42,"Wide fixture","Fixture")
                ChatWorkspace(ChatWorkspaceState(listOf(chat),chat.id,listOf(UiMessage(1,"Wide message",true,timeLabel="12:40"))),
                    ChatWorkspaceActions({},{},{_,_->},attachDocument={}))
            }
        }
        onNodeWithText("Wide message").assertIsDisplayed()
        onNodeWithTag("compactMessageBubble-1").assertDoesNotExist()
        onNodeWithTag("compactComposerPill").assertDoesNotExist()
        onNodeWithContentDescription("Прикрепить файл").assertIsDisplayed()
        Unit
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir=File(System.getenv("BEYGRAM_COMPACT_THREAD_EVIDENCE_DIR") ?: "build/reports/workspace-frames").apply { mkdirs() }
        val pixels=IntArray(frame.width*frame.height)
        frame.readPixels(pixels)
        val rgb=java.awt.image.BufferedImage(frame.width,frame.height,java.awt.image.BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0,0,frame.width,frame.height,pixels,0,frame.width)
        check(ImageIO.write(rgb,"png",File(dir,"$name.png")))
    }
}
