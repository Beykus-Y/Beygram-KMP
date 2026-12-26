package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.beykus.beygram.kmp.ui.UiMediaRef

/** State belongs to the actual inline player, not a synthetic playback clock. */
data class ActiveVideoNote(val ref: UiMediaRef, val playing: Boolean, val positionMs: Long, val durationMs: Long)

/** One active inline video note per chat workspace. All callbacks run on its composition dispatcher. */
class VideoNotePlaybackCoordinator(
    private val acquireAudio: () -> Unit,
    private val releaseAudio: () -> Unit,
) {
    var active by mutableStateOf<ActiveVideoNote?>(null)
        private set
    private var owner: Any? = null
    private var toggleCallback: (() -> Unit)? = null
    private var stopCallback: (() -> Unit)? = null
    private var pendingOwner: Any? = null
    private var cancelPendingCallback: (() -> Unit)? = null

    /** Claim the latest playback intent before starting a potentially slow media download. */
    fun request(owner: Any, ref: UiMediaRef, cancel: () -> Unit): Boolean {
        if (!ref.allowed || ref.message == null) return false
        if (pendingOwner !== owner) cancelPending()
        pendingOwner = owner
        cancelPendingCallback = cancel
        return true
    }

    fun cancelPending(owner: Any? = null) {
        if (owner != null && pendingOwner !== owner) return
        val cancel = cancelPendingCallback
        pendingOwner = null
        cancelPendingCallback = null
        cancel?.invoke()
    }

    /** A late completion from a superseded request may not acquire audio or replace the active note. */
    fun start(owner: Any, ref: UiMediaRef, durationMs: Long, toggle: () -> Unit, stop: () -> Unit): Boolean {
        if (!ref.allowed || ref.message == null || pendingOwner !== owner) return false
        pendingOwner = null
        cancelPendingCallback = null
        if (this.owner !== owner) {
            close(releaseFocus = false)
            acquireAudio()
        }
        this.owner = owner
        toggleCallback = toggle
        stopCallback = stop
        active = ActiveVideoNote(ref, true, 0, durationMs.coerceAtLeast(0))
        return true
    }

    fun update(owner: Any, playing: Boolean, positionMs: Long, durationMs: Long) {
        if (this.owner !== owner) return
        val duration = durationMs.coerceAtLeast(0)
        val current = active ?: return
        active = current.copy(playing = playing, durationMs = duration,
            positionMs = positionMs.coerceIn(0, duration))
    }

    fun setPlaying(owner: Any, playing: Boolean) {
        if (this.owner !== owner || active?.playing == playing) return
        if (playing) acquireAudio()
        active = active?.copy(playing = playing)
        if (!playing) releaseAudio()
    }

    fun toggle() {
        owner?.let { toggle(it) }
    }

    /** A manual toggle on the active note supersedes any queued download-to-play intent. */
    fun toggle(owner: Any) {
        if (this.owner !== owner) return
        val toggle = toggleCallback ?: return
        cancelPending()
        toggle()
    }

    fun detach(owner: Any) {
        cancelPending(owner)
        if (this.owner === owner) close()
    }

    fun close(releaseFocus: Boolean = true) {
        cancelPending()
        val stop = stopCallback
        val acquired = active?.playing == true
        owner = null
        toggleCallback = null
        stopCallback = null
        active = null
        stop?.invoke()
        if (acquired && releaseFocus) releaseAudio()
    }
}

val LocalVideoNotePlaybackCoordinator = staticCompositionLocalOf<VideoNotePlaybackCoordinator?> { null }
