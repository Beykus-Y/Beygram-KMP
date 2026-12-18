package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaShader
import androidx.compose.ui.geometry.Size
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
        onNodeWithText("Send").assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextInput("  Ready  ")
        onNodeWithText("Send").performClick()
        runOnIdle { assertEquals(listOf(42L to "  Ready  "),emitted) }
        onNodeWithText("Send").assertIsNotEnabled()
        writeFrame("phone-390x844",onRoot().captureToImage())
        onNodeWithText("Back").performClick()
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
        onNodeWithText("Select a chat").assertExists()
        onNodeWithText(one.title).performClick()
        onNodeWithText(two.title).assertExists()
        onNodeWithText("Same room, bigger canvas.").assertIsDisplayed()
        onNodeWithText("Back").assertDoesNotExist()
        onNodeWithText("Play").performClick()
        onNodeWithText("Pause").assertIsDisplayed()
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
        onNodeWithText("Send").performClick()
        onNodeWithText(ChatLabels.English.failedSend).assertIsDisplayed()
        onNodeWithText("Keep me").assertExists()
        onNodeWithText("Send").performClick()
        onNodeWithText("Send").assertIsNotEnabled()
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
        onNodeWithText(ChatLabels.English.pending).assertIsDisplayed()
        onNodeWithText(ChatLabels.English.failed).assertDoesNotExist()
        runOnIdle { status=UiMessageStatus.Failed }
        onNodeWithText(ChatLabels.English.failed).assertIsDisplayed()
        onNodeWithText(ChatLabels.English.pending).assertDoesNotExist()
    }

    @Test fun sharedGlassProgramCompilesWithSkia() {
        RuntimeEffect.makeForShader(GlassSkSL).close()
        assertNotNull(renderGlassShader(Size(320f, 65f), 1f, Color.Magenta, Color.Black)).skiaShader.close()
    }

    @Test fun realWorkspaceDrawsNativeGlassAndPortableGlassDifferently() = runDesktopComposeUiTest(1120,760) {
        var portable by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(PreferPortableGlass provides portable) {
                BeyGramTheme(BeyGramThemeMode.Amoled,BeyGramStyle.LiquidGlass) {
                    ChatWorkspace(ChatWorkspaceState(listOf(one,two),42,
                        listOf(UiMessage(1,"Catch the light across the controls.",false),
                               UiMessage(2,"Same layout, two real rendering paths.",true)),
                        UiTrack("First Light","Studio session",false)),
                        ChatWorkspaceActions({},{},{_,_->}))
                }
            }
        }
        val skia=onRoot().captureToImage()
        runOnIdle { portable = true }
        val fallback=onRoot().captureToImage()
        val a=IntArray(1); val b=IntArray(1)
        skia.readPixels(a,startX=740,startY=8,width=1,height=1)
        fallback.readPixels(b,startX=740,startY=8,width=1,height=1)
        assertNotEquals(a[0],b[0],"Native shader must change actual chrome pixels")
        writeFrame("desktop-skia-main-1120x760",skia)
        writeFrame("desktop-portable-glass-1120x760",fallback)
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
