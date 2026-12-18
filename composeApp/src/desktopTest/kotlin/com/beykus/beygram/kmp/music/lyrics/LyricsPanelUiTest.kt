package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLine
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsMode
import com.beykus.beygram.kmp.music.lyrics.LyricsSource
import com.beykus.beygram.kmp.ui.BeyGramTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LyricsPanelUiTest {
    @Test
    fun syncedLyricsHighlightSeekAndCopy() = runDesktopComposeUiTest(420, 700) {
        var position by mutableStateOf(5_200L)
        var seeked: Long? = null
        val document = LyricsDocument(
            mode = LyricsMode.Synced,
            lines = listOf(
                LyricsLine(1_000L, "Первая строка"),
                LyricsLine(5_000L, "Вторая строка"),
                LyricsLine(9_000L, "Третья строка"),
            ),
            source = LyricsSource.YandexMusic,
        )
        setContent {
            BeyGramTheme {
                MaterialTheme {
                    LyricsPanel(
                        state = LyricsLoadState.Ready(document),
                        positionMs = position,
                        onSeekTo = { seeked = it },
                    )
                }
            }
        }
        onNodeWithText("Текст песни").assertIsDisplayed()
        onNodeWithText("Вторая строка").assertIsDisplayed()
        onNodeWithText("Вторая строка").performClick()
        runOnIdle { assertEquals(5_000L, seeked) }

        onNodeWithTag("lyricsCopy").performClick()
        onNodeWithText("Скопировано").assertIsDisplayed()
    }

    @Test
    fun plainInstrumentalNotFoundAndErrorStates() = runDesktopComposeUiTest(420, 700) {
        var state by mutableStateOf<LyricsLoadState>(
            LyricsLoadState.Ready(
                LyricsDocument(
                    mode = LyricsMode.Plain,
                    lines = listOf(LyricsLine(null, "Первый куплет"), LyricsLine(null, "Второй куплет")),
                    plainText = "Первый куплет\n\nВторой куплет",
                    source = LyricsSource.LrcLib,
                ),
            ),
        )
        var retried = false
        setContent {
            BeyGramTheme {
                MaterialTheme {
                    LyricsPanel(
                        state = state,
                        positionMs = 0L,
                        onSeekTo = {},
                        onRetry = { retried = true },
                    )
                }
            }
        }
        onNodeWithText("Первый куплет").assertIsDisplayed()
        onNodeWithText("Второй куплет").assertIsDisplayed()

        state = LyricsLoadState.Ready(
            LyricsDocument(mode = LyricsMode.Instrumental, instrumental = true, source = LyricsSource.LrcLib),
        )
        waitForIdle()
        onNodeWithText("Инструментал").assertIsDisplayed()

        state = LyricsLoadState.NotFound
        waitForIdle()
        onNodeWithText("Текст не найден").assertIsDisplayed()

        state = LyricsLoadState.Error(retryable = true)
        waitForIdle()
        onNodeWithText("Не удалось загрузить текст").assertIsDisplayed()
        onNodeWithTag("lyricsRetry").performClick()
        runOnIdle { assertTrue(retried) }
    }
}
