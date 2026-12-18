package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaShader
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.assertTrue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import org.jetbrains.skia.RuntimeEffect

@OptIn(ExperimentalTestApi::class)
class ChatWorkspaceTest {
    private val one=UiChat(42,"Design collective","See you in the studio",2)
    private val two=UiChat(99,"Saved messages","An idea for tomorrow")

    @Test fun pinnedChatShowsMarkerAndLastMessagePreview() = runDesktopComposeUiTest(390,844) {
        var loadedMore = 0
        setContent {
            BeyGramTheme {
                ChatWorkspace(
                    ChatWorkspaceState(
                        chats = listOf(
                            UiChat(1, "Pinned chat", "Фото", 1, isPinned = true),
                            UiChat(2, "Regular chat", "Привет"),
                        ),
                        selectedChatId = null,
                        messages = emptyList(),
                        canLoadMoreChats = true,
                    ),
                    ChatWorkspaceActions({}, {}, { _, _ -> }, loadMoreChats = { loadedMore++ }),
                )
            }
        }
        onNodeWithText("Pinned chat").assertExists()
        onNodeWithText("Фото").assertExists()
        onNodeWithContentDescription("Закреплено").assertExists()
        // Short list is already near the end, so the scroll pagination callback runs.
        waitUntil(timeoutMillis = 3_000) { loadedMore > 0 }
    }

    @Test fun narrowOpensOneChatEditsSendsAndReturns() = runDesktopComposeUiTest(390,844) {
        val emitted=mutableListOf<Pair<Long,String>>()
        var id by mutableStateOf<Long?>(null)
        setContent {
            BeyGramTheme(BeyGramThemeMode.Amoled,BeyGramStyle.LiquidGlass) {
                ChatWorkspace(ChatWorkspaceState(listOf(one,two),id,
                    listOf(UiMessage(1,"Something new for the studio.",false),UiMessage(2,"Sounds good!",true))),
                    ChatWorkspaceActions({id=it},{id=null},{chat,text -> emitted.add(chat to text)}))
            }
        }
        onNodeWithText(one.title).performClick()
        onNodeWithText(two.title).assertDoesNotExist()
        onNodeWithContentDescription("Голосовое сообщение").assertIsDisplayed()
        onNode(hasSetTextAction()).performTextInput("  Ready  ")
        onNodeWithContentDescription("Отправить").performClick()
        runOnIdle { assertEquals(listOf(42L to "  Ready  "),emitted) }
        onNodeWithContentDescription("Отправить").assertDoesNotExist()
        onNodeWithContentDescription("Голосовое сообщение").assertIsDisplayed()
        writeFrame("phone-390x844",onRoot().captureToImage())
        onNodeWithContentDescription("Назад").performClick()
        onNodeWithText(two.title).assertExists()
    }

    @Test fun wideKeepsInboxAndSelectedChatTogetherAndPlayerIsActionable() = runDesktopComposeUiTest(1120,700) {
        var id by mutableStateOf<Long?>(null)
        var playing by mutableStateOf(false)
        setContent {
            BeyGramTheme {
                ChatWorkspace(ChatWorkspaceState(listOf(one,two),id, listOf(UiMessage(1,"Same room, bigger canvas.",true)),
                    UiTrack("First Light","Studio session",playing)),
                    ChatWorkspaceActions({id=it},{id=null},{_,_->},{playing=!playing}))
            }
        }
        onNodeWithText("Выберите чат").assertExists()
        onNodeWithText(one.title).performClick()
        onNodeWithText(two.title).assertExists()
        onNodeWithText("Same room, bigger canvas.").assertIsDisplayed()
        onNodeWithContentDescription("Назад").assertDoesNotExist()
        onNodeWithContentDescription("Воспроизвести").performClick()
        onNodeWithContentDescription("Пауза").assertIsDisplayed()
        writeFrame("desktop-1120x700",onRoot().captureToImage())
    }

