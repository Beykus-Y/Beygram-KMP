package com.beykus.beygram.kmp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.*
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal actual fun newMusicHttpEngine(): HttpClientEngine? = CIO.create()
internal class AndroidMusicDeck(private val app: Context) : MusicDeck {
    private var mp: MediaPlayer? = null
    private var ready = false
    private var failed = false
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focus = AudioManager.OnAudioFocusChangeListener { change -> if(change < 0) pause() }
    override val supportsCatalogStreams = true
    override suspend fun load(media: MusicMedia) {
        clear()
        var generated: File? = null
        val player = MediaPlayer()
        mp = player
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            when(media) {
                MusicMedia.Demo -> {
                    withContext(Dispatchers.IO) {
                        generated = File.createTempFile("afterglow-", ".wav", app.cacheDir)
                        generated!!.writeBytes(afterglowWav())
                    }
                    player.setDataSource(generated!!.absolutePath)
                }
                is MusicMedia.Local -> player.setDataSource(app, Uri.parse(media.ref))
                is MusicMedia.Stream -> player.setDataSource(media.url)
            }
            suspendCancellableCoroutine { continuation ->
                player.setOnPreparedListener { if(continuation.isActive) continuation.resume(Unit) }
                player.setOnErrorListener { _,_,_ ->
                    failed = true
                    if(continuation.isActive) continuation.resumeWithException(IllegalStateException("Cannot decode this audio"))
                    true
                }
                player.prepareAsync()
            }
            ready = true
        } catch(t: Throwable) { if(mp===player) clear(); throw t }
        finally { generated?.delete() }
    }
    @Suppress("DEPRECATION")
    override fun resume() {
        val p = checkNotNull(mp); check(ready && !failed)
        check(audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        p.start()
    }
    override fun pause() { if(ready && !failed) mp?.let { if(it.isPlaying) it.pause() } }
    override fun snapshot(): DeckState {
        if(failed) error("Audio output unavailable")
        val p = mp ?: return DeckState(0,0,false)
        return if(!ready) DeckState(0,0,false) else DeckState(p.currentPosition.toLong(),p.duration.toLong().coerceAtLeast(0),p.isPlaying)
    }
    @Suppress("DEPRECATION")
    override fun clear() { ready=false; failed=false; mp?.release(); mp=null; audio.abandonAudioFocus(focus) }
}
@Composable internal actual fun rememberMusicDeck(): MusicDeck? {
    val app = LocalContext.current.applicationContext
    return remember(app) { AndroidMusicDeck(app) }
}
@Composable internal actual fun rememberAudioPicker(onAudio: (String, MusicMedia.Local) -> Unit): (() -> Unit)? {
    val app = LocalContext.current.applicationContext
    val callback by rememberUpdatedState(onAudio)
    val launch = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) {
            val title = runCatching { app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)
                ?.use { if(it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "Local audio"
            callback(title, MusicMedia.Local(uri.toString()))
        }
    }
    return { launch.launch(arrayOf("audio/*")) }
}
