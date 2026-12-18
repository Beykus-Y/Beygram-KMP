package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.music.*
import kotlinx.coroutines.*

private fun Lookup<*>.description() = when(this) {
    Lookup.Missing -> "Nothing found."
    Lookup.Unauthorized -> "This request needs permission or a valid access token."
    is Lookup.Retry -> "Service temporarily unavailable. Try later."
    is Lookup.Invalid -> "The service returned an unsupported response."
    is Lookup.Found -> ""
}

@Composable internal fun MusicCatalogPanel(session: MusicSession) {
    var provider by remember { mutableStateOf<Provider?>(null) }
    Text("Catalogs",style=MaterialTheme.typography.h6)
    Text("Browse with your own provider access. Nothing is sent until you tap Search.", style=MaterialTheme.typography.body2)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick={ provider=if(provider==Provider.YANDEX) null else Provider.YANDEX }) { Text("Yandex Music") }
        OutlinedButton(onClick={ provider=if(provider==Provider.SOUNDCLOUD) null else Provider.SOUNDCLOUD }) { Text("SoundCloud") }
    }
    val chosen=provider ?: return
    // The scope, token, client and results are discarded when changing service or leaving Music.
    key(chosen) { CatalogAccount(chosen,session) }
}
@Composable private fun CatalogAccount(provider: Provider, session: MusicSession) {
    val transport = remember { newMusicHttpEngine()?.let(::MusicTransport) }
    DisposableEffect(transport) { onDispose { transport?.close() } }
    if(transport == null) { Text("Catalog access is not available on this platform yet."); return }
    val scope = rememberCoroutineScope()
    var credential by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Track>()) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf("") }
    var lyricsFor by remember { mutableStateOf<Track?>(null) }
    fun request(job:suspend ()->Unit) {
        if(busy)return
        busy=true; note=""
        scope.launch {
            try { withTimeout(18_000) { job() } }
            catch (_: TimeoutCancellationException) { note="Request timed out. Try again." }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { note="Could not complete the request." }
            finally { busy=false }
        }
    }
    val api: MusicCatalog = if(provider==Provider.YANDEX) YandexMusic(transport){ credential } else SoundCloud(transport){ credential }
    OutlinedTextField(credential,{credential=it; results=emptyList(); lyricsFor=null; lines="";note=""},enabled=!busy,
        label={Text("Provider access token (this screen only)")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
    OutlinedTextField(query,{query=it},enabled=!busy,label={Text("Artist or track")},singleLine=true,modifier=Modifier.fillMaxWidth())
    Button(enabled=!busy && query.isNotBlank() && credential.isNotBlank(), onClick={
        request {
            val res=api.search(query)
            results=(res as? Lookup.Found)?.value.orEmpty().take(30)
            lines=""; lyricsFor=null;note=if(res is Lookup.Found && results.isEmpty()) "No tracks found." else res.description()
        }
    }) { Text(if(busy) "Working…" else "Search") }
    if(provider==Provider.YANDEX) Text("Yandex catalog search is available; Yandex playback is not connected yet.",style=MaterialTheme.typography.caption)
    if(provider==Provider.SOUNDCLOUD && !session.streamSupported) Text("Stream playback is not supported by this device backend. Local PCM WAV files are supported on desktop.",style=MaterialTheme.typography.caption)
    for(track in results) key(track.id) {
        Column(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
            Text(track.title,style=MaterialTheme.typography.subtitle1)
            Text(track.artist,style=MaterialTheme.typography.caption)
            Row {
                if(provider==Provider.SOUNDCLOUD && session.streamSupported) TextButton(enabled=!busy&&!session.busy,onClick={request {
                    val item=SoundCloud(transport){ credential }.resolve(track.id)
                    if(item is Lookup.Found) session.play(track.title,track.artist + if(item.value.previewOnly) " · preview" else "",
                        MusicMedia.Stream(item.value.url,item.value.isHls))
                    else note=item.description()
                }}) { Text("Play") }
                TextButton(enabled=!busy,onClick={ lyricsFor=track;lines="" }) { Text("Lyrics") }
            }
        }
    }
    lyricsFor?.let { track ->
        Text("Send the title and artist of “"+track.title+"” to LRCLIB for this lookup?")
        TextButton(enabled=!busy,onClick={ request {
            val identity=LyricsIdentity(track.title,track.artist,null,track.durationMs?:0,false,false,true,true)
            val res=LrcLib(transport) { true }.lookup(identity)
            lines=if(res is Lookup.Found) res.value.plain?.takeIf { it.isNotBlank() }
                ?: res.value.timedLines().joinToString("\n") { it.text }.ifBlank { if(res.value.instrumental) "Instrumental" else "No lyrics available." }
                else ""
            note=res.description()
        } }) { Text("Look up on LRCLIB") }
        TextButton(enabled=!busy,onClick={lyricsFor=null;lines=""}) { Text("Dismiss") }
        if(lines.isNotBlank()) Text(lines)
    }
    if(note.isNotEmpty()) Text(note,style=MaterialTheme.typography.body2)
}
