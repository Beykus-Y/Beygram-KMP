package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLine
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsMode
import com.beykus.beygram.kmp.music.lyrics.activeLyricWordIndex
import com.beykus.beygram.kmp.ui.CLIPBOARD_BUSY_MESSAGE
import com.beykus.beygram.kmp.ui.rememberSafeClipboardCopy
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private enum class LinePhase { Past, Active, Upcoming }

/**
 * Lyrics panel for the music player. Shows synchronized LRC with auto-scroll and seek-on-click,
 * plain text, instrumental, not-found, loading and retryable error states.
 */
@Composable
fun LyricsPanel(
    state: LyricsLoadState,
    positionMs: Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    /**
     * Optional live position source read inside [derivedStateOf]. Passing this instead of a new
     * [positionMs] value every 180 ms keeps the lyrics panel and its parent from recomposing.
     */
    positionMsProvider: (() -> Long)? = null,
    presentation: LyricsPresentation = LyricsPresentation.Lines,
    onPresentationChange: ((LyricsPresentation) -> Unit)? = null,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val safeCopy = rememberSafeClipboardCopy()
    var copied by remember { mutableStateOf(false) }
    var copyError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copied, copyError) {
        if (copied || copyError != null) {
            delay(2_200)
            copied = false
            copyError = null
        }
    }
    val copyText = remember(state) {
        val document = (state as? LyricsLoadState.Ready)?.document ?: return@remember null
        if (document.mode != LyricsMode.Synced && document.mode != LyricsMode.Plain) return@remember null
        document.copyText().takeIf { it.isNotBlank() }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(if (geometry.glass) Color.Transparent else p.panel)
            .testTag("lyricsPanel"),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Текст песни",
                color = p.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            if (copyText != null) {
                TextButton(
                    onClick = {
                        if (safeCopy(copyText)) {
                            copied = true
                            copyError = null
                        } else {
                            copied = false
                            copyError = CLIPBOARD_BUSY_MESSAGE
                        }
                    },
                    modifier = Modifier.testTag("lyricsCopy"),
                ) {
                    Text(
                        if (copied) "Скопировано" else "Скопировать текст",
                        color = if (copied) p.online else p.accentInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        copyError?.let { msg ->
            Text(
                msg,
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("lyricsCopyError"),
            )
        }
        if (onPresentationChange != null && (state as? LyricsLoadState.Ready)?.document?.isSynced == true) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LyricsPresentation.entries.forEach { option ->
                    TextButton(
                        onClick = { onPresentationChange(option) },
                        modifier = Modifier.testTag("lyricsPresentation-${option.name}")
                            .semantics { selected = presentation == option },
                    ) {
                        Text(
                            if (option == LyricsPresentation.Lines) "Строки" else "Чернила",
                            color = if (option == presentation) p.accentInk else p.muted,
                            fontWeight = if (option == presentation) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        Box(Modifier.fillMaxSize()) {
            when (state) {
                LyricsLoadState.Loading -> LoadingState()
                LyricsLoadState.NotFound -> MessageState(
                    title = "Текст не найден",
                    subtitle = "Для этого трека текст пока не добавлен.",
                )
                is LyricsLoadState.Error -> MessageState(
                    title = "Не удалось загрузить текст",
                    subtitle = "Проверьте подключение к сети и попробуйте ещё раз.",
                    actionLabel = "Повторить".takeIf { onRetry != null },
                    onAction = onRetry,
                )
                is LyricsLoadState.Ready -> {
                    val document = state.document
                    when {
                        document.mode == LyricsMode.Instrumental ||
                            (document.instrumental && document.lines.isEmpty()) -> MessageState(
                            title = "Инструментал",
                            subtitle = "В этой композиции нет текста.",
                        )
                        document.mode == LyricsMode.Unavailable -> MessageState(
                            title = "Текст не найден",
                            subtitle = "Для этого трека текст пока не добавлен.",
                        )
                        document.isSynced -> {
                            val ink = if (presentation == LyricsPresentation.Ink) {
                                remember(document) { InkKineticTimeline(document) }
                            } else null
                            if (ink != null && ink.phrases.isNotEmpty()) {
                                InkKineticStage(ink, positionMs, positionMsProvider, onSeekTo)
                            } else {
                                SyncedLyricsView(
                                    document = document,
                                    positionMs = positionMs,
                                    positionMsProvider = positionMsProvider,
                                    onSeekTo = onSeekTo,
                                )
                            }
                        }
                        else -> PlainLyricsView(document)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingState() {
    val p = workspaceColors()
    Column(
        Modifier.fillMaxSize().testTag("lyricsLoading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(color = p.accent, strokeWidth = 3.dp)
        Spacer(Modifier.height(14.dp))
        Text("Загрузка текста…", color = p.muted, fontSize = 14.sp)
    }
}

@Composable
private fun MessageState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val p = workspaceColors()
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp).testTag("lyricsMessage"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            color = p.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            subtitle,
            color = p.muted,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(14.dp))
            Surface(
                color = p.accent,
                contentColor = p.onAccent,
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onAction)
                    .testTag("lyricsRetry"),
            ) {
                Text(
                    actionLabel,
                    color = p.onAccent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun SyncedLyricsView(
    document: LyricsDocument,
    positionMs: Long,
    positionMsProvider: (() -> Long)?,
    onSeekTo: (Long) -> Unit,
) {
    val p = workspaceColors()
    val listState = rememberLazyListState()
    val latestPosition by androidx.compose.runtime.rememberUpdatedState(positionMs)
    // Read the same backend clock for line and word highlighting. Only changed derived indices
    // recompose the view/active row; there is no separate animation or estimated word clock.
    val currentPosition = remember(positionMsProvider) { { positionMsProvider?.invoke() ?: latestPosition } }
    val activeIndex by remember(document,currentPosition) {
        derivedStateOf { document.activeLineIndex(currentPosition()) }
    }
    var userDetached by remember(document) { mutableStateOf(false) }
    var autoScrolling by remember { mutableStateOf(false) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(dragged) {
        if (dragged) userDetached = true
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && !autoScrolling) userDetached = true
        }
    }
    LaunchedEffect(document) {
        autoScrolling = true
        try {
            listState.scrollToItem(0)
        } finally {
            autoScrolling = false
        }
        userDetached = false
    }
    LaunchedEffect(activeIndex, userDetached, document) {
        if (!userDetached && activeIndex >= 0) {
            autoScrolling = true
            try {
                val viewport = listState.layoutInfo.viewportSize.height
                listState.animateScrollToItem(activeIndex, scrollOffset = -(viewport / 3))
            } catch (e: CancellationException) {
                throw e
            } finally {
                autoScrolling = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("lyricsList"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(
                items = document.lines,
                key = { index, line -> "$index:${line.timestampMs ?: -1L}" },
                contentType = { _, _ -> "lyric" },
            ) { index, line ->
                val phase = when {
                    index == activeIndex -> LinePhase.Active
                    index < activeIndex -> LinePhase.Past
                    else -> LinePhase.Upcoming
                }
                LyricLineRow(
                    line = line,
                    phase = phase,
                    nextLineMs = document.lines.getOrNull(index+1)?.timestampMs,
                    positionMsProvider = currentPosition,
                    onClick = {
                        val timestamp = line.timestampMs ?: return@LyricLineRow
                        userDetached = false
                        onSeekTo(timestamp)
                    },
                )
            }
        }
        if (userDetached && activeIndex >= 0) {
            Surface(
                color = p.accent,
                contentColor = p.onAccent,
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button) { userDetached = false }
                    .testTag("lyricsReturnToCurrent"),
            ) {
                Text(
                    "К текущему моменту",
                    color = p.onAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                )
            }
        }
    }
}

@Composable
private fun LyricLineRow(
    line: LyricsLine,
    phase: LinePhase,
    nextLineMs: Long?,
    positionMsProvider: () -> Long,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    val color = when (phase) {
        LinePhase.Active -> p.text
        // WCAG AA: past lines used alpha 0.42 (~2.6:1 in Light); muted token stays >= 4.5:1.
        LinePhase.Past -> p.muted
        LinePhase.Upcoming -> p.muted
    }
    val fontSize = if (phase == LinePhase.Active) 22.sp else 19.sp
    val lineHeight = if (phase == LinePhase.Active) 29.sp else 26.sp
    val weight = if (phase == LinePhase.Active) FontWeight.ExtraBold else FontWeight.Medium
    val shape = RoundedCornerShape(10.dp)
    val background = if (phase == LinePhase.Active) p.selection.copy(alpha = 0.55f) else Color.Transparent
    val words = remember(line,nextLineMs) { line.validatedWords(nextLineMs) }
    // Inactive rows never subscribe to the changing player position.
    val activeWord = if (phase == LinePhase.Active && words.isNotEmpty()) {
        val index by remember(words,positionMsProvider) {
            derivedStateOf { activeLyricWordIndex(words,positionMsProvider()) }
        }
        words.getOrNull(index)
    } else null
    val annotated = remember(line.text,activeWord,p.accentInk) {
        buildAnnotatedString {
            append(line.text.ifBlank { "♪" })
            activeWord?.let { word ->
                addStyle(SpanStyle(color = p.accentInk),word.startCharIndex,word.endCharIndexExclusive)
            }
        }
    }
    Text(
        text = annotated,
        color = if (activeWord != null) p.muted else color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = weight,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .clickable(enabled = line.timestampMs != null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .semantics {
                if (phase == LinePhase.Active) {
                    stateDescription = if (activeWord == null) "Текущая строка" else
                        "Текущая строка, активное слово: " +
                            line.text.substring(activeWord.startCharIndex,activeWord.endCharIndexExclusive)
                }
            },
    )
}

@Composable
private fun PlainLyricsView(document: LyricsDocument) {
    val p = workspaceColors()
    val paragraphs = remember(document) {
        val raw = document.plainText?.takeIf { it.isNotBlank() }
            ?: document.lines.joinToString("\n") { it.text }
        raw.split(Regex("\\n\\s*\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("lyricsPlain"),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(paragraphs, key = { index, _ -> "p-$index" }, contentType = { _, _ -> "paragraph" }) { index, block ->
            Text(
                text = block,
                color = p.text,
                fontSize = 18.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().testTag("lyricsParagraph-$index"),
            )
        }
    }
}
