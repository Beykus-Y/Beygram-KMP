package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceColors

/** The Ink direction's core stage: serif phrase, italic/bold exact word and timed ink sweep.
 * No 3D camera, beat-reactive art or fabricated word timestamps.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun InkKineticStage(
    timeline: InkKineticTimeline,
    positionMs: Long,
    positionMsProvider: (() -> Long)?,
    onSeekTo: (Long) -> Unit,
) {
    val p = workspaceColors()
    val latestPosition by rememberUpdatedState(positionMs)
    val clock = remember(positionMsProvider) { { positionMsProvider?.invoke() ?: latestPosition } }
    val index by remember(timeline,clock) { derivedStateOf { timeline.activeAt(clock()) } }
    val phrase = timeline.phrases.getOrNull(index)

    BoxWithConstraints(Modifier.fillMaxSize().testTag("lyricsInkStage")) {
        val font = when {
            maxWidth < 320.dp -> 23.sp
            maxWidth < 520.dp -> 29.sp
            else -> 38.sp
        }
        if (phrase == null) {
            Text("♪", color = p.muted, fontSize = font, modifier = Modifier.align(Alignment.Center)
                .testTag("lyricsInkGap").semantics { stateDescription = "Нет активной фразы" })
        } else {
            // Scroll only in the exceptional case where large accessibility fonts or a
            // long unsplittable phrase exceed the viewport. No clipping / ellipsis of lyrics.
            val scroll = remember(timeline, index) { androidx.compose.foundation.ScrollState(0) }
            Column(
                Modifier.align(Alignment.Center).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (phrase.words.isEmpty()) {
                    Text(
                        text = phrase.text, color = p.text,
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
                        fontSize = font, lineHeight = font * 1.24f, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().testTag("lyricsInkLine")
                            .clickable(role = Role.Button) { onSeekTo(phrase.startMs) },
                    )
                } else {
                    val active by remember(phrase, clock) {
                        derivedStateOf {
                            val at = clock()
                            phrase.words.indexOfFirst { inkProgress(it.cue,at) != null }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().testTag("lyricsInkPhrase")
                            .clickable(role = Role.Button) { onSeekTo(phrase.startMs) }
                            .semantics { stateDescription = "Текущая фраза" },
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        phrase.words.forEachIndexed { wordIndex, word ->
                            InkStageWord(word, wordIndex, active == wordIndex, font, clock)
                        }
                    }
                }
                timeline.previewAfter(index)?.let { next ->
                    Text(
                        next.text, color = p.muted, fontSize = 16.sp, lineHeight = 21.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().testTag("lyricsInkUpcoming")
                            .clickable(role = Role.Button) { onSeekTo(next.startMs) },
                    )
                }
            }
        }
    }
}

@Composable
private fun InkStageWord(word: InkWord, index: Int, active: Boolean, font: TextUnit, clock: () -> Long) {
    val p = workspaceColors()
    // Actual sampled progress; no animation clock or delayed catch-up after pause/seek.
    val progress by remember(word,clock,active) {
        derivedStateOf { if (active) inkProgress(word.cue,clock()) else null }
    }
    var singleLine by remember(word,font,active) { mutableStateOf(false) }
    val ink = lerp(p.text,p.accentInk,0.45f)
    val amount = progress
    Box(
        Modifier.testTag("lyricsInkWord-$index")
            .semantics {
                if (amount != null) {
                    stateDescription = "Активное слово"
                    if (singleLine) progressBarRangeInfo = ProgressBarRangeInfo(amount,0f..1f)
                }
            }
            .drawWithContent {
                drawContent()
                if (amount != null && singleLine) {
                    // Same Ink underline proportions as original Android KineticDirection.
                    val stroke = size.height * 0.045f
                    val origin = Offset(0f,size.height - stroke)
                    val radius = CornerRadius(stroke,stroke)
                    drawRoundRect(p.accentInk.copy(alpha = 0.20f),origin,Size(size.width,stroke),radius)
                    if (amount > 0f) drawRoundRect(p.accentInk,origin,Size(size.width * amount,stroke),radius)
                }
            }
            .padding(bottom = 2.dp),
    ) {
        Text(
            text = word.text,
            color = if (amount != null) ink else p.text,
            fontFamily = FontFamily.Serif,
            fontWeight = if (amount != null) FontWeight.Bold else FontWeight.Medium,
            fontStyle = if (amount != null) FontStyle.Italic else FontStyle.Normal,
            fontSize = font,
            lineHeight = font * 1.24f,
            onTextLayout = { singleLine = it.lineCount == 1 },
        )
    }
}