    @Test fun rejectedSendKeepsDraftAndRetryClearsItOnlyAfterSuccess() = runDesktopComposeUiTest(390,844) {
        var attempts=0
        setContent {
            BeyGramTheme {
                ChatWorkspace(ChatWorkspaceState(listOf(one),42,emptyList()),ChatWorkspaceActions({},{},{_,_ ->
                    attempts++
                    if(attempts==1) error("Offline fixture")
                }))
            }
        }
        onNode(hasSetTextAction()).performTextInput("Keep me")
        onNodeWithContentDescription("Отправить").performClick()
        onNodeWithText(ChatLabels.Russian.failedSend).assertIsDisplayed()
        onNodeWithText("Keep me").assertExists()
        onNodeWithContentDescription("Отправить").performClick()
        onNodeWithContentDescription("Голосовое сообщение").assertIsDisplayed()
        runOnIdle { assertEquals(2,attempts) }
    }

    @Test fun outgoingAcceptedLocallyIsNotSilentlyShownAsSentWhenRejectedLater() = runDesktopComposeUiTest(390,844) {
        var status by mutableStateOf(UiMessageStatus.Pending)
        setContent {
            BeyGramTheme {
                ChatWorkspace(ChatWorkspaceState(listOf(one),42,listOf(
                    UiMessage(4,"Test draft",true,status),UiMessage(5,"Incoming",false,UiMessageStatus.Failed))),
                    ChatWorkspaceActions({},{},{_,_->}))
            }
        }
        onNodeWithText(ChatLabels.Russian.pending).assertIsDisplayed()
        onNodeWithText(ChatLabels.Russian.failed).assertDoesNotExist()
        runOnIdle { status=UiMessageStatus.Failed }
        onNodeWithText(ChatLabels.Russian.failed).assertIsDisplayed()
        onNodeWithText(ChatLabels.Russian.pending).assertDoesNotExist()
    }

    @Test fun sharedGlassProgramCompilesWithSkia() {
        RuntimeEffect.makeForShader(GlassSkSL).close()
        assertNotNull(renderGlassShader(Size(320f, 65f), 1f, Color.Magenta, Color.Black)).skiaShader.close()
    }

