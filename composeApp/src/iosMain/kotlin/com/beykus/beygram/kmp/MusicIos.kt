@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import io.ktor.client.engine.HttpClientEngine

// The iOS dependency set does not currently contain ktor-client-darwin. Do not silently use a
// different catalogue or disclose playback URLs to another service.
internal actual fun newMusicHttpEngine(): HttpClientEngine? = null

internal class AppleMusicDeck(private val output: AppleAudioOutput) : MusicDeck {
    override val supportsCatalogStreams = true
    override suspend fun load(media: MusicMedia) {
        clear()
        check(when (media) {
            MusicMedia.Demo -> output.prepareBytes(afterglowWav().appleAudioData(), voice = false)
            is MusicMedia.Local -> output.preparePicked(media.ref)
            is MusicMedia.Stream -> output.prepareHttps(media.url)
        }) { "Cannot prepare Apple audio" }
    }
    override fun resume() { check(output.startAudio()) { "Apple audio session unavailable" } }
    override fun pause() = output.pauseAudio()
    override fun snapshot(): DeckState {
        check(!output.hasFailed()) { "Apple audio playback failed" }
        return DeckState(
            output.positionMs(), output.durationMs(), output.isPlaying(), output.isWaiting(),
            endedNaturally = output.endedNaturally(),
        )
    }
    override fun clear() = output.closeAudio()
}

@Composable internal actual fun rememberMusicDeck(): MusicDeck? {
    val host = appleAudioHost ?: return null
    return remember(host) { AppleMusicDeck(host.makeOutput()) }
}

@Composable internal actual fun rememberAudioPicker(onAudio: (String, MusicMedia.Local) -> Unit): (() -> Unit)? {
    val host = appleAudioHost ?: return null
    val current by rememberUpdatedState(onAudio)
    val live = remember { mutableStateOf(true) }
    DisposableEffect(host) { live.value = true; onDispose { live.value = false } }
    return { host.chooseAudio(object : AppleMusicSelection {
        override fun selected(name: String, token: String) {
            if (live.value) current(name, MusicMedia.Local(token))
        }
    }) }
}
