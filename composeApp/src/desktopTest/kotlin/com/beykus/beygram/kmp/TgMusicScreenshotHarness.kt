package com.beykus.beygram.kmp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.decodeToImageBitmap
import com.beykus.beygram.kmp.ui.BeyGramTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.Track
import com.beykus.beygram.kmp.music.TrackId
import com.beykus.beygram.kmp.music.YandexPlaylist
import com.beykus.beygram.kmp.ui.BeyGramTheme
import java.awt.Color as AwtColor
import java.awt.Font as AwtFont
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * 1920x1080 and 1280x800 evidence for the full-screen player and the Music library screen.
 * Run with: :composeApp:desktopTest --tests "*TgMusicScreenshotHarness*"
 */
@OptIn(ExperimentalTestApi::class)
class TgMusicScreenshotHarness {
    @Test
    fun fullPlayer1920x1080() = renderFullPlayer(1920, 1080)
    @Test
    fun fullPlayer1280x800() = renderFullPlayer(1280, 800)
    @Test
    fun fullPlayerLyrics1920x1080() = renderFullPlayerLyrics(1920, 1080)
    @Test
    fun fullPlayerLyrics1280x800() = renderFullPlayerLyrics(1280, 800)
    @Test
    fun musicLibrary1920x1080() = renderMusicLibrary(1920, 1080)
    @Test
    fun musicLibrary1280x800() = renderMusicLibrary(1280, 800)

    private fun renderFullPlayer(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        setContent {
            BeyGramTheme {
                DarkMusicTheme {
                    CompositionLocalProvider(LocalTrackArtworkOverride provides coverBitmap()) {
                        Box(Modifier.fillMaxSize()) {
                            FullMusicPlayer(session) {}
                        }
                    }
                }
            }
        }
        waitForIdle()
        listOf("playerCollapse", "playerQueue", "playerCover", "playerSeek", "playerPosition", "playerDuration",
            "playerShuffle", "playerPrev", "playerPlayPause", "playerNext", "playerRepeat", "playerLike", "playerLyrics", "playerVolume")
            .forEach { onNodeWithTag(it, useUnmergedTree = true).assertExists() }
        onNodeWithText("First Light").assertIsDisplayed()
        capture("full-player-${width}x$height-dark", onRoot().captureToImage())
    }

