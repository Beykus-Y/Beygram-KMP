package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.File
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

internal actual fun newMusicHttpEngine(): HttpClientEngine? = CIO.create()
internal class JvmStartGate(private val timeoutNs:Long = 4_000_000_000L, private val now:()->Long = System::nanoTime) {
    private var requested: Long? = null
    fun start() { requested=now() }
    fun reset() { requested=null }
    fun waiting(running:Boolean,ended:Boolean):Boolean {
        if(running||ended) reset()
        val at=requested ?: return false
        check(now()-at<timeoutNs) { "Mixer did not start" }
        return true
    }
}
internal class JvmMusicDeck : MusicDeck {
    private var clip: Clip? = null
    private val startup=JvmStartGate()
    override val supportsCatalogStreams = false
    override suspend fun load(media: MusicMedia) {
        require(media !is MusicMedia.Stream) { "HLS decoding isn't available on this desktop backend" }
        clear()
        // Hold ownership within the caller's scope, even if it is cancelled during native decoding.
        var pending: Clip? = null
        try {
            withContext(Dispatchers.IO) {
                val audio = when(media) {
                    MusicMedia.Demo -> AudioSystem.getAudioInputStream(ByteArrayInputStream(afterglowWav()))
                    is MusicMedia.Local -> AudioSystem.getAudioInputStream(File(media.ref))
                    else -> error("Unsupported input")
                }
                audio.use { input ->
                    // Java Sound Clip preloads its samples: refuse unbounded or large files rather
                    // than exhausting the heap. The picker advertises the supported WAV range.
                    require(input.frameLength > 0 && input.format.frameSize > 0 &&
                        input.frameLength <= 16L * 1024 * 1024 / input.format.frameSize)
                    pending = AudioSystem.getClip()
                    pending!!.open(input)
                }
            }
            clip = pending
            pending = null
        } finally { pending?.close() }
    }
    override fun resume() { clip?.let { if(it.framePosition >= it.frameLength) it.framePosition=0; startup.start(); it.start() } }
    override fun pause() { startup.reset();clip?.stop() }
    override fun snapshot() = clip?.let {
        val active=it.isRunning
        DeckState(it.microsecondPosition/1000,it.microsecondLength/1000,active,
            startup.waiting(active,it.framePosition>=it.frameLength))
    } ?: DeckState(0,0,false)
    override fun clear() { startup.reset();clip?.close(); clip = null }
}
@Composable internal actual fun rememberMusicDeck(): MusicDeck? = remember { WindowsVlcDeck.open() ?: JvmMusicDeck() }
@Composable internal actual fun rememberAudioPicker(onAudio: (String, MusicMedia.Local) -> Unit): (() -> Unit)? {
    return {
        val picker = JFileChooser().apply { fileFilter = FileNameExtensionFilter("PCM WAV (supported on all desktop backends)", "wav") }
        if(picker.showOpenDialog(null) == JFileChooser.APPROVE_OPTION)
            onAudio(picker.selectedFile.name, MusicMedia.Local(picker.selectedFile.absolutePath))
    }
}
