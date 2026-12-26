@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import platform.UIKit.UIViewController
import platform.Foundation.NSData
import kotlin.math.PI
import kotlin.math.sin

/**
 * Disposable offline workspace for XCUI only. Not a TdGateway, never reads or
 * creates an account directory, never starts TDLib, never performs auth/sends.
 * Included only in the explicitly opted-in Debug simulator framework.
 */
private class SimulatorWorkspaceTelegram : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override suspend fun start() = "offline-simulator-fixture"
    override suspend fun configure(apiId: Int, apiHash: String): Unit = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String): Unit = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(9001, "Offline workspace fixture"))
    override suspend fun selfProfile() = SelfProfile("Offline fixture")
    override suspend fun open(chat: Long) { require(chat == 9001L) }
    override suspend fun history(chat: Long): List<TextRow> {
        require(chat == 9001L)
        return listOf(TextRow(1, "Offline fixture message", false))
    }
    override suspend fun leave(chat: Long) { require(chat == 9001L) }
    override suspend fun send(chat: Long, text: String): Unit = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
}

// A longer, generated test signal leaves time for real Springboard transitions on slow
// hosted simulators. Substitute only the repository demo's exact PCM bytes, and only
// in the explicitly opted-in background test. The native audio output is NOT mocked.
private fun backgroundTestTone(): ByteArray {
    val rate = 16_000
    val samples = rate * 60
    val wav = ByteArray(44 + samples * 2)
    fun ascii(offset: Int, value: String) {
        value.forEachIndexed { index, char -> wav[offset + index] = char.code.toByte() }
    }
    fun le(offset: Int, value: Int, length: Int) {
        repeat(length) { wav[offset + it] = (value ushr (8 * it)).toByte() }
    }
    ascii(0, "RIFF"); le(4, wav.size - 8, 4)
    ascii(8, "WAVE"); ascii(12, "fmt "); le(16, 16, 4)
    le(20, 1, 2); le(22, 1, 2); le(24, rate, 4); le(28, rate * 2, 4)
    le(32, 2, 2); le(34, 16, 2)
    ascii(36, "data"); le(40, samples * 2, 4)
    for (i in 0 until samples) {
        val fade = minOf(i, samples - 1 - i, 800) / 800.0
        le(44 + 2 * i, (240 * fade * sin(2 * PI * 440 * i / rate)).toInt(), 2)
    }
    return wav
}

private class BackgroundToneHost(private val native: AppleAudioHost) : AppleAudioHost by native {
    private val demoBytes by lazy { afterglowWav().appleAudioData() }
    private val toneBytes by lazy { backgroundTestTone().appleAudioData() }
    override fun makeOutput(): AppleAudioOutput {
        val output = native.makeOutput()
        return object : AppleAudioOutput by output {
            override fun prepareBytes(data: NSData, voice: Boolean): Boolean =
                output.prepareBytes(if (!voice && data == demoBytes) toneBytes else data, voice)
        }
    }
}

fun createBeyGramSimulatorWorkspaceFixture(backgroundTone: Boolean): Telegram {
    if (backgroundTone) installAppleAudio(BackgroundToneHost(checkNotNull(appleAudioHost)))
    return SimulatorWorkspaceTelegram()
}

fun BeyGramSimulatorFixtureViewController(gateway: Telegram): UIViewController {
    require(gateway is SimulatorWorkspaceTelegram)
    // The full production workspace and AppleAudioHost are exercised. No
    // account preferences, notification presenter or real database is attached.
    return ComposeUIViewController { App(gateway, enableNotifications = false) }
}