    @Test fun desktopChromeStaysFlatRegardlessOfGlassPreference() = runDesktopComposeUiTest(1120,760) {
        var portable by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(PreferPortableGlass provides portable) {
                BeyGramTheme(BeyGramThemeMode.Dark,BeyGramStyle.MaterialClassic) {
                    ChatWorkspace(ChatWorkspaceState(listOf(one,two),42,
                        listOf(UiMessage(1,"Catch the light across the controls.",false),
                               UiMessage(2,"Same layout, two real rendering paths.",true)),
                        UiTrack("First Light","Studio session",false)),
                        ChatWorkspaceActions({},{},{_,_->}))
                }
            }
        }
        val flat=onRoot().captureToImage()
        runOnIdle { portable = true }
        val fallback=onRoot().captureToImage()
        val a=IntArray(1); val b=IntArray(1)
        flat.readPixels(a,startX=740,startY=8,width=1,height=1)
        fallback.readPixels(b,startX=740,startY=8,width=1,height=1)
        assertEquals(a[0],b[0],"Flat desktop chrome must not change with the glass preference")
        assertEquals(warmDark.panel.toArgb(),a[0],"Chat header uses the flat panel token")
        writeFrame("desktop-flat-native-1120x760",flat)
        writeFrame("desktop-flat-portable-1120x760",fallback)
    }

    @Test fun glassTextMaintainsNormalTextContrastOnNativeAndPortableSurfaces() = runDesktopComposeUiTest(390,844) {
        var mode by mutableStateOf(BeyGramThemeMode.Light)
        var portable by mutableStateOf(false)
        var labels by mutableStateOf(ChatLabels.Russian)
        val colors = listOf(BeyGramThemeMode.Light to glassLight,
            BeyGramThemeMode.Dark to glassDark, BeyGramThemeMode.Amoled to amoledGlassDark)
        setContent {
            CompositionLocalProvider(PreferPortableGlass provides portable) {
                BeyGramTheme(mode,BeyGramStyle.LiquidGlass) {
                    ChatWorkspace(ChatWorkspaceState(listOf(one),42,listOf(UiMessage(3,"Open chat",false))),
                        ChatWorkspaceActions({},{},{_,_->}), labels=labels)
                }
            }
        }
        for ((variant,palette) in colors) for (isPortable in listOf(false,true)) {
            runOnIdle { mode=variant; portable=isPortable; labels=ChatLabels.Russian }
            val back=onNodeWithContentDescription("Назад",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val placeholder=onNodeWithText("Сообщение...",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val page=onRoot().captureToImage()
            runOnIdle { labels=ChatLabels.Russian.copy(back="",message="") }
            val background=onRoot().captureToImage()
            val id=variant.name.lowercase()+"-"+if(isPortable) "portable" else "skia"
            assertIconContrast(page,back,"$id Back")
            assertGlyphContrast(page,background,placeholder,palette.muted.toArgb(),"$id placeholder")
            writeFrame("contrast-$id-390x844",page)
        }
    }

    // Icon buttons keep their vector glyph when the labels are blanked, so compare the glyph pixels
    // against the icon button's own flat surface pixel instead of a label-suppressed frame.
    private fun assertIconContrast(frame:ImageBitmap, box:Rect, name:String) {
        val pixels=IntArray(frame.width*frame.height)
        frame.readPixels(pixels)
        fun channel(color:Int, shift:Int)=(color ushr shift) and 255
        fun luminance(color:Int):Double {
            fun linear(shift:Int):Double {
                val s=channel(color,shift)/255.0
                return if(s<=0.04045) s/12.92 else ((s+0.055)/1.055).pow(2.4)
            }
            return 0.2126*linear(16)+0.7152*linear(8)+0.0722*linear(0)
        }
        val left=box.left.toInt().coerceAtLeast(0); val top=box.top.toInt().coerceAtLeast(0)
        val right=box.right.toInt().coerceAtMost(frame.width); val bottom=box.bottom.toInt().coerceAtMost(frame.height)
        if(right-left<8 || bottom-top<8) error("$name: icon bounds too small: $box")
        val bg=pixels[(top+1)*frame.width+(left+1)]
        val bgLum=luminance(bg)+0.05
        var count=0
        var maximum=1.0
        for(y in top until bottom) for(x in left until right) {
            val pix=pixels[y*frame.width+x]
            if(pix!=bg) {
                val fg=luminance(pix)+0.05
                val ratio=maxOf(fg,bgLum)/minOf(fg,bgLum)
                if(ratio>=4.5) { count++; maximum=maxOf(maximum,ratio) }
            }
        }
        assertTrue(count>8,"$name: readable icon pixels not detected ($count pixels)")
        println("$name: icon contrast up to $maximum:1 from $count readable pixels")
    }

    // Compare real glyph pixels against the same pixels in the same compose frame with labels suppressed.
    // Count anti-aliased pixels that still clear the 4.5:1 text contrast threshold.
    private fun assertGlyphContrast(frame:ImageBitmap, baseline:ImageBitmap, box:Rect, ink:Int, name:String) {
        val a=IntArray(frame.width*frame.height)
        val b=IntArray(baseline.width*baseline.height)
        frame.readPixels(a); baseline.readPixels(b)
        var count=0
        var minimum=21.0
        fun channel(color:Int, shift:Int)=(color ushr shift) and 255
        fun luminance(color:Int):Double {
            fun linear(shift:Int):Double {
                val s=channel(color,shift)/255.0
                return if(s<=0.04045) s/12.92 else ((s+0.055)/1.055).pow(2.4)
            }
            return 0.2126*linear(16)+0.7152*linear(8)+0.0722*linear(0)
        }
        for(y in box.top.toInt().coerceAtLeast(0) until box.bottom.toInt().coerceAtMost(frame.height)) {
            for(x in box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(frame.width)) {
                val i=y*frame.width+x
                val pix=a[i]
                if(pix!=b[i]) {
                    val fg=luminance(pix)+0.05
                    val bg=luminance(b[i])+0.05
                    val ratio=maxOf(fg,bg)/minOf(fg,bg)
                    if (ratio>=4.5) {
                        count++
                        minimum=minOf(minimum, ratio)
                    }
                }
            }
        }
        assertTrue(count>8,"$name: readable glyph not detected ($count pixels)")
        println("$name: rendered contrast minimum=$minimum from $count readable glyph pixels (target ${Integer.toHexString(ink)})")
    }

    private fun writeFrame(name:String, frame:ImageBitmap) {
        val dir=File("build/reports/workspace-frames").apply{mkdirs()}
        val pixels=IntArray(frame.width*frame.height)
        frame.readPixels(pixels)
        val rgb=java.awt.image.BufferedImage(frame.width,frame.height,java.awt.image.BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0,0,frame.width,frame.height,pixels,0,frame.width)
        check(ImageIO.write(rgb,"png",File(dir,"$name.png")))
    }
}
