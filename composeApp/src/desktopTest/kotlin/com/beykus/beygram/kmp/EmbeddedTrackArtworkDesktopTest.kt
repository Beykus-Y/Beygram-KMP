package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ui.BeyGramTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.*

internal fun syntheticArtworkPng(rgb: Int = 0xffe42030.toInt(), width: Int = 32, height: Int = 24): ByteArray {
    val bitmap = BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB)
    repeat(height) { y -> repeat(width) { x -> bitmap.setRGB(x,y,rgb) } }
    return ByteArrayOutputStream().use { out -> check(ImageIO.write(bitmap,"png",out)); out.toByteArray() }
}

internal fun imageCenterPixel(image: ImageBitmap): Int {
    val pixels = IntArray(image.width * image.height)
    image.readPixels(pixels)
    return pixels[(image.height / 2) * image.width + image.width / 2]
}

internal fun assertSyntheticCover(image: ImageBitmap) {
    val pixel = imageCenterPixel(image)
    assertTrue(((pixel ushr 16) and 255) > 200 && ((pixel ushr 8) and 255) < 70 && (pixel and 255) < 80,
        "Expected pixels from red synthetic APIC, got ${pixel.toUInt().toString(16)}")
}

internal class ArtworkFixtureDeck : MusicDeck {
    override val supportsCatalogStreams = false
    var playing = false
    var loads = 0
    override suspend fun load(media: MusicMedia) { loads++; playing = false }
    override fun resume() { playing = true }
    override fun pause() { playing = false }
    override fun clear() { playing = false }
    override fun snapshot() = DeckState(0,4000,playing)
}

