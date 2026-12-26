package com.beykus.beygram.kmp

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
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
    private var foreground = true
    private var generation = 0L
    private var firstStart = false
    private var preparedFor = 0L
    private var outputVolume = 1f
    private var endedNaturally = false
    private var focusHeld = false
    fun visibility(visible:Boolean) { foreground=visible; if(!visible) { generation++; pause() } }
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    // A transient duck must not stop music playback; only real focus loss pauses.
    private val focus = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
    }
    private val focusRequest: AudioFocusRequest? = if (Build.VERSION.SDK_INT >= 26) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focus)
            .setWillPauseWhenDucked(false)
            .build()
    } else null
    override val supportsCatalogStreams = true
    override val supportsSeek = true
    override val supportsVolume = true
    override suspend fun load(media: MusicMedia) {
        clear()
        preparedFor=generation; firstStart=true
        var generated: File? = null
        val player = MediaPlayer()
        mp = player
        try {
            player.setVolume(outputVolume, outputVolume)
            player.setAudioAttributes(attrs)
            when(media) {
                MusicMedia.Demo -> {
                    withContext(Dispatchers.IO) {
                        generated = File.createTempFile("afterglow-", ".wav", app.cacheDir)
                        generated!!.writeBytes(afterglowWav())
                    }
                    player.setDataSource(generated!!.absolutePath)
                }
                is MusicMedia.Local -> player.setDataSource(app, Uri.parse(media.ref))
                is MusicMedia.Stream -> {
                    val url = media.url
                    require(url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
                        "Unsupported audio stream"
                    }
                    player.setDataSource(
                        app,
                        Uri.parse(url),
                        // Let MediaPlayer follow HTTPS CDN redirects (SoundCloud/Yandex signed URLs);
                        // cleartext streams keep cross-domain redirects disabled. (needs device runtime check)
                        mapOf(
                            "android-allow-cross-domain-redirect" to
                                if (url.startsWith("https://", ignoreCase = true)) "1" else "0",
                        ) + media.headers,
                    )
                }
            }
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation {
                    player.setOnPreparedListener(null)
                    player.setOnErrorListener(null)
                    player.release()
                    if (mp === player) { mp = null; ready = false }
                }
                player.setOnPreparedListener { if(continuation.isActive) continuation.resume(Unit) }
                player.setOnErrorListener { _,_,_ ->
                    failed = true
                    if(continuation.isActive) continuation.resumeWithException(IllegalStateException("Cannot decode this audio"))
                    true
                }
                player.prepareAsync()
            }
            player.setOnCompletionListener {
                endedNaturally = true
                abandonFocus()
            }
            ready = true
            endedNaturally = false
        } catch(t: Throwable) { if(mp===player) clear(); throw t }
        finally { generated?.delete() }
    }
    private fun requestFocus(): Boolean {
        val granted = if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
            audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (granted) focusHeld = true
        return granted
    }
    private fun abandonFocus() {
        if (!focusHeld && Build.VERSION.SDK_INT < 26) return
        focusHeld = false
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audio.abandonAudioFocusRequest(focusRequest)
        else @Suppress("DEPRECATION") audio.abandonAudioFocus(focus)
    }
    override fun resume() {
        val p = checkNotNull(mp); check(ready && !failed && foreground && (!firstStart || preparedFor==generation))
        check(requestFocus())
        endedNaturally = false
        p.start(); firstStart=false
    }
    override fun pause() { if(ready && !failed) mp?.let { if(it.isPlaying) it.pause() }; abandonFocus() }
    override suspend fun seekTo(positionMs: Long): Boolean {
        if (!ready || failed) return false
        val player = mp ?: return false
        return try {
            val target = positionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            suspendCancellableCoroutine { continuation ->
                var completed = false
                player.setOnSeekCompleteListener {
                    if (!completed) { completed = true; if (continuation.isActive) continuation.resume(true) }
                }
                continuation.invokeOnCancellation { player.setOnSeekCompleteListener(null) }
                try {
                    player.seekTo(target)
                } catch (_: Exception) {
                    if (!completed) { completed = true; if (continuation.isActive) continuation.resume(false) }
                }
            }
        } catch (_: Exception) {
            false
        }
    }
    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        outputVolume = clamped
        mp?.setVolume(clamped, clamped)
    }
    override fun snapshot(): DeckState {
        if(failed) error("Audio output unavailable")
        val p = mp ?: return DeckState(0,0,false)
        return if(!ready) DeckState(0,0,false) else DeckState(
            p.currentPosition.toLong(), p.duration.toLong().coerceAtLeast(0), p.isPlaying,
            endedNaturally = endedNaturally && !p.isPlaying,
        )
    }
    override fun clear() {
        ready=false; failed=false; endedNaturally=false
        mp?.setOnSeekCompleteListener(null)
        mp?.release(); mp=null
        abandonFocus()
    }
}
@Composable internal actual fun rememberMusicDeck(): MusicDeck? {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val deck = remember(app) { AndroidMusicDeck(app) }
    DisposableEffect(context,deck) {
        var owner: Context? = context
        while(owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        val listener = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(a:Activity) { if(a===owner) deck.visibility(false) }
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) { if(a===owner) deck.visibility(true) }
            override fun onActivityResumed(a:Activity) {}
            override fun onActivityPaused(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {}
        }
        app.registerActivityLifecycleCallbacks(listener)
        onDispose { app.unregisterActivityLifecycleCallbacks(listener) }
    }
    return deck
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
