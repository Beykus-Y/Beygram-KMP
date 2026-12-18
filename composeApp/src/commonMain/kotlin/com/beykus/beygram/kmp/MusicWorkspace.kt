package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.*

internal class MusicSession(private val deck: MusicDeck?, private val scope: CoroutineScope,
    private val beforePlayback: () -> Unit = {}) {
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var status by mutableStateOf(DeckState(0,0,false))
    var busy by mutableStateOf(false)
    var advancing by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    val available get() = deck != null
    val streamSupported get() = deck?.supportsCatalogStreams == true
    private var preparation: Job? = null
    private var generation = 0L

    fun play(label: String, subtitle: String, media: MusicMedia) {
        val output = deck ?: return
        if (busy) return
        val active = ++generation
        busy = true; advancing=false; error = ""; title = label; artist = subtitle; status = DeckState(0,0,false)
        preparation = scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try {
                withTimeout(25_000) { output.load(media) }
                beforePlayback(); output.resume(); status = output.snapshot(); advancing=status.playing || status.starting
            } catch (e: TimeoutCancellationException) {
                output.clear(); error = "Audio preparation timed out. Try again."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { output.clear(); error = "Could not play this audio. Check the output device or choose a supported file." }
            finally {
                // If Stop cancelled a pending native load, retire its output before admitting a new load.
                if(generation != active) output.clear()
                busy = false
            }
        }
    }
    fun tick() {
        if(busy || title.isBlank() || error.isNotEmpty()) return
        try { status = deck?.snapshot() ?: return; advancing=status.playing || status.starting }
        catch (_: Exception) { advancing=false; deck?.clear(); status = DeckState(0,0,false); error = "Audio output stopped." }
    }
    fun toggle() {
        if (busy || error.isNotEmpty()) return
        try {
            val output=deck ?: return
            if(output.snapshot().playing) output.pause() else { beforePlayback(); output.resume() }
            tick()
        } catch (_: Exception) { advancing=false; error = "Audio output is unavailable."; deck?.clear(); status=DeckState(0,0,false) }
    }
    fun pauseForVoice() {
        if (busy) { stop(); return }
        if (title.isNotBlank() && error.isBlank()) {
            try { deck?.pause(); tick() }
            catch (_: Exception) { advancing=false; error="Audio output is unavailable." }
        }
    }
    fun stop() {
        ++generation
        val running = preparation
        advancing=false; title=""; artist=""; status=DeckState(0,0,false); error=""
        if(running!=null && !running.isCompleted) {
            busy = true
            running.cancel() // its finally runs on the owning dispatcher and opens the gate
        } else { deck?.clear(); busy=false }
    }
}
private fun clock(ms: Long): String { val sec=ms.coerceAtLeast(0)/1000; return (sec/60).toString()+":"+(sec%60).toString().padStart(2,'0') }

