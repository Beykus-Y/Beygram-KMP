package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsLine
import com.beykus.beygram.kmp.music.lyrics.LyricsMode
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LiquidGlassBackdrop
import com.beykus.beygram.kmp.ui.SlimMusicPlayerBar
import com.beykus.beygram.kmp.ui.SlimPlayerTags
import com.beykus.beygram.kmp.ui.WorkspaceSwitch
import com.beykus.beygram.kmp.ui.interactions.ForwardChatDialog
import com.beykus.beygram.kmp.ui.interactions.UiForwardTarget
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaItem
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTab
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTabState
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Visual verification for the audit-fix package: AMOLED palette, Liquid Glass Light controls,
 * full player + lyrics + blur, profile and forward dialog at 1920x1080 and 1280x800.
 * Run with: :composeApp:desktopTest --tests "*TgAuditFixesScreenshotHarness*"
 */
@OptIn(ExperimentalTestApi::class)
class TgAuditFixesScreenshotHarness {
    @Test fun amoled1920() = renderAmoled(1920, 1080)
    @Test fun amoled1280() = renderAmoled(1280, 800)
    @Test fun glassLightControls1920() = renderGlassLightControls(1920, 1080)
    @Test fun glassLightControls1280() = renderGlassLightControls(1280, 800)
    @Test fun fullPlayerLyrics1920() = renderFullPlayerLyrics(1920, 1080)
    @Test fun fullPlayerLyrics1280() = renderFullPlayerLyrics(1280, 800)
    @Test fun profile1920() = renderProfile(1920, 1080)
    @Test fun profile1280() = renderProfile(1280, 800)
    @Test fun forwardDialog1920() = renderForwardDialog(1920, 1080)
    @Test fun forwardDialog1280() = renderForwardDialog(1280, 800)

