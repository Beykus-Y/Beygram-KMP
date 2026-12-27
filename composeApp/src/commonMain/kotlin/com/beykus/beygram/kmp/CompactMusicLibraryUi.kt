package com.beykus.beygram.kmp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextField
import androidx.compose.material.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry

/** Use the existing workspace breakpoint; source/provider/controller state lives above these presentation choices. */
internal val LocalCompactMusicLayout = staticCompositionLocalOf { false }

@Composable
internal fun CompactMusicHeader(onBack: () -> Unit) {
    val p = workspaceColors()
    Box(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp).testTag("compactMusicHeader"),
        contentAlignment = Alignment.Center,
    ) {
        DesktopIconButton(
            glyph = DesktopGlyph.Back,
            contentDescription = "Назад к BeyGram",
            onClick = onBack,
            size = 48.dp,
            glyphSize = 23.dp,
            shape = CircleShape,
            tooltip = "Назад к чатам",
            modifier = Modifier.align(Alignment.CenterStart).testTag("musicBackToChats"),
        )
        Text(
            "Музыка",
            color = p.text,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 52.dp, vertical = 10.dp).semantics { heading() },
        )
    }
}

/** Real local playback actions, not a simulated library/favorites/recommendations. */
@Composable
internal fun CompactMusicActions(session: MusicSession, picker: (() -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = LocalDensity.current.fontScale >= 1.4f || maxWidth < 266.dp
        val demo: @Composable (Modifier) -> Unit = { modifier ->
            CompactMusicShortcut(
                "Afterglow", "Демо", DesktopGlyph.Music,
                session.available && !session.busy, "musicPlayAfterglow",
                onClick = { session.play("Afterglow", "BeyGram Originals", MusicMedia.Demo) },
                modifier = modifier,
            )
        }
        val pick: @Composable (Modifier) -> Unit = { modifier ->
            if (picker != null) {
                CompactMusicShortcut(
                    "Локальный файл", null, DesktopGlyph.Folder,
                    !session.busy, "musicLocalFile", picker, modifier,
                )
            }
        }
        if (stack) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (picker != null) pick(Modifier.fillMaxWidth())
            demo(Modifier.fillMaxWidth())
        } else Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (picker != null) pick(Modifier.weight(1f))
            demo(Modifier.weight(1f))
        }
    }
}

@Composable
private fun CompactMusicShortcut(
    label: String,
    subtitle: String?,
    glyph: DesktopGlyph,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val p = workspaceColors()
    val shape = RoundedCornerShape(workspaceGeometry().buttonRadius)
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape).background(p.soft)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopGlyphIcon(glyph, if (enabled) p.accentInk else p.disabled, Modifier.size(21.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) p.text else p.disabled, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, color = p.muted, fontSize = 12.sp)
        }
    }
}

/** The original mobile search pill, wired to the existing provider's actual query and submit callbacks. */
@Composable
internal fun CompactMusicSearch(
    query: String,
    setQuery: (String) -> Unit,
    enabled: Boolean,
    submit: () -> Unit,
    tag: String,
    onClear: (() -> Unit)? = null,
    ignoreShiftEnter: Boolean = false,
) {
    val p = workspaceColors()
    val canSubmit = enabled && query.isNotBlank()
    TextField(
        value = query,
        onValueChange = setQuery,
        enabled = enabled,
        placeholder = { Text("Поиск музыки", color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        leadingIcon = {
            DesktopGlyphIcon(DesktopGlyph.Search, p.muted, Modifier.size(20.dp))
        },
        trailingIcon = if (query.isNotBlank()) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onClear != null) DesktopIconButton(
                        glyph = DesktopGlyph.Close, contentDescription = "Очистить поиск", onClick = onClear,
                        enabled = enabled, size = 48.dp, glyphSize = 17.dp, tooltip = null,
                        modifier = Modifier.testTag("${tag}Clear"),
                    )
                    DesktopIconButton(
                        glyph = DesktopGlyph.Search, contentDescription = "Найти", onClick = submit,
                        enabled = canSubmit, size = 48.dp, glyphSize = 20.dp, tint = p.accentInk, tooltip = null,
                        modifier = Modifier.testTag("${tag}Submit"),
                    )
                }
            }
        } else null,
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.textFieldColors(
            textColor = p.text, backgroundColor = p.soft, cursorColor = p.accentInk,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (canSubmit) submit() }),
        modifier = Modifier.fillMaxWidth().testTag(tag)
            .semantics { contentDescription = "Поиск музыки" }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Enter &&
                    (!ignoreShiftEnter || !event.isShiftPressed)) {
                    if (canSubmit) submit()
                    true
                } else false
            },
    )
}

