@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create

/** Small iOS-only boundary. AVFoundation lives in the native host; all operations are on main. */
interface AppleAudioOutput {
    fun prepareBytes(data: NSData, voice: Boolean): Boolean
    fun preparePicked(token: String): Boolean
    fun prepareHttps(url: String): Boolean
    fun startAudio(): Boolean
    fun pauseAudio()
    fun positionMs(): Long
    fun durationMs(): Long
    fun isPlaying(): Boolean
    fun isWaiting(): Boolean
    fun hasFailed(): Boolean
    /** True only after AVPlayerItemDidPlayToEndTime fired for the current item (not on focus/route pause). */
    fun endedNaturally(): Boolean
    fun closeAudio()
}

interface AppleMusicSelection { fun selected(name: String, token: String) }
interface AppleAudioHost {
    fun supportsVoice(): Boolean
    fun makeOutput(): AppleAudioOutput
    /** Read or verify an issued TDLib file within this specific session directory. Called off main. */
    fun checkedFile(root: String, path: String, maxBytes: Int, read: Boolean): NSData?
    fun chooseAudio(callback: AppleMusicSelection)
}

internal var appleAudioHost: AppleAudioHost? = null
    private set
fun installAppleAudio(host: AppleAudioHost) { appleAudioHost = host }

internal fun ByteArray.appleAudioData(): NSData {
    require(isNotEmpty())
    return usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
}