    private fun renderAmoled(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Amoled, BeyGramStyle.Material) {
                AmoledShowcase()
            }
        }
        waitForIdle()
        onNodeWithText("AMOLED").assertIsDisplayed()
        onNodeWithTag("amoledSwitchOff").assertExists()
        capture("amoled-workspace-${width}x$height", onRoot().captureToImage())
    }

    @Composable
    private fun AmoledShowcase() {
        val g = workspaceGeometry()
        val shape = RoundedCornerShape(g.panelRadius)
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(g.panelGap)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(g.panelGap)) {
                Column(
                    Modifier.width(64.dp).fillMaxHeight()
                        .workspaceSurface(shape, MaterialTheme.colorScheme.surfaceContainerLowest, elevated = true),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    DesktopIconButton(DesktopGlyph.Music, "Музыка", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Музыка")
                    Spacer(Modifier.height(8.dp))
                    DesktopIconButton(DesktopGlyph.Appearance, "Оформление", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Оформление")
                }
                Column(
                    Modifier.width(300.dp).fillMaxHeight().workspaceSurface(shape, MaterialTheme.colorScheme.surface, elevated = true).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("AMOLED", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                    Text("Настоящий чёрный фон ленты и почти чёрные панели", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    SwitchRow("Тёмная тема", checked = true)
                    SwitchRow("Уведомления", checked = false)
                    Text("Любимые треки", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleSmall)
                    Text("В избранном", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().workspaceSurface(shape, MaterialTheme.colorScheme.background, elevated = true),
                ) {
                    SlimMusicPlayerBar(
                        title = "First Light",
                        artist = "Studio Session",
                        playing = true,
                        progress = 0.34f,
                        onToggle = {}, onPrevious = {}, onNext = {}, onExpand = {}, onClose = {},
                        tags = SlimPlayerTags(expand = "miniExpand"),
                    )
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Лента чата", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleMedium)
                        Box(Modifier.fillMaxWidth().workspaceSurface(RoundedCornerShape(g.bubbleRadius), MaterialTheme.colorScheme.surface, elevated = false).padding(12.dp)) {
                            Text("Сообщение на AMOLED-поверхности", color = MaterialTheme.colorScheme.onSurface)
                        }
                        Text("Ссылки и подписи читаются на чёрном фоне", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    @Composable
    private fun SwitchRow(label: String, checked: Boolean) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            Box(if (!checked) Modifier.testTag("amoledSwitchOff") else Modifier) {
                WorkspaceSwitch(checked = checked, onCheckedChange = {})
            }
        }
    }

    private fun renderGlassLightControls(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Light, BeyGramStyle.LiquidGlass) {
                Box(Modifier.fillMaxSize()) {
                    LiquidGlassBackdrop(Modifier.fillMaxSize())
                    val g = workspaceGeometry()
                    Column(
                        Modifier.align(Alignment.Center).width(460.dp)
                            .workspaceSurface(RoundedCornerShape(g.panelRadius), MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), elevated = true)
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Liquid Glass · Светлая", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                        Text("Тумблеры и рамки видимы на светлом стекле", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Тёмная тема", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            WorkspaceSwitch(checked = false, onCheckedChange = {})
                            Spacer(Modifier.width(16.dp))
                            WorkspaceSwitch(checked = true, onCheckedChange = {})
                        }
                        Slider(value = 0.4f, onValueChange = {})
                        SlimMusicPlayerBar(
                            title = "First Light", artist = "Studio Session", playing = true, progress = 0.4f,
                            onToggle = {}, onPrevious = {}, onNext = {}, onExpand = {}, onClose = {},
                            tags = SlimPlayerTags(expand = "miniExpand"),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Liquid Glass · Светлая").assertIsDisplayed()
        capture("liquid-glass-light-controls-${width}x$height", onRoot().captureToImage())
    }

    private fun renderFullPlayerLyrics(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val deck = object : MusicDeck {
            var playing = true
            override val supportsCatalogStreams = true
            override val supportsSeek = true
            override val supportsVolume = true
            override suspend fun load(media: MusicMedia) {}
            override fun resume() { playing = true }
            override fun pause() { playing = false }
            override fun snapshot() = DeckState(95_000L, 214_000L, playing)
            override fun clear() { playing = false }
            override suspend fun seekTo(positionMs: Long) = true
        }
        val session = MusicSession(deck, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        session.playQueue(listOf(QueueTrack("t1", "First Light", "Studio Session", MusicMedia.Demo, durationMs = 214_000L)), 0)
        val lyrics = LyricsLoadState.Ready(
            LyricsDocument(
                mode = LyricsMode.Synced,
                lines = listOf(
                    LyricsLine(0L, "Первый свет над городом"),
                    LyricsLine(30_000L, "Тихий шаг по улице"),
                    LyricsLine(60_000L, "Мы включаем музыку"),
                    LyricsLine(95_000L, "И становимся собой"),
                    LyricsLine(130_000L, "Ветер в проводах"),
                    LyricsLine(170_000L, "Отражения в окнах"),
                ),
                title = "First Light",
                artist = "Studio Session",
            ),
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.LiquidGlass) {
                FullMusicPlayer(
                    session = session,
                    initialShowLyrics = true,
                    lyricsOverride = lyrics,
                    onCollapse = {},
                )
            }
        }
        waitForIdle()
        onNodeWithTag("lyricsPanel").assertExists()
        capture("full-player-lyrics-blur-${width}x$height", onRoot().captureToImage())
    }

    private fun renderProfile(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(380.dp).fillMaxHeight().padding(8.dp)) {
                        ProfileScreen(
                            profile = UiProfile(
                                chatId = 42,
                                title = "Mira Volkova",
                                subtitle = "в сети",
                                username = "mira_design",
                                phone = "+381 63 555 0142",
                                bio = "Product designer. Building calm, dense interfaces for BeyGram desktop.",
                                verified = true,
                                counts = mapOf(
                                    UiSharedMediaTab.Media to 128,
                                    UiSharedMediaTab.Files to 14,
                                    UiSharedMediaTab.Music to 9,
                                    UiSharedMediaTab.Links to 23,
                                ),
                            ),
                            selectedTab = UiSharedMediaTab.Media,
                            tabState = UiSharedMediaTabState(
                                items = listOf(
                                    UiSharedMediaItem(101L, "Preview 1", subtitle = "Фото"),
                                    UiSharedMediaItem(102L, "Preview 2", subtitle = "Фото"),
                                    UiSharedMediaItem(Int.MIN_VALUE.toLong(), "Preview 3", subtitle = "Фото"),
                                ),
                            ),
                            onBack = {}, onTabSelected = {}, onCall = {}, onSearch = {},
                            onToggleMute = {}, onNotifications = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Профиль").assertIsDisplayed()
        capture("profile-${width}x$height", onRoot().captureToImage())
    }

    private fun renderForwardDialog(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Box(Modifier.fillMaxSize().background(Color(0xFF0E1015))) {
                    ForwardChatDialog(
                        targets = listOf(
                            UiForwardTarget(42L, "Дизайн-коллектив", "2 участника"),
                            UiForwardTarget(43L, "Миканчик", "был(а) недавно"),
                            UiForwardTarget(44L, "Флудик", "127 участников"),
                        ),
                        onForward = {}, onDismiss = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("forwardChatDialog").assertExists()
        // Dialogs render in their own root: capture the top-most (dialog) root.
        val roots = onAllNodes(isRoot())
        val count = roots.fetchSemanticsNodes().size
        capture("forward-dialog-${width}x$height", roots[count - 1].captureToImage())
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_AUDIT_FIXES_DIR") ?: "build/reports/audit-fixes-verify")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = java.awt.image.BufferedImage(frame.width, frame.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
        println("AUDIT_FIXES_FRAME: ${file.absolutePath}")
    }
}
