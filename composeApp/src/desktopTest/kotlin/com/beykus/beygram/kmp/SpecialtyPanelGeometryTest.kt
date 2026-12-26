package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.search.*
import com.beykus.beygram.kmp.ui.sessions.*
import com.beykus.beygram.kmp.ui.storage.*
import io.ktor.client.engine.mock.MockEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Test
import kotlin.test.assertTrue

/**
 * Render the actual five specialty panels, not a sample card. The screenshot check uses
 * relative colors sampled beside and inside a visible card; it does not prescribe palette
 * RGB values, glyph rasterization or hardware DPI. Classic has a 6dp card corner while
 * Material and Liquid Glass intentionally share an 18dp card corner (different surfaces).
 */
@OptIn(ExperimentalTestApi::class)
class SpecialtyPanelGeometryTest {
    private fun renderPanel(
        panel: String,
        cardTag: String,
        visibleText: String,
        content: @Composable () -> Unit,
    ) = runDesktopComposeUiTest(900, 1100) {
        var style by mutableStateOf(BeyGramStyle.MaterialClassic)
        phase(panel,null,"mount-begin")
        setContent {
            // Fixed logical density for this synthetic render, independent of host scaling.
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                BeyGramTheme(BeyGramThemeMode.Dark, style) {
                    MaterialTheme {
                        // Only the area outside a provider's own UI is test-colored.
                        // Search/session/storage paint their own real workspace backgrounds.
                        Box(Modifier.fillMaxSize().background(Color(0xff264f3c)).padding(12.dp)) {
                            content()
                        }
                    }
                }
            }
        }
        phase(panel,null,"mounted")
        for (candidate in BeyGramStyle.entries) {
            phase(panel,candidate,"style-begin")
            runOnIdle { style = candidate }
            onNodeWithText(visibleText).assertIsDisplayed()
            val card = onAllNodesWithTag(cardTag, useUnmergedTree = true)[0]
            assertRenderedCorner(panel, candidate, onRoot(), card)
            phase(panel,candidate,"verified")
        }
        phase(panel,null,"complete")
    }

    private fun assertRenderedCorner(
        panel: String,
        style: BeyGramStyle,
        root: SemanticsNodeInteraction,
        card: SemanticsNodeInteraction,
    ) {
        card.assertIsDisplayed()
        val bounds = card.fetchSemanticsNode().boundsInRoot
        phase(panel,style,"capture-begin")
        val frame = root.captureToImage()
        val x = bounds.left.roundToInt()
        val y = bounds.top.roundToInt()
        assertTrue(bounds.width > 40f && bounds.height > 12f &&
            x >= 2 && y >= 0 && x + 36 < frame.width && y + 6 < frame.height,
            "$panel/$style has no measurable visible card: $bounds")
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        phase(panel,style,"capture-read")
        fun pixel(dx: Int, dy: Int) = pixels[(y + dy) * frame.width + x + dx]
        fun distance(a: Int, b: Int): Int =
            abs((a ushr 16 and 255) - (b ushr 16 and 255)) +
                abs((a ushr 8 and 255) - (b ushr 8 and 255)) +
                abs((a and 255) - (b and 255))
        val backdrop = pixel(-2,3)
        val fill = pixel(32,3)
        // Sum a 2×2 patch rather than depending on a particular anti-aliased edge pixel.
        val cornerPatch = (3..4).flatMap { dx -> (3..4).map { dy -> pixel(dx,dy) } }
        assertTrue(distance(backdrop,fill) >= 8,
            "$panel/$style: card and adjacent backdrop must be distinguishable")
        val fromBackdrop = cornerPatch.sumOf { distance(it,backdrop) }
        val fromFill = cornerPatch.sumOf { distance(it,fill) }
        if (style == BeyGramStyle.MaterialClassic) {
            assertTrue(fromFill < fromBackdrop,
                "$panel/$style: tight corner should contain the real card (fill=$fromFill backdrop=$fromBackdrop)")
        } else {
            assertTrue(fromBackdrop < fromFill,
                "$panel/$style: rounded corner should reveal the backdrop (fill=$fromFill backdrop=$fromBackdrop)")
        }
    }

    private fun phase(panel: String,style: BeyGramStyle?,name: String) =
        println("M34_PHASE " + panel + "/" + (style?.name ?: "panel") + " " + name + " nanoTime=" + System.nanoTime())

    @Test(timeout = 120_000L) fun yandexSignInPanelUsesRealCardGeometryInEveryStyle() {
        val transport = MusicTransport(MockEngine { error("Unexpected network request: ${it.url.encodedPath}") })
        try {
            renderPanel("Yandex","providerWorkspaceCard","Войти в Яндекс Музыку") {
                val scope = rememberCoroutineScope()
                val session = remember(scope) { MusicSession(null,scope) }
                val tokens = remember {
                    object : YandexTokensStore {
                        override fun read(): YandexTokens? = null
                        override fun write(tokens: YandexTokens?) {}
                    }
                }
                YandexMusicPanel(session,transportOverride = transport,
                    configOverride = YandexMusicConfig(clientId = "fixture",clientSecret = "fixture"),
                    tokensStoreOverride = tokens,openUrlOverride = { false })
            }
        } finally { transport.close() }
    }

    @Test(timeout = 120_000L) fun soundCloudPanelUsesRealCardGeometryInEveryStyle() {
        val transport = MusicTransport(MockEngine { error("Unexpected network request: ${it.url.encodedPath}") })
        try {
            renderPanel("SoundCloud","providerWorkspaceCard","Музыка SoundCloud") {
                val scope = rememberCoroutineScope()
                val session = remember(scope) { MusicSession(null,scope) }
                SoundCloudPanel(session,transportOverride = transport)
            }
        } finally { transport.close() }
    }

    @Test(timeout = 120_000L) fun globalSearchResultsUseRealCardGeometryInEveryStyle() =
        renderPanel("GlobalSearch","globalSearchResultsCard","Synthetic recent chat") {
            GlobalSearchPane(
                UiGlobalSearchState(recentChats = listOf(UiSearchChatResult(1L,"Synthetic recent chat"))),
                UiGlobalSearchActions(onQueryChange = {},onSelectCategory = {}),
                labels = UiGlobalSearchLabels.English,
            )
        }

    @Test(timeout = 120_000L) fun activeSessionsUseRealCardGeometryInEveryStyle() =
        renderPanel("Sessions","sessionGroupCard","Synthetic desktop") {
            ActiveSessionsScreen(
                UiSessionsState(current = UiDeviceSession(
                    id = 1L,current = true,kind = UiSessionDeviceKind.Windows,
                    title = "Synthetic desktop",subtitle = "Fixture",activityText = "Now",
                ),loading = false),
                UiSessionsActions(),labels = UiSessionsLabels.English,
            )
        }

    @Test(timeout = 120_000L) fun storageUsesRealCardGeometryInEveryStyle() =
        renderPanel("Storage","storageWorkspaceCard","3.3 MB") {
            StorageSettingsScreen(
                UiStorageState(loading = false,usage = UiStorageUsage(
                    bytesByCategory = mapOf(UiStorageCategory.Photos to 2_500_000L),
                    databaseBytes = 1_000_000L,
                    formattedByCategory = mapOf(UiStorageCategory.Photos to "2.4 MB"),
                    formattedTotal = "3.3 MB",
                )),
                UiStorageActions(),labels = UiStorageLabels.English,
            )
        }
}
