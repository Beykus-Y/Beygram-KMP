package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.LyricWord
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLine
import com.beykus.beygram.kmp.music.lyrics.LyricsMode
import com.beykus.beygram.kmp.music.lyrics.ui.InkKineticTimeline
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsPresentation
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsPresentationStore
import com.beykus.beygram.kmp.music.lyrics.ui.inkProgress
import kotlin.test.*

class InkKineticTimelineTest {
    @Test fun exactPhrasesRebalanceFivePlusOneAndKeepRealCueGaps() {
        val raw = "aa bb cc dd ee ff"
        val words = List(6) { i -> LyricWord(1_000L + i * 400L,1_300L + i * 400L,i * 3,i * 3 + 2) }
        val timeline = InkKineticTimeline(LyricsDocument(LyricsMode.Synced,
            listOf(LyricsLine(1_000L,raw,words),LyricsLine(5_000L,"Plain fixture"))))
        assertEquals(listOf("aa bb cc dd","ee ff","Plain fixture"),timeline.phrases.map { it.text })
        assertEquals(listOf(4,2,0),timeline.phrases.map { it.words.size })
        assertEquals(words,timeline.phrases.take(2).flatMap { phrase -> phrase.words.map { it.cue } })
        assertEquals(-1,timeline.activeAt(999))
        assertEquals(0,timeline.activeAt(1_000))
        assertEquals(0,timeline.activeAt(2_499))
        assertEquals(-1,timeline.activeAt(2_500))
        assertEquals(1,timeline.activeAt(2_600))
        assertEquals(2,timeline.activeAt(5_000))
        assertEquals(-1,timeline.activeAt(10_000))
        assertEquals(0,timeline.activeAt(1_150),"Backward seek returns the original phrase")
        assertNull(inkProgress(words[0],999))
        assertEquals(0f,inkProgress(words[0],1_000))
        assertEquals(0.5f,inkProgress(words[0],1_150))
        assertNull(inkProgress(words[0],1_300))
        assertNull(inkProgress(words[1],1_350))
        assertEquals(timeline.phrases[1],timeline.previewAfter(0))
    }

    @Test fun unsupportedOrMalformedWordsKeepWholeTextWithoutAnyInventedCue() {
        val lines = listOf(
            LyricsLine(1_000L,"aa + bb",listOf(LyricWord(1_000,1_500,0,2),LyricWord(1_600,2_000,5,7))),
            LyricsLine(3_000L,"עברית",listOf(LyricWord(3_000,3_500,0,5))),
            LyricsLine(5_000L,"a🎨b",listOf(LyricWord(5_000,5_500,0,4))),
            LyricsLine(7_000L,"plain fixture"),
            LyricsLine(9_000L,"")
        )
        val timeline = InkKineticTimeline(LyricsDocument(LyricsMode.Synced,lines))
        assertEquals(lines.take(4).map { it.text },timeline.phrases.map { it.text })
        assertTrue(timeline.phrases.all { it.words.isEmpty() })
        assertEquals(-1,timeline.activeAt(9_000L))
        val bad = InkKineticTimeline(LyricsDocument(LyricsMode.Synced,
            listOf(LyricsLine(1_000L,"first"),LyricsLine(1_000L,"duplicate"))))
        assertTrue(bad.phrases.isEmpty())
        val blankGap = InkKineticTimeline(LyricsDocument(LyricsMode.Synced,
            listOf(LyricsLine(1_000,"left"),LyricsLine(2_000,""),LyricsLine(2_500,"right"))))
        assertNull(blankGap.previewAfter(0))
        assertEquals(-1,blankGap.activeAt(2_000))
    }

    @Test fun selectedPresentationPersistsAndUnknownValuesFallBackToLines() {
        var raw: String? = "unknown"
        val store = LyricsPresentationStore({ raw },{ raw = it })
        assertEquals(LyricsPresentation.Lines,store.mode.value)
        store.select(LyricsPresentation.Ink)
        assertEquals("Ink",raw)
        assertEquals(LyricsPresentation.Ink,LyricsPresentationStore({ raw },{}).mode.value)
        store.select(LyricsPresentation.Lines)
        assertEquals("Lines",raw)
    }
}
