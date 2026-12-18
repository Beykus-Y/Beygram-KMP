package com.beykus.beygram.kmp
import androidx.compose.runtime.Composable
import io.ktor.client.engine.HttpClientEngine
internal actual fun newMusicHttpEngine(): HttpClientEngine? = null
@Composable internal actual fun rememberMusicDeck(): MusicDeck? = null
@Composable internal actual fun rememberAudioPicker(onAudio: (String, MusicMedia.Local) -> Unit): (() -> Unit)? = null
