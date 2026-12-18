package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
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
        runOnIdle { assertEquals(listOf(42L to "Ready"),emitted) }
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

    @Test fun sharedGlassProgramCompilesWithSkia() {
        RuntimeEffect.makeForShader(GlassSkSL).close()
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
