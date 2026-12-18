package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StylesAndTooltipTest {
    @Test
    fun clickedRailTooltipDoesNotStickOverModalLayer() = runDesktopComposeUiTest(420, 240) {
        var open by mutableStateOf(false)
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.LiquidGlass) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    DesktopIconButton(DesktopGlyph.Music, "Музыка", { open = true }, modifier = Modifier.size(36.dp), tooltip = "Музыка")
                    if (open) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable { open = false })
                    }
                }
            }
        }
        onNodeWithContentDescription("Музыка").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onAllNodesWithText("Музыка").assertCountEquals(1)

        onNodeWithContentDescription("Музыка").performClick()
        mainClock.advanceTimeBy(900)
        waitForIdle()
        // Pointer never left the button, yet its tooltip must not float above the opened modal layer.
        onAllNodesWithText("Музыка").assertCountEquals(0)
    }

    @Test
    fun threeStylesHaveDistinctGeometryAndSurfaces() {
        assertTrue(classicGeometry.classic && !classicGeometry.tonal && !classicGeometry.glass && classicGeometry.dividers)
        assertTrue(material3Geometry.tonal && !material3Geometry.glass && !material3Geometry.classic && !material3Geometry.dividers)
        assertTrue(glassGeometry.glass && !glassGeometry.tonal && !glassGeometry.classic)
        assertTrue(material3Geometry.panelRadius > classicGeometry.panelRadius)
        assertTrue(material3Geometry.bubbleRadius > classicGeometry.bubbleRadius)
        assertTrue(glassGeometry.panelGap > classicGeometry.panelGap)
        assertNotEquals(warmDark.panel, m3Dark.panel)
        assertNotEquals(warmDark.panel, glassDark.panel)
        assertTrue(glassDark.panel.alpha < 1f && glassLight.panel.alpha < 1f)
        assertNotEquals(warmLight.feed, m3Light.feed)
        assertNotEquals(m3Light.outgoingBubble, glassLight.outgoingBubble)
    }
}
