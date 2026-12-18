package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.MaterialTheme
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLine
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsMode
import com.beykus.beygram.kmp.music.lyrics.LyricsSource
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.ChatMediaBarKind
import com.beykus.beygram.kmp.ui.ChatWorkspace
import com.beykus.beygram.kmp.ui.ChatWorkspaceActions
import com.beykus.beygram.kmp.ui.ChatWorkspaceHooks
import com.beykus.beygram.kmp.ui.ChatWorkspaceState
import com.beykus.beygram.kmp.ui.DesktopChromeSlots
import com.beykus.beygram.kmp.ui.LocalDesktopChrome
import com.beykus.beygram.kmp.ui.SlimChatMediaBar
import com.beykus.beygram.kmp.ui.UiChat
import com.beykus.beygram.kmp.ui.UiChatKind
import com.beykus.beygram.kmp.ui.UiChatMediaBarState
import com.beykus.beygram.kmp.ui.UiMessage
import com.beykus.beygram.kmp.ui.UiMessageStatus
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.awt.Color as AwtColor
import java.awt.Font as AwtFont
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class TgPlayerArchScreenshotHarness {

    @Test fun dualContoursGlass1920() = renderDualContours(BeyGramStyle.LiquidGlass, 1920, 1080)
    @Test fun dualContoursGlass1280() = renderDualContours(BeyGramStyle.LiquidGlass, 1280, 800)
    @Test fun rightPanelPlayerGlass1920() = renderRightPanel(PlayerPanelTab.Player, BeyGramStyle.LiquidGlass, 1920, 1080)
    @Test fun rightPanelPlayerGlass1280() = renderRightPanel(PlayerPanelTab.Player, BeyGramStyle.LiquidGlass, 1280, 800)
    @Test fun rightPanelLyricsGlass1920() = renderRightPanel(PlayerPanelTab.Lyrics, BeyGramStyle.LiquidGlass, 1920, 1080)
    @Test fun focusModeGlass1920() = renderFocusMode(BeyGramStyle.LiquidGlass, 1920, 1080)
    @Test fun focusModeGlass1280() = renderFocusMode(BeyGramStyle.LiquidGlass, 1280, 800)
    @Test fun focusModeClassic1920() = renderFocusMode(BeyGramStyle.MaterialClassic, 1920, 1080)
    @Test fun focusModeMaterial31920() = renderFocusMode(BeyGramStyle.Material, 1920, 1080)

    private fun renderDualContours(style: BeyGramStyle, width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        val slots = DesktopChromeSlots(
            chatTopPlayer = {
                SlimChatMediaBar(
                    state = UiChatMediaBarState(
                        messageId = 10L,
                        senderName = "Mira Volkova",
                        kind = ChatMediaBarKind.Voice,
                        playing = true,
                        positionMs = 14_000L,
                        durationMs = 42_000L,
                        speed = 1.5f,
                    ),
                    onTogglePlay = {},
                    onCycleSpeed = {},
                    onJumpToMessage = {},
                    onClose = {},
                )
            },
            chatListBottomDock = {
                ChatListMusicDock(session = session, panelOpen = false, onTogglePanel = {})
            },
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, style) {
                DarkM2Bridge {
                    CompositionLocalProvider(
                        LocalTrackArtworkOverride provides coverBitmap(),
                        LocalDesktopChrome provides slots,
                    ) {
                        ChatWorkspace(
                            state = ChatWorkspaceState(sampleChats(), 42L, sampleMessages()),
                            actions = ChatWorkspaceActions({}, {}, { _, _ -> }),
                            hooks = ChatWorkspaceHooks(),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("slimChatMediaBar").assertExists()
        onNodeWithTag("miniPlayer").assertExists()
        capture("dual-contours-${style.name.lowercase()}-${width}x$height", onRoot().captureToImage())
    }

    private fun renderRightPanel(tab: PlayerPanelTab, style: BeyGramStyle, width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        val slots = DesktopChromeSlots(
            chatListBottomDock = {
                ChatListMusicDock(session = session, panelOpen = true, onTogglePanel = {})
            },
            rightPanel = {
                DesktopPlayerSidePanel(
                    session = session,
                    onExpandFocus = {},
                    onClose = {},
                    initialTab = tab,
                    lyricsOverride = sampleLyrics(),
                )
            },
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, style) {
                DarkM2Bridge {
                    CompositionLocalProvider(
                        LocalTrackArtworkOverride provides coverBitmap(),
                        LocalDesktopChrome provides slots,
                    ) {
                        ChatWorkspace(
                            state = ChatWorkspaceState(sampleChats(), 42L, sampleMessages()),
                            actions = ChatWorkspaceActions({}, {}, { _, _ -> }),
                            hooks = ChatWorkspaceHooks(),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("desktopPlayerSidePanel").assertExists()
        onNodeWithTag("miniPlayer").assertExists()
        capture("right-panel-${tab.name.lowercase()}-${style.name.lowercase()}-${width}x$height", onRoot().captureToImage())
    }

    private fun renderFocusMode(style: BeyGramStyle, width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, style) {
                DarkM2Bridge {
                    CompositionLocalProvider(LocalTrackArtworkOverride provides coverBitmap()) {
                        Box(Modifier.fillMaxSize()) {
                            FullMusicPlayer(
                                session = session,
                                initialShowLyrics = true,
                                lyricsOverride = sampleLyrics(),
                            ) {}
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("fullPlayer").assertExists()
        onNodeWithTag("playerLyricsSheet").assertExists()
        onNodeWithText("Первый луч открывает новый горизонт").assertIsDisplayed()
        capture("focus-mode-${style.name.lowercase()}-${width}x$height", onRoot().captureToImage())
    }

    @Composable
    private fun DarkM2Bridge(content: @Composable () -> Unit) {
        val p = workspaceColors()
        MaterialTheme(
            colors = darkColors(
                primary = p.accent,
                onPrimary = p.onAccent,
                background = p.background,
                onBackground = p.text,
                surface = p.panel,
                onSurface = p.text,
            ),
            content = content,
        )
    }

    private fun sampleChats() = listOf(
        UiChat(42, "Дизайн-коллектив", "Mira: Слушаю новый трек", 2, isPinned = true, kind = UiChatKind.Group, isOnline = true, lastMessageTime = "10:42", statusText = "в сети"),
        UiChat(43, "Миканчик", "Ты уже видел новый релиз?", 4, kind = UiChatKind.Private, isOnline = true, lastMessageTime = "10:18"),
        UiChat(44, "Флудик", "Аня: Кофе в 16:00?", 12, kind = UiChatKind.Group, lastMessageTime = "09:56"),
        UiChat(45, "Сохранённые сообщения", "Заметки к релизу", 0, kind = UiChatKind.Saved, lastMessageTime = "Вчера"),
    )

    private fun sampleMessages() = listOf(
        UiMessage(1, "Привет! Проверяем два контура плеера на Desktop.", false, timeLabel = "10:42"),
        UiMessage(2, "Музыка внизу списка чатов, ГС под шапкой чата.", true, status = UiMessageStatus.Sent, timeLabel = "10:44", read = true),
        UiMessage(3, "И правая панель 380dp с вкладками Плеер / Текст / Очередь!", false, timeLabel = "10:45"),
    )

    private fun sampleLyrics() = LyricsLoadState.Ready(
        LyricsDocument(
            mode = LyricsMode.Synced,
            lines = listOf(
                LyricsLine(12_000L, "Тихий свет над ночным проспектом"),
                LyricsLine(42_000L, "Эхо шагов растворяется в ритме"),
                LyricsLine(70_000L, "Первый луч открывает новый горизонт"),
                LyricsLine(95_000L, "И музыка держит нас на одной волне"),
                LyricsLine(124_000L, "Сквозь стекло отражается город"),
            ),
            source = LyricsSource.YandexMusic,
        ),
    )

    private fun sampleSession(): MusicSession {
        val deck = object : MusicDeck {
            override val supportsCatalogStreams = true
            override val supportsSeek = true
            override val supportsVolume = true
            override suspend fun load(media: MusicMedia) {}
            override fun resume() {}
            override fun pause() {}
            override fun snapshot() = DeckState(74_000L, 214_000L, true)
            override fun clear() {}
            override suspend fun seekTo(positionMs: Long) = true
            override fun setVolume(volume: Float) {}
        }
        val session = MusicSession(deck, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        session.playQueue(
            listOf(
                QueueTrack("t1", "First Light", "Studio Session", MusicMedia.Demo, durationMs = 214_000L),
                QueueTrack("t2", "Night Drive", "Mira Volkova", MusicMedia.Demo, durationMs = 198_000L),
            ),
            startIndex = 0,
        )
        return session
    }

    private fun coverBitmap(): ImageBitmap {
        val size = 320
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, AwtColor(0x52, 0x3A, 0xC8), size.toFloat(), size.toFloat(), AwtColor(0x16, 0x8A, 0x9C))
        g.fillRect(0, 0, size, size)
        g.color = AwtColor(0xB9, 0x83, 0xFF, 210)
        g.fillOval(72, 42, 176, 176)
        g.color = AwtColor(0x1D, 0x20, 0x3A, 220)
        g.fillOval(48, 128, 224, 224)
        g.color = AwtColor(0xF5, 0xF7, 0xFF)
        g.font = AwtFont("SansSerif", AwtFont.BOLD, 34)
        g.drawString("FIRST", 92, 265)
        g.drawString("LIGHT", 88, 300)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray().decodeToImageBitmap()
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_PLAYER_ARCH_DIR") ?: "build/reports/tg-player-arch")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
    }
}
