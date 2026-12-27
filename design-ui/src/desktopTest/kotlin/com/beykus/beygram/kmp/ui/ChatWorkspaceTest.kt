package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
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
import kotlin.test.assertFalse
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


    @Test fun compact320UsesWholeThreadRetainsFolderNavAndSecondaryActions() = runDesktopComposeUiTest(320,640) {
        val chat = UiChat(42, "Inbox fixture", statusText = "был(а) недавно")
        var selected by mutableStateOf<Long?>(null)
        var profile by mutableStateOf(false)
        var nav = 0
        var searched = 0L
        var called = 0L
        var sends = 0
        var voiceActive by mutableStateOf(false)
        setContent {
            BeyGramTheme(BeyGramThemeMode.Amoled, BeyGramStyle.LiquidGlass) {
                CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(
                    railTop = { Text("Wide menu", Modifier.testTag("wideMenuFixture")) },
                    compactNavigation = { TextButton(onClick = { nav++ }) { Text("Compact menu") } },
                )) {
                    ChatWorkspace(
                        ChatWorkspaceState(listOf(chat, two), selected, listOf(UiMessage(1,"A synthetic message",false))),
                        ChatWorkspaceActions(
                            openChat = { selected = it }, closeChat = { selected = null }, sendMessage = { _, _ -> sends++ },
                            searchInChat = { searched = it }, callChat = { called = it },
                        ),
                        hooks = ChatWorkspaceHooks(
                            folderRailSlot = { Text("Wide folders") },
                            folderTabsSlot = { Text("Compact folders") },
                            onOpenProfile = { if (it == chat.id) profile = true },
                            composerVoiceActive = voiceActive,
                            rightInspectorSlot = if (profile) ({
                                TextButton(onClick = { profile = false }, modifier = Modifier.testTag("closeCompactProfile")) {
                                    Text("Close actual inspector slot")
                                }
                            }) else null,
                        ),
                    )
                }
            }
        }
        onNodeWithTag("workspaceCompactNavigation").assertIsDisplayed()
        onNodeWithTag("workspaceDesktopRail").assertDoesNotExist()
        onNodeWithText("Compact folders").assertIsDisplayed()
        onNodeWithText("Compact menu").performClick()
        runOnIdle { assertEquals(1, nav) }
        writeFrame("phone-320x640-compact-list", onRoot().captureToImage())
        onNodeWithText(chat.title).performClick()
        onNodeWithTag("workspaceDesktopRail").assertDoesNotExist()
        onNodeWithTag("workspaceCompactNavigation").assertDoesNotExist()
        val rootWidth = onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        val feedWidth = onNodeWithTag("chatTimeline", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        assertTrue(feedWidth >= rootWidth * 0.90f, "Compact thread must use >=90% of the viewport ($feedWidth/$rootWidth)")
        writeFrame("phone-320x640-compact-chat", onRoot().captureToImage())
        val normalHeader = onNodeWithTag("chatHeader", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(normalHeader.height in 48f..72f, "Normal 320dp header remains a single original-style row")
        for (tag in listOf("chatHeaderTitle", "chatHeaderStatus")) {
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> check(action(layouts)) }
            assertTrue(layouts.isNotEmpty())
            assertTrue(layouts.none { it.hasVisualOverflow }, "Short fixture title/status must fit: $tag " +
                layouts.joinToString { "size=${it.size}, constraints=${it.layoutInput.constraints}, paragraphWidth=${it.multiParagraph.width}, lines=${it.lineCount}/${it.layoutInput.maxLines}, widthOverflow=${it.didOverflowWidth}, heightOverflow=${it.didOverflowHeight}" })
        }
        for (node in listOf(onNodeWithTag("chatBackButton", useUnmergedTree = true),
            onNodeWithTag("chatHeaderOverflow", useUnmergedTree = true),
            onNodeWithContentDescription("Поиск по сообщениям", useUnmergedTree = true))) {
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.width >= 48f && bounds.height >= 48f, "Compact header tap target must stay 48dp: $bounds")
        }
        onNodeWithContentDescription("Поиск по сообщениям").performClick()
        runOnIdle { assertEquals(chat.id,searched) }
        onNodeWithTag("chatHeaderOverflow").performClick()
        onNodeWithTag("chatOverflowCall").assertIsEnabled().performClick()
        runOnIdle { assertEquals(chat.id,called) }
        onNodeWithTag("composerField").performClick().performTextInput("Retained draft")
        onNodeWithTag("composerField").assertIsFocused()
        val retainedSend = assertNotNull(onNodeWithTag("composerSend").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        onNodeWithTag("chatHeaderOverflow").performClick()
        onNodeWithTag("chatOverflowProfile").assertIsEnabled().performClick()
        onNodeWithTag("workspaceCompactProfile").assertIsDisplayed()
        onNodeWithTag("chatHeader").assertIsNotDisplayed()
        assertTrue(onAllNodes(hasTestTag("composerField") and isFocused(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // A callback captured before the compact cover may not dispatch now.
        runOnIdle { retainedSend() }
        waitForIdle()
        runOnIdle { assertEquals(0, sends) }
        onNodeWithTag("closeCompactProfile").performClick()
        onNodeWithTag("composerField").assertTextContains("Retained draft").assertIsNotFocused()
        // An active/sending voice state must never hide its composer behind a compact profile.
        runOnIdle { voiceActive = true }
        onNodeWithTag("chatHeaderOverflow").performClick()
        onNodeWithTag("chatOverflowProfile").assertIsNotEnabled()
        onNodeWithTag("chatOverflowCall").performClick()
        onNodeWithTag("workspaceCompactProfile").assertDoesNotExist()
        onNodeWithTag("chatHeader").assertIsDisplayed()
        runOnIdle { voiceActive = false }
        onNodeWithTag("composerField").assertTextContains("Retained draft")
        runOnIdle { assertEquals(0, sends) }
        onNodeWithContentDescription("Назад").performClick()
        onNodeWithTag("workspaceCompactNavigation").assertIsDisplayed()
        onNodeWithText("Compact folders").assertIsDisplayed()
    }

    @Test fun compactHeaderKeepsFullIdentityWidthAtNarrowAndAccessibleSizesAndBoundsLongNames() = runDesktopComposeUiTest(320,640) {
        var fontScale by mutableStateOf(1f)
        var widthDp by mutableStateOf(280)
        var title by mutableStateOf("Inbox fixture")
        var called = 0L
        var searched = 0L
        var profiled = 0L
        setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                    Box(Modifier.width(widthDp.dp).fillMaxHeight()) {
                        val chat = UiChat(42, title, statusText = "был(а) недавно")
                        ChatWorkspace(
                            ChatWorkspaceState(listOf(chat), chat.id, listOf(UiMessage(1,"Fixture",false))),
                            ChatWorkspaceActions({},{},{_,_->}, searchInChat = { searched = it }, callChat = { called = it }),
                            hooks = ChatWorkspaceHooks(onOpenProfile = { profiled = it }),
                        )
                    }
                }
            }
        }
        fun layout(tag: String): TextLayoutResult {
            val results = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> check(action(results)) }
            return results.single()
        }
        fun bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        for ((width, scale) in listOf(280 to 1f, 320 to 2f)) {
            runOnIdle { widthDp = width; fontScale = scale; title = "Inbox fixture" }
            val back = bounds("chatBackButton")
            val overflow = bounds("chatHeaderOverflow")
            val search = onNodeWithContentDescription("Поиск по сообщениям", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val profile = bounds("chatHeaderProfile")
            for (hit in listOf(back, search, overflow, profile)) {
                assertTrue(hit.width >= 48f && hit.height >= 48f, "All header actions retain 48dp hit targets: $hit")
            }
            assertTrue(profile.top >= maxOf(back.bottom, search.bottom, overflow.bottom) - 0.5f,
                "Narrow/large-text identity occupies a separate full-width row")
            assertEquals(width.toFloat(), profile.width, 1f)
            for (tag in listOf("chatHeaderTitle","chatHeaderStatus")) {
                val result = layout(tag)
                assertTrue(!result.hasVisualOverflow, "Short identity fits at ${width}dp / ${scale}x: $tag")
                assertTrue(result.size.width >= width - 60, "Identity text uses its allocated row, not intrinsic width")
            }
            writeFrame("compact-header-${width}dp-${scale}x", onRoot().captureToImage())
            onNodeWithContentDescription("Поиск по сообщениям").performClick()
            onNodeWithTag("chatHeaderProfile", useUnmergedTree = true).performClick()
            onNodeWithTag("chatHeaderOverflow").performClick()
            onNodeWithTag("chatOverflowCall").assertIsEnabled().performClick()
            runOnIdle { assertEquals(42L,searched); assertEquals(42L,profiled); assertEquals(42L,called) }

            runOnIdle { title = "Максимилиан Александрович ".repeat(12) }
            val longTitle = layout("chatHeaderTitle")
            assertEquals(2, longTitle.lineCount)
            assertEquals(TextOverflow.Ellipsis, longTitle.layoutInput.overflow)
            assertTrue(longTitle.isLineEllipsized(longTitle.lineCount - 1), "Long names must use bounded ellipsis")
            assertTrue(!layout("chatHeaderStatus").hasVisualOverflow)
            assertTrue(bounds("chatHeaderStatus").top >= bounds("chatHeaderTitle").bottom - 0.5f)
            assertTrue(bounds("chatTimeline").top >= bounds("chatHeaderStatus").bottom - 0.5f)
        }
    }

    @Test fun compactUsesOriginalWarmCanvasAndBottomAlignedThreadAcrossStyles() = runDesktopComposeUiTest(320,640) {
        var mode by mutableStateOf(BeyGramThemeMode.Dark)
        var style by mutableStateOf(BeyGramStyle.Material)
        setContent {
            BeyGramTheme(mode, style) {
                ChatWorkspace(
                    ChatWorkspaceState(listOf(one), one.id, listOf(UiMessage(1,"A synthetic short message",false))),
                    ChatWorkspaceActions({},{},{_,_->}),
                )
            }
        }
        for (requestedStyle in BeyGramStyle.entries) for (requestedMode in listOf(
            BeyGramThemeMode.Dark, BeyGramThemeMode.Light, BeyGramThemeMode.Amoled,
        )) {
            runOnIdle { style = requestedStyle; mode = requestedMode }
            val composer = onNodeWithTag("compactComposerPill", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val timeline = onNodeWithTag("chatTimeline", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val message = onNodeWithText("A synthetic short message", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(320f, timeline.width, 1f, "No inset desktop panel on compact")
            assertTrue(composer.top - message.bottom in 0f..64f, "Short history must be bottom-aligned")
            val canvas = onRoot().captureToImage()
            val pixel = IntArray(1)
            canvas.readPixels(pixel, startX = 160, startY = timeline.top.toInt() + 8, width = 1, height = 1)
            val expected = when(requestedMode) {
                BeyGramThemeMode.Light -> Color(0xFFFAF8F5)
                BeyGramThemeMode.Dark -> Color(0xFF161417)
                else -> Color.Black
            }
            assertEquals(expected.toArgb(), pixel.single(), "Exact original warm canvas; AMOLED remains black")
            writeFrame("compact-original-${requestedStyle.name.lowercase()}-${requestedMode.name.lowercase()}", canvas)
        }
    }

    @Test fun wide1120RetainsDesktopRailAndDirectHeaderActions() = runDesktopComposeUiTest(1120,760) {
        var selected by mutableStateOf<Long?>(null)
        var called = 0L
        var profiled = 0L
        setContent {
            BeyGramTheme {
                CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(
                    railTop = { Text("Wide menu", Modifier.testTag("wideMenuFixture")) },
                    compactNavigation = { Text("Compact menu") },
                )) {
                    ChatWorkspace(
                        ChatWorkspaceState(listOf(one,two), selected, listOf(UiMessage(1,"Desktop synthetic message",false))),
                        ChatWorkspaceActions({ selected = it }, { selected = null }, { _, _ -> },
                            searchInChat = {}, callChat = { called = it }),
                        hooks = ChatWorkspaceHooks(onOpenProfile = { profiled = it }),
                    )
                }
            }
        }
        onNodeWithTag("workspaceDesktopRail").assertIsDisplayed()
        val rail = onNodeWithTag("workspaceDesktopRail", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        assertEquals(68f, rail, 1f)
        onNodeWithTag("workspaceCompactNavigation").assertDoesNotExist()
        onNodeWithText(one.title).performClick()
        onNodeWithText(two.title).assertIsDisplayed()
        onNodeWithTag("workspaceDesktopRail").assertIsDisplayed()
        onNodeWithTag("chatHeaderOverflow").assertDoesNotExist()
        onNodeWithContentDescription("Позвонить").performClick()
        onNodeWithContentDescription("Профиль").performClick()
        runOnIdle { assertEquals(one.id,called); assertEquals(one.id,profiled) }
        writeFrame("desktop-1120x760-wide-rail", onRoot().captureToImage())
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
            assertGlyphContrast(page,background,placeholder,compactChatPalette(palette).muted.toArgb(),"$id placeholder")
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

    @Test fun wideChatListContextMenuKeepsReadableRowsAndRejectsRetainedActions() = runDesktopComposeUiTest(1520, 850) {
        var actionsAvailable by mutableStateOf(false)
        var actionEnabled by mutableStateOf(true)
        var actionScope by mutableStateOf(Any())
        var viewport by mutableStateOf(1520)
        val moves = mutableListOf<Long>()
        val opens = mutableListOf<Long>()
        val rows = listOf(
            UiChat(42, "Длинное название чата", "Новый текст сообщения", 18,
                lastMessageTime = "20:47", lastMessageOutgoing = true, lastMessageRead = true),
            UiChat(99, "Рабочая группа", "Следующее сообщение", 128, isPinned = true,
                kind = UiChatKind.Group, lastMessageTime = "20:45"),
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Box(Modifier.width(viewport.dp).fillMaxHeight()) {
                    CompositionLocalProvider(LocalDesktopChrome provides DesktopChromeSlots(
                        rightPanel = { Text("Synthetic right pane", Modifier.testTag("wideFixtureRightPane")) },
                    )) {
                        ChatWorkspace(
                            ChatWorkspaceState(rows, 42L, listOf(UiMessage(1L, "Synthetic history", false))),
                            ChatWorkspaceActions({ opens += it }, {}, { _, _ -> }),
                            hooks = ChatWorkspaceHooks(
                                chatRowMenuScope = actionScope,
                                chatRowTrailingSlot = if (actionsAvailable) ({ row ->
                                    DesktopIconButton(DesktopGlyph.Archive, "В архив", { moves += row.id },
                                        enabled = actionEnabled, modifier = Modifier.testTag("wideFixtureMove-${row.id}"), size = 48.dp)
                                }) else null,
                            ),
                        )
                    }
                }
            }
        }
        fun bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun rowPixels(): IntArray {
            val frame = onNodeWithTag("chatListRow-42", useUnmergedTree = true).captureToImage()
            return IntArray(frame.width * frame.height).also { frame.readPixels(it) }
        }
        val originalWidth = bounds("wideListTitle-42").width
        val originalPreviewWidth = bounds("wideListPreview-42").width
        val noActionsPixels = rowPixels()
        assertEquals(340f, bounds("workspaceWideChatList").width, 1f)
        assertTrue(bounds("chatTimeline").width >= 540f, "Keep usable thread space at wide dimensions")
        assertTrue(originalWidth >= 180f && bounds("wideListTitle-42").right <= bounds("wideListTime-42").left)
        val titleLayout = mutableListOf<TextLayoutResult>()
        onNodeWithTag("wideListTitle-42", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(titleLayout)) }
        assertTrue(titleLayout.isNotEmpty() && titleLayout.none { it.hasVisualOverflow },
            "A representative Russian chat name fits without the archive control stealing width")

        runOnIdle { actionsAvailable = true }
        assertEquals(originalWidth, bounds("wideListTitle-42").width, 0.1f)
        assertEquals(originalPreviewWidth, bounds("wideListPreview-42").width, 0.1f)
        assertTrue(noActionsPixels.contentEquals(rowPixels()), "An available closed context menu changes no row pixels")
        onNodeWithTag("wideFixtureMove-42").assertDoesNotExist()
        onNodeWithText("В архив").assertDoesNotExist()
        writeFrame("wide-chat-list-context-closed", onRoot(useUnmergedTree = true).captureToImage())

        onNodeWithTag("chatListRow-42").performMouseInput { rightClick() }
        onNodeWithTag("wideFixtureMove-42", useUnmergedTree = true).assertIsEnabled().assertIsDisplayed()
        runOnIdle { assertTrue(moves.isEmpty() && opens.isEmpty()) }
        val retained = onNodeWithTag("wideFixtureMove-42", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.CustomActions]
            .single { it.label == "В архив" }.action
        runOnIdle { actionScope = Any() }
        onNodeWithTag("wideFixtureMove-42").assertDoesNotExist()
        // Reopening the same chat in a different owner/list scope must not
        // reactivate an action captured from its previous popup.
        onNodeWithTag("chatListRow-42").performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
        onNodeWithTag("wideFixtureMove-42", useUnmergedTree = true).assertIsEnabled()
        runOnIdle { assertFalse(retained.invoke()); assertTrue(moves.isEmpty() && opens.isEmpty()) }
        onNodeWithTag("wideFixtureMove-42", useUnmergedTree = true).performClick()
        runOnIdle { assertEquals(listOf(42L), moves); assertTrue(opens.isEmpty()) }
        onNodeWithTag("wideFixtureMove-42").assertDoesNotExist()

        runOnIdle { actionEnabled = false }
        onNodeWithTag("chatListRow-99").performMouseInput { rightClick() }
        onNodeWithTag("wideFixtureMove-99", useUnmergedTree = true).assertIsNotEnabled()
        runOnIdle { assertEquals(listOf(42L), moves); actionScope = Any() }
        onNodeWithTag("wideFixtureMove-99").assertDoesNotExist()
        onNodeWithTag("chatListRow-99").performClick()
        runOnIdle { assertEquals(listOf(99L), opens) }

        runOnIdle { viewport = 1120; actionEnabled = true }
        assertEquals(300f, bounds("workspaceWideChatList").width, 1f,
            "Do not enlarge the list at the minimum right-panel width")
        onNodeWithTag("wideFixtureRightPane").assertIsDisplayed()
        onNodeWithTag("wideFixtureMove-42").assertDoesNotExist()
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