    private fun renderFullPlayerLyrics(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        val sampleLyrics = com.beykus.beygram.kmp.music.lyrics.LyricsLoadState.Ready(
            com.beykus.beygram.kmp.music.lyrics.LyricsDocument(
                mode = com.beykus.beygram.kmp.music.lyrics.LyricsMode.Synced,
                lines = listOf(
                    com.beykus.beygram.kmp.music.lyrics.LyricsLine(12_000L, "Тихий свет над ночным проспектом"),
                    com.beykus.beygram.kmp.music.lyrics.LyricsLine(42_000L, "Эхо шагов растворяется в ритме"),
                    com.beykus.beygram.kmp.music.lyrics.LyricsLine(70_000L, "Первый луч открывает новый горизонт"),
                    com.beykus.beygram.kmp.music.lyrics.LyricsLine(95_000L, "И музыка держит нас на одной волне"),
                    com.beykus.beygram.kmp.music.lyrics.LyricsLine(124_000L, "Сквозь стекло отражается город"),
                ),
                source = com.beykus.beygram.kmp.music.lyrics.LyricsSource.YandexMusic,
            ),
        )
        setContent {
            BeyGramTheme {
                DarkMusicTheme {
                    Box(Modifier.fillMaxSize()) {
                        FullMusicPlayer(session, initialShowLyrics = true, lyricsOverride = sampleLyrics) {}
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("playerLyricsSheet").assertExists()
        onNodeWithTag("lyricsPanel").assertExists()
        onNodeWithText("Первый луч открывает новый горизонт").assertIsDisplayed()
        capture("full-player-lyrics-${width}x$height-dark", onRoot().captureToImage())
    }

    private fun renderMusicLibrary(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val session = sampleSession()
        setContent {
            BeyGramTheme {
                DarkMusicTheme {
                    Box(Modifier.fillMaxSize()) {
                        MusicLibraryScreen(session = session, onBack = {}) {
                            PreviewCatalog()
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Музыка").assertIsDisplayed()
        onNodeWithText("Локальный файл").assertIsDisplayed()
        onNodeWithText("BeykusY", substring = true).assertIsDisplayed()
        onNodeWithText("Анна Модорова", substring = true).assertIsDisplayed()
        capture("music-library-${width}x$height-dark", onRoot().captureToImage())
    }

    @Composable
    private fun DarkMusicTheme(content: @Composable () -> Unit) {
        MaterialTheme(
            colors = darkColors(
                primary = Color(0xFF8E7BFF),
                onPrimary = Color(0xFF111318),
                background = Color(0xFF0E1015),
                onBackground = Color(0xFFECEFF4),
                surface = Color(0xFF171920),
                onSurface = Color(0xFFECEFF4),
            ),
            content = content,
        )
    }

    @Composable
    private fun PreviewCatalog() {
        val tracks = listOf(
            Track(TrackId(Provider.YANDEX, "1"), "First Light", "Studio Session", 214_000, artworkUrl = "https://example.invalid/1.jpg"),
            Track(TrackId(Provider.YANDEX, "2"), "Afterglow", "BeyGram Originals", 12_000, artworkUrl = "https://example.invalid/2.jpg"),
            Track(TrackId(Provider.YANDEX, "3"), "Night Drive", "Mira Volkova", 198_000, artworkUrl = "https://example.invalid/3.jpg"),
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "ПЛЕЙЛИСТЫ",
                color = androidx.compose.ui.graphics.Color(0xFF8B92A5),
                fontSize = 12.sp,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 2.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                YandexPlaylistCard(
                    YandexPlaylist(kind = "1001", title = "Дизайн и код", trackCount = 42, ownerUid = "1", ownerName = "BeykusY"),
                    {},
                )
                YandexPlaylistCard(
                    YandexPlaylist(kind = "1002", title = "Утренний джаз", trackCount = 28, ownerUid = "2", ownerName = "Анна Модорова"),
                    {},
                )
                YandexPlaylistCard(
                    YandexPlaylist(kind = "1003", title = "Ночной драйв", trackCount = 17, ownerUid = "3", ownerName = "BeyGram Originals"),
                    {},
                )
                YandexPlaylistCard(
                    YandexPlaylist(kind = "1004", title = "Фокус на день", trackCount = 64, ownerUid = "4", ownerName = "Studio Team"),
                    {},
                )
                YandexPlaylistCard(
                    YandexPlaylist(kind = "1005", title = "Любимое", trackCount = 31, ownerUid = "5", ownerName = "Миканчик"),
                    {},
                )
            }
            Spacer(Modifier.height(2.dp))
            YandexTrackListCard(
                title = "Недавно прослушано",
                tracks = tracks,
                likedIds = emptySet(),
                canPlay = true,
                busy = false,
                resolvingId = null,
                likingId = null,
                onPlay = {},
                onLike = {},
            )
        }
    }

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
        val session = MusicSession(deck, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        session.playQueue(
            listOf(
                QueueTrack("a", "First Light", "Studio Session", MusicMedia.Demo, artworkUrl = "https://example.invalid/cover.jpg", durationMs = 214_000L),
                QueueTrack("b", "Afterglow", "BeyGram Originals", MusicMedia.Demo, artworkUrl = "https://example.invalid/cover2.jpg", durationMs = 12_000L),
            ),
        )
        return session
    }

    private fun coverBitmap(): ImageBitmap {
        val image = BufferedImage(320, 320, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = AwtColor(0x26, 0x1C, 0x48)
        g.fillRect(0, 0, 320, 320)
        g.color = AwtColor(0x7A, 0x63, 0xD9)
        g.fillOval(96, 42, 128, 128)
        g.color = AwtColor(0x3B, 0x31, 0x66)
        g.fillOval(60, 108, 200, 200)
        g.color = AwtColor(0xEC, 0xEF, 0xF4)
        g.font = AwtFont("SansSerif", AwtFont.BOLD, 34)
        g.drawString("FIRST", 92, 270)
        g.drawString("LIGHT", 88, 304)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray().decodeToImageBitmap()
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_MUSIC_FRAME_DIR") ?: "build/reports/tg-music-frames")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
        println("MUSIC_FRAME: ${file.absolutePath}")
    }
}