@OptIn(ExperimentalTestApi::class)
class EmbeddedTrackArtworkDesktopTest {
    @Test fun preparedPathScopeSizeAndArtworkDecoderAreFailClosed() = runBlocking {
        val root = Files.createTempDirectory("embedded-artwork")
        val unrelated = Files.createTempFile("other-account",".mp3")
        try {
            val file = Files.write(root.resolve("fixture.mp3"),embeddedId3Fixture(syntheticArtworkPng()))
            // The production TDLib path capability receives checkedTelegramMusicPath's
            // canonical ref, not an arbitrary temporary path (Windows can use 8.3 aliases).
            val prepared = assertNotNull(checkedTelegramMusicPath(root.toString(),file.toString(),Files.size(file).toInt()))
            assertTrue(Files.isSameFile(file,java.nio.file.Paths.get(prepared)))
            var allowed = false
            val capability = assertNotNull(telegramEmbeddedArtworkSource(root.toString(),prepared,Files.size(file).toInt()) { allowed })
            assertNull(capability.load())
            allowed = true
            val image = assertNotNull(capability.load(),"Canonical prepared file must decode")
            assertEquals(32,image.width); assertEquals(24,image.height); assertSyntheticCover(image)
            assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),prepared,1) { true }).load())
            if (file.toAbsolutePath().normalize() != file.toRealPath()) {
                // Raw equivalent aliases are deliberately not accepted as a prepared ref.
                assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),file.toString(),100_000) { true }).load())
            }
            Files.write(unrelated,Files.readAllBytes(file))
            assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),unrelated.toRealPath().toString(),100_000) { true }).load())
            val large = Files.write(root.resolve("large.mp3"),
                embeddedId3Fixture(syntheticArtworkPng(width=2049,height=1)))
            val largePrepared = assertNotNull(checkedTelegramMusicPath(root.toString(),large.toString(),100_000))
            assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),largePrepared,100_000) { true }).load())
            val alias = root.resolve("alias.mp3")
            if (runCatching { Files.createSymbolicLink(alias,unrelated.toRealPath()) }.isSuccess) {
                assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),alias.toString(),100_000) { true }).load())
                assertNull(desktopPickedMusicMedia(alias.toFile()).artworkSource)
            }
            val insideAlias = root.resolve("same-account-link.mp3")
            if (runCatching { Files.createSymbolicLink(insideAlias,file.toRealPath()) }.isSuccess) {
                assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),insideAlias.toString(),100_000) { true }).load())
                assertNull(desktopPickedMusicMedia(insideAlias.toFile()).artworkSource)
            }
            val child = Files.createDirectory(root.resolve("ordinary"))
            val childFile = Files.write(child.resolve("song.mp3"),Files.readAllBytes(file))
            val parentAlias = root.resolve("ordinary-alias")
            if (runCatching { Files.createSymbolicLink(parentAlias,child.toRealPath()) }.isSuccess) {
                val aliasFile = parentAlias.resolve("song.mp3")
                assertNull(assertNotNull(telegramEmbeddedArtworkSource(root.toString(),aliasFile.toString(),100_000) { true }).load())
                val pickedAlias = desktopPickedMusicMedia(aliasFile.toFile())
                assertEquals(childFile.toRealPath().toString(),pickedAlias.ref)
                assertSyntheticCover(assertNotNull(assertNotNull(pickedAlias.artworkSource).load()))
                Files.delete(parentAlias)
            }
            val picked = desktopPickedMusicMedia(file.toFile())
            assertEquals(file.toRealPath().toString(),picked.ref)
            val pickedArtwork = assertNotNull(picked.artworkSource,"An explicit ordinary-file pick opts into artwork")
            assertSyntheticCover(assertNotNull(pickedArtwork.load()))
            Files.write(file,Files.readAllBytes(file) + byteArrayOf(1))
            assertNull(pickedArtwork.load(),"A changed selected file cannot reuse its artwork capability")
        } finally { root.toFile().deleteRecursively(); Files.deleteIfExists(unrelated) }
    }

    @Test fun actualCurrentPlayerShowsLocalPixelsOnlyWithExplicitCapability() = runDesktopComposeUiTest(460,700) {
        val root = Files.createTempDirectory("player-artwork")
        try {
            val file = Files.write(root.resolve("song.mp3"),embeddedId3Fixture(syntheticArtworkPng()))
            var authority by mutableStateOf(true)
            val deck = ArtworkFixtureDeck()
            lateinit var session: MusicSession
            var prepares = 0
            val track = TelegramMusicTrack(TelegramMusicOrigin(99,42,8),27,"Synthetic music","Fixture",4000L,
                { authority }, {
                    prepares++
                    val prepared = checkNotNull(checkedTelegramMusicPath(root.toString(),file.toString(),100_000))
                    MusicMedia.Local(prepared,telegramEmbeddedArtworkSource(root.toString(),prepared,100_000) { authority })
                })
            setContent {
                val scope = rememberCoroutineScope()
                session = remember { MusicSession(deck,scope) }
                BeyGramTheme { DesktopPlayerSidePanel(session,{}, {}) }
            }
            runOnIdle {
                assertEquals(0,prepares)
                assertNull(session.embeddedArtwork)
                session.playQueue(listOf(track.queueTrack()))
            }
            waitUntil(timeoutMillis=8_000) { session.embeddedArtwork != null }
            runOnIdle { assertEquals(1,prepares); assertTrue(deck.playing) }
            assertSyntheticCover(onNodeWithTag("playerCover").captureToImage())
            runOnIdle {
                authority = false
                // The getter checks the grant even before the authority observer stops the deck.
                assertNull(session.embeddedArtwork)
                assertFalse(session.enforceTelegramMusicAuthority())
            }
            runOnIdle {
                // A mere local/path string from another caller proves no artwork permission.
                session.play("No capability","Fixture",MusicMedia.Local(file.toString()))
            }
            waitUntil(timeoutMillis=4_000) { session.currentTrack?.title == "No capability" && !session.busy }
            runOnIdle { assertNull(session.embeddedArtwork) }
            val replacement = imageCenterPixel(onNodeWithTag("playerCover").captureToImage())
            assertFalse(((replacement ushr 16) and 255) > 200 && ((replacement ushr 8) and 255) < 70)
            runOnIdle { session.stop() }
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun lateDecodeCannotPublishOnNextOrAfterStop() = runTest {
        val root = Files.createTempDirectory("late-artwork")
        try {
            val path = Files.write(root.resolve("cover.mp3"),embeddedId3Fixture(syntheticArtworkPng()))
            val bitmap = assertNotNull(assertNotNull(desktopPickedMusicMedia(path.toFile()).artworkSource).load())
            val deck = ArtworkFixtureDeck()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val late = LocalTrackArtworkSource {
                // Model a non-cooperative decoder that returns after next has cancelled it.
                withContext(NonCancellable) {
                    entered.complete(Unit)
                    release.await()
                    bitmap
                }
            }
            val session = MusicSession(deck,this,ioDispatcher=StandardTestDispatcher(testScheduler))
            session.playQueue(listOf(
                QueueTrack(key="one",title="First",artist="",media=MusicMedia.Local(path.toString(),late)),
                QueueTrack(key="two",title="Second",artist="",media=MusicMedia.Local(path.toString())),
            ))
            testScheduler.runCurrent()
            assertTrue(entered.isCompleted)
            assertTrue(deck.playing)
            session.next()
            testScheduler.runCurrent()
            assertEquals("Second",session.title)
            release.complete(Unit)
            testScheduler.runCurrent()
            assertNull(session.embeddedArtwork)
            session.play("Selected","Fixture",MusicMedia.Local(path.toString(),LocalTrackArtworkSource { bitmap }))
            testScheduler.runCurrent()
            assertSame(bitmap,session.embeddedArtwork)
            session.stop()
            assertNull(session.embeddedArtwork)
            testScheduler.runCurrent()
            var permitted = true
            val grantEntered = CompletableDeferred<Unit>()
            val grantRelease = CompletableDeferred<Unit>()
            val privateSource = LocalTrackArtworkSource {
                withContext(NonCancellable) {
                    grantEntered.complete(Unit)
                    grantRelease.await()
                    bitmap
                }
            }
            val track = TelegramMusicTrack(TelegramMusicOrigin(99,42,8),27,"Private","",4000L,
                { permitted }, { MusicMedia.Local(path.toString(),privateSource) })
            session.playQueue(listOf(track.queueTrack()))
            testScheduler.runCurrent()
            assertTrue(grantEntered.isCompleted)
            permitted = false
            grantRelease.complete(Unit)
            testScheduler.runCurrent()
            // The result arrived for the same generation, but the live grant is gone.
            assertNull(session.embeddedArtwork)
            assertFalse(deck.playing)
            session.stop()
            testScheduler.runCurrent()
        } finally { root.toFile().deleteRecursively() }
    }
}
