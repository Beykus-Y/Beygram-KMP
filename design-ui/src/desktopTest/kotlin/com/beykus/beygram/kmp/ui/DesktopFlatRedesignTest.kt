package com.beykus.beygram.kmp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalTestApi::class)
class DesktopFlatRedesignTest {
    private val profile = UiProfile(
        chatId = 42,
        title = "Mira Volkova",
        subtitle = "online",
        username = "mira_design",
        phone = "+381 63 555 0142",
        bio = "Product designer. Building calm, dense interfaces for BeyGram desktop.",
        verified = true,
        counts = mapOf(
            UiSharedMediaTab.Media to 12,
            UiSharedMediaTab.Files to 3,
            UiSharedMediaTab.Music to 2,
            UiSharedMediaTab.Links to 5,
        ),
    )
    private val media = UiSharedMediaTabState(
        items = List(6) { index -> UiSharedMediaItem(100L + index, "Preview ${index + 1}", subtitle = "Фото") },
        hasMore = true,
    )

    @Test
    fun profileInspectorShowsOneMediaBlockCopiesAndCloses() = runDesktopComposeUiTest(340, 800) {
        var back = 0
        var calls = 0
        var searches = 0
        var selected = UiSharedMediaTab.Media
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                ProfileScreen(
                    profile = profile,
                    selectedTab = selected,
                    tabState = media,
                    onBack = { back++ },
                    onTabSelected = { selected = it },
                    onCall = { calls++ },
                    onSearch = { searches++ },
                    onToggleMute = {},
                    onNotifications = {},
                )
            }
        }
        onNodeWithText("Профиль").assertIsDisplayed()
        onNodeWithText("@mira_design").assertIsDisplayed()
        onNodeWithText("+381 63 555 0142").assertIsDisplayed()
        onNodeWithText("О себе").assertIsDisplayed()
        onNodeWithText("Фото и видео").assertIsDisplayed()
        onNodeWithText("Файлы").assertIsDisplayed()
        onNodeWithText("Музыка").assertIsDisplayed()
        onNodeWithText("Ссылки").assertIsDisplayed()
        // Counters list is the only media block while collapsed.
        onNodeWithContentDescription("Preview 1").assertDoesNotExist()

        onNodeWithText("Фото и видео").performClick()
        onNodeWithContentDescription("Preview 1").assertIsDisplayed()
        // Counts list is gone while the grid is open (no duplicate tabs/counters).
        onNodeWithText("Файлы").assertDoesNotExist()
        onNodeWithText("Музыка").assertDoesNotExist()
        onNodeWithContentDescription("Back to media list").performClick()
        onNodeWithText("Файлы").assertIsDisplayed()
        onNodeWithContentDescription("Preview 1").assertDoesNotExist()

        onNodeWithContentDescription("Скопировать имя пользователя").performClick()
        waitUntil(timeoutMillis = 2_000) {
            onAllNodesWithContentDescription("Скопировано").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithContentDescription("Звонок action").performClick()
        onNodeWithContentDescription("Поиск action").performClick()
        runOnIdle {
            assertEquals(1, calls)
            assertEquals(1, searches)
        }
        onNodeWithContentDescription("Close profile").performClick()
        runOnIdle { assertEquals(1, back) }
    }

    @Test
    fun slimPlayerIsExactly36dpWithProgressAndTransport() = runDesktopComposeUiTest(640, 120) {
        var toggles = 0
        var expands = 0
        var closes = 0
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                SlimMusicPlayerBar(
                    title = "First Light",
                    artist = "Studio Session",
                    playing = true,
                    progress = 0.25f,
                    onToggle = { toggles++ },
                    onPrevious = {},
                    onNext = {},
                    onExpand = { expands++ },
                    onClose = { closes++ },
                    tags = SlimPlayerTags(expand = "miniExpand"),
                )
            }
        }
        onNodeWithTag("miniPlayer").assertHeightIsEqualTo(36.dp)
        onNodeWithText("Studio Session — First Light").assertIsDisplayed()
        onNodeWithTag("miniPlayPause").performClick()
        onNodeWithTag("miniExpand").performClick()
        onNodeWithTag("miniClose").performClick()
        onNodeWithTag("musicClock", useUnmergedTree = true).assertExists()
        runOnIdle {
            assertEquals(1, toggles)
            assertEquals(1, expands)
            assertEquals(1, closes)
        }
    }

    @Test
    fun flatPaletteMeetsContrastInDarkAndLight() {
        for ((name, p) in listOf("dark" to warmDark, "light" to warmLight)) {
            assertContrast("$name text/panel", p.text, p.panel, 4.5)
            assertContrast("$name text/feed", p.text, p.feed, 4.5)
            assertContrast("$name muted/panel", p.muted, p.panel, 4.5)
            assertContrast("$name muted/feed", p.muted, p.feed, 4.5)
            assertContrast("$name muted/search", p.muted, p.searchField, 4.5)
            assertContrast("$name text/incoming", p.text, p.incomingBubble, 4.5)
            assertContrast("$name text/outgoing", p.text, p.outgoingBubble, 4.5)
            assertContrast("$name accent/panel", p.accent, p.panel, 4.5)
            assertContrast("$name onAccent/accent", p.onAccent, p.accent, 4.5)
            assertContrast("$name accent/activeRow", p.accent, p.activeRow, 3.0)
            assertContrast("$name text/card", p.text, p.card, 4.5)
        }
    }

    private fun assertContrast(name: String, foreground: Color, background: Color, minimum: Double) {
        val ratio = contrast(foreground, background)
        assertTrue(ratio >= minimum, "$name contrast was $ratio:1, expected >= $minimum:1")
    }

    private fun contrast(a: Color, b: Color): Double {
        fun luminance(c: Color): Double {
            fun linear(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
        }
        val la = luminance(a) + 0.05
        val lb = luminance(b) + 0.05
        return max(la, lb) / min(la, lb)
    }
}
