package com.beykus.beygram.kmp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable internal actual fun rememberChatVoicePlayer(): ChatVoicePlayer? {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val player = remember(context) { AndroidChatVoice(context) }
    DisposableEffect(owner, player) {
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { player.backgrounded() }
            override fun onStart(owner: LifecycleOwner) { player.foregrounded() }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); player.clear() }
    }
    return player
}

private class AndroidChatVoice(context: Context) : ChatVoicePlayer {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var current: MediaPlayer? = null
    private var canStart = false
    private var ended = false
    private var onLoss: (() -> Unit)? = null
    private var visibilityGeneration = 0L
    private var predictedStart: kotlin.time.TimeMark? = null
    private var speed = 1f
    override val supportsSpeed: Boolean = true
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK (negative in the legacy API) must never pause a voice note.
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
    }
    private val request = if (Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attrs).setOnAudioFocusChangeListener(focusListener).setWillPauseWhenDucked(false).build() else null

    fun foregrounded() { canStart = true }
    fun backgrounded() {
        canStart = false
        visibilityGeneration++
        runCatching { onLoss?.invoke() }
        pause()
    }
    override fun onForegroundLost(callback: (() -> Unit)?) { onLoss = callback }

    override suspend fun load(bytes: ByteArray) {
        clear()
        require(bytes.size in 1..VOICE_LIMIT)
        val generation = visibilityGeneration
        suspendCancellableCoroutine { result ->
            val media = MediaPlayer().also { current = it }
            result.invokeOnCancellation {
                if (current === media) current = null
                runCatching { media.release() }
            }
            try {
                media.setAudioAttributes(attrs)
                media.setDataSource(object : MediaDataSource() {
                    override fun getSize(): Long = bytes.size.toLong()
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                        if (position < 0 || position >= bytes.size) return -1
                        val n = minOf(size, bytes.size - position.toInt())
                        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
                        return n
                    }
                    override fun close() = Unit
                })
                media.setOnPreparedListener {
                    if (current === it && result.isActive) {
                        if (canStart && generation == visibilityGeneration && it.duration in 1..(VOICE_MAX_SECONDS * 1000 + 100))
                            result.resume(Unit)
                        else result.resumeWithException(IllegalArgumentException("Invalid voice duration"))
                    }
                }
                media.setOnErrorListener { _, _, _ ->
                    if (result.isActive) result.resumeWithException(IllegalStateException("Invalid voice audio"))
                    else if (current === media) clear()
                    true
                }
                media.setOnCompletionListener { if (current === it) { ended = true; abandon() } }
                media.prepareAsync()
            } catch (e: Exception) {
                if (current === media) { current = null; clear() }
                if (result.isActive) result.resumeWithException(e)
            }
        }
    }

    override fun resume(): Boolean {
        val media = current ?: return false
        if (!canStart) return false
        val authorized = if (Build.VERSION.SDK_INT >= 26 && request != null) audio.requestAudioFocus(request)
            else @Suppress("DEPRECATION") audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        if (authorized != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        if (ended) { runCatching { media.seekTo(0) }; ended = false }
        media.start()
        if (speed != 1f) applySpeed(media, speed)
        predictedStart = kotlin.time.TimeSource.Monotonic.markNow()
        return true
    }
    override fun setSpeed(speed: Float): Boolean {
        val clamped = speed.coerceIn(0.5f, 2f)
        this.speed = clamped
        val media = current ?: return true
        return applySpeed(media, clamped)
    }
    private fun applySpeed(media: MediaPlayer, value: Float): Boolean = runCatching {
        media.playbackParams = media.playbackParams.setSpeed(value)
        true
    }.getOrDefault(false)
    override fun pause() {
        predictedStart = null
        runCatching { current?.pause() }
        abandon()
    }
    private fun abandon() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26 && request != null) audio.abandonAudioFocusRequest(request)
            else @Suppress("DEPRECATION") audio.abandonAudioFocus(focusListener)
        }
    }
    override fun snapshot(): VoiceSnapshot {
        val media = checkNotNull(current)
        if (media.isPlaying || ended) predictedStart = null
        return VoiceSnapshot(if (ended) media.duration.toLong() else media.currentPosition.toLong(),
            media.duration.toLong(), media.isPlaying,
            predictedStart?.elapsedNow()?.inWholeMilliseconds?.let { it < 1500 } ?: false)
    }
    override fun clear() {
        predictedStart = null
        ended = false
        val media = current
        current = null
        abandon()
        runCatching { media?.release() }
    }
}