/** Original SimpleMusicHome's soft discovery row rather than a branded desktop billboard. */
@Composable
internal fun CompactYandexWaveHero(
    starting: Boolean,
    active: Boolean,
    playing: Boolean,
    subtitle: String,
    accountName: String,
    onPrimary: () -> Unit,
    onSettings: () -> Unit,
    onLogout: () -> Unit,
) {
    val p = workspaceColors()
    ProviderWorkspaceCard(Modifier.fillMaxWidth().testTag("compactYandexWave")) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .clickable(enabled = !starting, role = Role.Button,
                        onClickLabel = if (active && playing) "Пауза" else "Слушать",
                        onClick = onPrimary)
                    .testTag("yandexWavePrimary")
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (starting) CircularProgressIndicator(Modifier.size(24.dp), color = p.accentInk, strokeWidth = 2.dp)
                else Canvas(Modifier.size(26.dp)) {
                    val stroke = 1.9.dp.toPx()
                    repeat(3) { index ->
                        val y = size.height * (0.25f + 0.25f * index)
                        val path = Path().apply {
                            moveTo(0f, y)
                            quadraticBezierTo(size.width * .125f, y - size.height * .15f, size.width * .25f, y)
                            quadraticBezierTo(size.width * .375f, y + size.height * .15f, size.width * .5f, y)
                            quadraticBezierTo(size.width * .625f, y - size.height * .15f, size.width * .75f, y)
                            quadraticBezierTo(size.width * .875f, y + size.height * .15f, size.width, y)
                        }
                        drawPath(path, p.accentInk, style = Stroke(stroke))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text("Моя волна", color = p.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(subtitle, color = p.muted, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (!starting) DesktopGlyphIcon(
                    if (active && playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                    p.accentInk, Modifier.size(24.dp),
                )
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(p.line))
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(accountName, color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DesktopIconButton(
                    glyph = DesktopGlyph.Settings, contentDescription = "Настроить волну", onClick = onSettings,
                    size = 48.dp, glyphSize = 22.dp, tint = p.accentInk, tooltip = null,
                    modifier = Modifier.testTag("yandexWaveSettingsButton"),
                )
                TextButton(onClick = onLogout, modifier = Modifier.heightIn(min = 48.dp).testTag("yandexLogout")) {
                    Text("Выйти", color = p.muted, fontSize = 13.sp)
                }
            }
        }
    }
}

/** One pinned mobile dock, using the same session and route as the existing chat mini-player. */
@Composable
internal fun CompactMusicHomeMiniPlayer(session: MusicSession, onExpand: () -> Unit) {
    if (session.title.isBlank()) return
    // Original NowPlayingBar yields the bottom viewport to the IME; playback is not stopped.
    if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val p = workspaceColors()
    val shape = RoundedCornerShape(workspaceGeometry().cardRadius)
    val duration = session.status.durationMs.takeIf { it > 0L } ?: session.currentTrack?.durationMs ?: 0L
    val fraction = if (duration > 0L) (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val playing = session.status.playing || session.status.starting
    val subtitle = if (session.error.isNotBlank()) "Ошибка воспроизведения" else session.artist.ifBlank { "BeyGram" }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
            .clip(shape).background(p.playerBar).testTag("musicHomeMiniPlayer"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 54.dp)
                    .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onExpand)
                    .testTag("musicHomeMiniExpand").padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCover(
                    session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl,
                    Modifier.size(42.dp), corner = 10.dp, symbolSize = 16.sp,
                )
                Column(Modifier.weight(1f)) {
                    Text(session.title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = if (session.error.isNotBlank()) MaterialTheme.colors.error else p.muted,
                        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (session.hasNext) DesktopIconButton(
                glyph = DesktopGlyph.Next, contentDescription = "Следующий трек", onClick = { session.next() },
                enabled = !session.busy, size = 48.dp, glyphSize = 20.dp, tooltip = null,
                modifier = Modifier.testTag("musicHomeMiniNext"),
            )
            DesktopIconButton(
                glyph = if (playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                contentDescription = if (playing) "Пауза" else "Воспроизвести",
                onClick = { session.toggle() }, enabled = !session.busy, size = 48.dp, glyphSize = 23.dp,
                tint = p.accentInk, tooltip = null, modifier = Modifier.testTag("musicHomeMiniPlayPause"),
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Close, contentDescription = "Закрыть", onClick = { session.stop() },
                size = 48.dp, glyphSize = 19.dp, tooltip = null, modifier = Modifier.testTag("musicHomeMiniClose"),
            )
        }
        Box(
            Modifier.fillMaxWidth().height(2.dp).background(p.line)
                .testTag("musicHomeProgress").semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                },
        ) {
            if (fraction > 0f) Box(Modifier.fillMaxWidth(fraction).height(2.dp).background(p.accent))
        }
    }
}
