package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Box
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MusicPlayerUiTest {
    private class UiDeck : MusicDeck {
        override val supportsCatalogStreams = true
        override val supportsSeek = true
        override val supportsVolume = true
        var playing = true
        override suspend fun load(media: MusicMedia) {}
        override fun resume() { playing = true }
        override fun pause() { playing = false }
        override fun snapshot() = DeckState(250L, 1_000L, playing)
        override fun clear() { playing = false }
        override suspend fun seekTo(positionMs: Long) = true
        override fun setVolume(volume: Float) {}
    }

    @Test fun miniPlayerExpandsToFullPlayerWithQueueSeekVolumeLikeAndModes() = runDesktopComposeUiTest(390, 844) {
        val deck = UiDeck()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val session = MusicSession(deck, scope)
        session.playQueue(
            listOf(
                QueueTrack("a", "Alpha", "Artist", MusicMedia.Demo, durationMs = 1_000L, bgMixEligible = true),
                QueueTrack("b", "Beta", "Artist", MusicMedia.Demo, durationMs = 1_000L, bgMixEligible = true),
            ),
            startIndex = 0,
        )
        var expanded by mutableStateOf(false)
        setContent {
            BeyGramTheme {
                MaterialTheme {
                    Box {
                        MiniMusicPlayer(session) { expanded = true }
                        if (expanded) FullMusicPlayer(session) { expanded = false }
                    }
                }
            }
        }
        onNodeWithTag("miniPlayer").assertExists()
        onNodeWithText("Artist — Alpha").assertExists()
        onNodeWithTag("miniPrev").assertExists()
        onNodeWithTag("miniPlayPause").assertExists()
        onNodeWithTag("miniNext").assertExists()
        onNodeWithTag("miniClose").assertExists()
        onNodeWithTag("musicClock", useUnmergedTree = true).assertExists()

        onNodeWithTag("miniPlayer").performClick()
        onNodeWithTag("fullPlayer").assertExists()
        onNodeWithTag("playerSeek").assertExists()
        onNodeWithTag("playerShuffle").assertExists()
        onNodeWithTag("playerPrev").assertExists()
        onNodeWithTag("playerPlayPause").assertExists()
        onNodeWithTag("playerNext").assertExists()
        onNodeWithTag("playerRepeat").assertExists()
        onNodeWithTag("playerLike").assertExists()
        onNodeWithTag("playerQueue").assertExists()
        onNodeWithTag("bgMediaChip").assertExists()
        onNodeWithTag("playerVolume").assertExists()

        onNodeWithTag("playerShuffle").performClick()
        runOnIdle { assertTrue(session.shuffleEnabled) }
        onNodeWithTag("playerRepeat").performClick()
        runOnIdle { assertEquals(PlaybackRepeatMode.All, session.repeatMode) }
        onNodeWithTag("playerLike").performScrollTo().performClick()
        runOnIdle { assertTrue(session.liked) }
        onNodeWithText("избранном", substring = true).assertExists()

        onNodeWithTag("playerQueue").performClick()
        onNodeWithTag("queuePanel").assertExists()
        onNodeWithTag("queueRow-0").assertExists()
        onNodeWithTag("queueRow-1").assertExists()
        onNodeWithTag("queueRow-1").performClick()
        runOnIdle { assertEquals("Beta", session.title) }
        onNodeWithTag("queuePanel").assertDoesNotExist()

        onNodeWithTag("playerPlayPause").performClick()
        runOnIdle { assertFalse(deck.playing) }

        onNodeWithTag("playerCollapse").performClick()
        onNodeWithTag("fullPlayer").assertDoesNotExist()
    }
}