@Composable internal fun MusicFrame(
    sessionKey: Any?,
    openAppearance: (() -> Unit)? = null,
    openSettings: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c=androidx.compose.material3.MaterialTheme.colorScheme
    val base=if(c.background.luminance() < 0.5f) darkColors() else lightColors()
    MaterialTheme(colors=base.copy(primary=c.primary, onPrimary=c.onPrimary, secondary=c.primary,
        background=c.background, onBackground=c.onBackground,surface=c.surface,onSurface=c.onSurface)) {
        Surface(color=c.background, contentColor=c.onBackground) { MusicFrameContent(sessionKey,openAppearance,openSettings,content) }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun MusicFrameContent(
    sessionKey: Any?,
    openAppearance: (() -> Unit)?,
    openSettings: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val p=workspaceColors()
    val deck=rememberMusicDeck()
    val scope=rememberCoroutineScope()
    val arbiter=remember { ChatAudioArbiter() }
    val s=remember(deck,scope,arbiter) { MusicSession(deck,scope,arbiter::beforeMusic) }
    var music by remember(sessionKey) { mutableStateOf(false) }
    DisposableEffect(s,sessionKey) { onDispose { s.stop() } }
    LaunchedEffect(s,s.advancing) { while(isActive && s.advancing) { delay(180); s.tick() } }
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    fun showMusic(open:Boolean) { focus.clearFocus(force=true); music=open }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().workspaceChrome(WorkspaceChrome.Header).padding(horizontal=12.dp),
            verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment=androidx.compose.ui.Alignment.CenterStart) {
                TextButton(onClick={ showMusic(!music) }) { Text(if(music) "Back to BeyGram" else "Music", color=p.accentInk) }
            }
            if (openSettings != null || openAppearance != null) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    if (openSettings != null) TextButton(onClick = openSettings) { Text("Settings", color = p.accentInk) }
                    if (openAppearance != null) TextButton(onClick = openAppearance) { Text("Appearance", color = p.accentInk) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            // Keep chat and its unsent draft composed while the screen is not placed or interactive.
            Box(Modifier.fillMaxSize().layout { measurable,constraints ->
                val child=measurable.measure(constraints)
                layout(child.width,child.height) { if(!music) child.place(0,0) }
            }) { CompositionLocalProvider(LocalChatPlaybackActive provides !music,
                LocalPauseMusicForVoice provides s::pauseForVoice, LocalChatAudioArbiter provides arbiter, content = content) }
            if(music) MusicLibrary(s)
        }
        if(s.title.isNotBlank()) {
            val rail=Modifier.fillMaxWidth().padding(horizontal=8.dp, vertical=4.dp)
                .workspaceChrome(WorkspaceChrome.Player).padding(8.dp)
            FlowRow(rail, horizontalArrangement=Arrangement.End,
                itemVerticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick={ showMusic(true) },modifier=Modifier.weight(1f).widthIn(min=132.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Surface(shape=RoundedCornerShape(10.dp),color=MaterialTheme.colors.primary.copy(alpha=0.12f)) {
                            Box(Modifier.size(36.dp),contentAlignment=androidx.compose.ui.Alignment.Center) { Text("♪",color=MaterialTheme.colors.primary) }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(s.title,color=MaterialTheme.colors.onSurface,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(if(s.error.isNotBlank()) "Playback unavailable" else s.artist,color=p.text,
                                style=MaterialTheme.typography.caption,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(clock(s.status.positionMs)+" / "+clock(s.status.durationMs),color=p.text,
                                modifier=Modifier.testTag("musicClock"),style=MaterialTheme.typography.caption,maxLines=1)
                        }
                    }
                }
                if(s.error.isBlank()) TextButton(onClick=s::toggle,enabled=!s.busy&&!s.status.starting) { Text(if(s.busy||s.status.starting) "Loading…" else if(s.status.playing) "Pause" else "Resume", color=if(!s.busy&&!s.status.starting) p.accentInk else p.text) }
                TextButton(onClick=s::stop) { Text("Close", color=p.accentInk) }
            }
        }
    }
}
@Composable private fun MusicLibrary(s: MusicSession) {
    val p = workspaceColors()
    val picker = rememberAudioPicker { name, source -> s.play(name, "Your library", source) }
    val dark = MaterialTheme.colors.background.luminance() < 0.5f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 340.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                elevation = if (dark) 0.dp else 4.dp,
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xff231d38), Color(0xff3d3068), Color(0xff52467c)),
                            ),
                        )
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "BEYGRAM ORIGINAL",
                            color = Color(0xffd2c4ff),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                        )
                        Text(
                            "Afterglow",
                            color = Color.White,
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Text(
                            "A twelve-second original chime. No account or connection needed.",
                            color = Color.White.copy(alpha = 0.86f),
                            style = MaterialTheme.typography.body2,
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = s.available && !s.busy,
                                onClick = { s.play("Afterglow", "BeyGram Originals", MusicMedia.Demo) },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    backgroundColor = Color(0xff8e7bff),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Play Afterglow", fontWeight = FontWeight.SemiBold)
                            }
                            if (picker != null) {
                                OutlinedButton(
                                    enabled = !s.busy,
                                    onClick = picker,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        backgroundColor = Color.White.copy(alpha = 0.12f),
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Text("Open local audio", fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                    if (wide) {
                        MusicVinylCollage()
                    }
                }
            }
            if (!s.available) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colors.surface,
                    modifier = Modifier.fillMaxWidth().border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(16.dp)),
                ) {
                    Text(
                        "Audio playback is not available on this platform yet.",
                        modifier = Modifier.padding(14.dp),
                        color = p.text,
                    )
                }
            }
            if (s.error.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colors.error.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(s.error, color = MaterialTheme.colors.error, modifier = Modifier.padding(14.dp))
                }
            }
            MusicCatalogPanel(s)
        }
    }
}

@Composable
private fun MusicVinylCollage() {
    Box(Modifier.size(width = 104.dp, height = 104.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(82.dp)
                .offset(x = 12.dp, y = (-6).dp)
                .clip(CircleShape)
                .background(Color(0xff191529))
                .border(1.5.dp, Color.White.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0xff6b59b5)))
        }
        Box(
            Modifier
                .size(72.dp)
                .offset(x = (-8).dp, y = 6.dp)
                .rotate(-8f)
                .shadow(6.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xff4a3b86))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("♫", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }
}
