package com.beykus.beygram.kmp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.interactions.ForwardChatDialog
import com.beykus.beygram.kmp.ui.interactions.UiForwardTarget
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaItem
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTab
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTabState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Regression tests for M-31 (AMOLED palette), M-32 (Liquid Glass Light contrast), M-36 (WCAG AA). */
@OptIn(ExperimentalTestApi::class)
class PaletteContrastTest {
    private fun composite(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
            alpha = 1f,
        )
    }

    private fun ratio(fg: Color, bg: Color): Double {
        val hi = max(fg.luminance().toDouble(), bg.luminance().toDouble()) + 0.05
        val lo = min(fg.luminance().toDouble(), bg.luminance().toDouble()) + 0.05
        return hi / lo
    }

    @Test fun amoledPaletteUsesTrueBlackFeedAndNearBlackChrome() {
        assertEquals(Color.Black, amoledDark.feed)
        assertEquals(Color.Black, amoledDark.background)
        assertEquals(Color(0xFF050507), amoledDark.rail)
        assertEquals(Color(0xFF0A0A0D), amoledDark.panel)
        assertEquals(Color.Black, amoledM3Dark.feed)
        assertEquals(Color(0xFF0A0A0D), amoledM3Dark.panel)
        assertEquals(Color.Black, amoledGlassDark.feed)
        assertTrue(ratio(amoledDark.text, amoledDark.panel) >= 4.5)
        assertTrue(ratio(amoledDark.text, amoledDark.feed) >= 4.5)
        assertTrue(ratio(amoledDark.muted, amoledDark.panel) >= 4.5)
        assertTrue(ratio(amoledM3Dark.text, amoledM3Dark.panel) >= 4.5)
        assertTrue(ratio(amoledM3Dark.muted, amoledM3Dark.card) >= 4.5)
        assertTrue(ratio(amoledDark.outgoingMuted, amoledDark.outgoingBubble) >= 4.5)
    }

    @Test fun amoledThemeIsDistinctFromDarkTheme() = runDesktopComposeUiTest(320, 240) {
        var captured: WorkspacePalette? = null
        setContent {
            BeyGramTheme(BeyGramThemeMode.Amoled, BeyGramStyle.Material) {
                captured = workspacePalette.current
            }
        }
        waitForIdle()
        val palette = checkNotNull(captured)
        assertEquals(Color.Black, palette.feed)
        assertEquals(Color(0xFF0A0A0D), palette.panel)
        assertEquals(Color(0xFF050507), palette.rail)
    }

    @Test fun liquidGlassLightSwitchRimAndTrackHaveVisibleNonTextContrast() {
        // Effective panel colour: translucent white over the light feed backdrop.
        val feed = glassLight.feed
        val panel = composite(glassLight.panel, feed)
        val rim = composite(glassLight.rim, panel)
        val track = composite(glassLight.switchTrack, panel)
        assertTrue(ratio(rim, panel) >= 3.0, "rim contrast ${ratio(rim, panel)}")
        assertTrue(ratio(track, panel) >= 3.0, "switch track contrast ${ratio(track, panel)}")
        assertTrue(ratio(Color.White, track) >= 3.0, "thumb/track contrast ${ratio(Color.White, track)}")
        // Classic and Material 3 light themes stay readable too.
        assertTrue(ratio(warmLight.switchTrack, warmLight.panel) >= 3.0)
        assertTrue(ratio(m3Light.switchTrack, m3Light.panel) >= 3.0)
        // Dark glass keeps a visible rim against its panel.
        val darkPanel = composite(glassDark.panel, glassDark.feed)
        val darkRim = composite(glassDark.rim, darkPanel)
        assertTrue(ratio(darkRim, darkPanel) >= 3.0, "dark glass rim contrast ${ratio(darkRim, darkPanel)}")
    }

    @Test fun wcagAaKeyTextPairsAcrossThemes() {
        for ((name, p) in listOf(
            "warmDark" to warmDark, "warmLight" to warmLight,
            "m3Dark" to m3Dark, "m3Light" to m3Light,
            "glassDark" to glassDark, "glassLight" to glassLight,
            "amoledDark" to amoledDark, "amoledGlassDark" to amoledGlassDark,
        )) {
            val panel = composite(p.panel, p.feed)
            val bubble = composite(p.outgoingBubble, panel)
            val mutedOnPanel = composite(p.muted, panel)
            assertTrue(ratio(p.text, panel) >= 4.5, "$name text/panel ${ratio(p.text, panel)}")
            assertTrue(ratio(mutedOnPanel, panel) >= 4.5, "$name muted/panel ${ratio(mutedOnPanel, panel)}")
            val outgoingMuted = composite(p.outgoingMuted, bubble)
            assertTrue(ratio(outgoingMuted, bubble) >= 4.5, "$name outgoingMuted/bubble ${ratio(outgoingMuted, bubble)}")
            val favorite = composite(p.favorite, panel)
            assertTrue(ratio(favorite, panel) >= 4.5, "$name favorite/panel ${ratio(favorite, panel)}")
            val online = composite(p.online, panel)
            assertTrue(ratio(online, panel) >= 4.5, "$name online/panel ${ratio(online, panel)}")
        }
    }

    @Test fun messageDecorationsAreSubtleWithoutWeakeningMediaTextOrControlRims() {
        for ((geometry,p) in listOf(
            classicGeometry to warmLight, classicGeometry to warmDark, classicGeometry to amoledDark,
            material3Geometry to m3Light, material3Geometry to m3Dark, material3Geometry to amoledM3Dark,
            glassGeometry to glassLight, glassGeometry to glassDark, glassGeometry to amoledGlassDark,
        )) {
            for (original in listOf(p.incomingBubble,p.outgoingBubble)) {
                val fill = messageBubbleFill(original,geometry)
                if (geometry.glass) {
                    assertTrue(fill.alpha >= 0.91f && fill.alpha < 1f)
                    assertTrue(messageBubbleRim(p).alpha < p.rim.alpha)
                    // Control rim contrast is tested separately; this is a decorative
                    // message outline, not the boundary of an interactive control.
                    val rim = composite(messageBubbleRim(p),composite(fill,p.feed))
                    assertTrue(ratio(rim,composite(fill,p.feed)) < 3.0)
                } else assertEquals(original,fill)
                val effective = composite(fill,p.feed)
                assertTrue(ratio(p.text,effective) >= 4.5)
                // Media status/duration uses this semantic ink on both message directions.
                assertTrue(ratio(p.outgoingMuted,effective) >= 4.5)
            }
            assertTrue(ratio(p.text,p.panel.copy(alpha=1f)) >= 4.5)
            assertTrue(ratio(p.muted,p.panel.copy(alpha=1f)) >= 4.5)
        }
    }

    @Test fun profileMediaTileHandlesIntMinValueMessageId() = runDesktopComposeUiTest(360, 760) {
        val items = listOf(
            UiSharedMediaItem(Int.MIN_VALUE.toLong(), "Edge", subtitle = "Фото"),
            UiSharedMediaItem(7L, "Normal", subtitle = "Фото"),
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                ProfileScreen(
                    profile = UiProfile(chatId = 1, title = "Edge", subtitle = "online"),
                    selectedTab = UiSharedMediaTab.Media,
                    tabState = UiSharedMediaTabState(items = items),
                    onBack = {}, onTabSelected = {}, onCall = {}, onSearch = {},
                    onToggleMute = {}, onNotifications = {},
                )
            }
        }
        onNodeWithTag("profileMediaTab-Media").performClick()
        waitForIdle()
        onNodeWithTag("profileMediaTile-${Int.MIN_VALUE.toLong()}").assertIsDisplayed()
        onNodeWithTag("profileMediaTile-7").assertIsDisplayed()
    }

    @Test fun forwardDialogWidthIsCappedAt520dp() = runDesktopComposeUiTest(1600, 900) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                ForwardChatDialog(
                    targets = listOf(UiForwardTarget(1L, "Chat")),
                    onForward = {}, onDismiss = {},
                )
            }
        }
        onNodeWithTag("forwardChatDialog").assertIsDisplayed()
        val widthPx = onNodeWithTag("forwardChatDialog").fetchSemanticsNode().boundsInRoot.width
        val density = onNodeWithTag("forwardChatDialog").fetchSemanticsNode().layoutInfo.density
        val maxPx = with(density) { 520.dp.toPx() }
        assertTrue(widthPx <= maxPx + 1f, "dialog width $widthPx px exceeded 520dp=$maxPx px")
    }
}
