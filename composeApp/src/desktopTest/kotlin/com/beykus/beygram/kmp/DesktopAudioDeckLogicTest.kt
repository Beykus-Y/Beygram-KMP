package com.beykus.beygram.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopAudioDeckLogicTest {
    @Test fun streamArgsCapReconnectRetriesAndRetryTransientHttpCodes() {
        val args = buildDesktopFfmpegArgs(
            DesktopFfmpegInput(
                ffmpegPath = "ffmpeg.exe",
                input = "https://cdn.example/track.mp3",
                isStream = true,
                headers = mapOf("Referer" to "https://soundcloud.com/", "User-Agent" to "BeyGram/1.0"),
                startPositionMs = 12_500L,
            ),
        )
        fun valueOf(flag: String): String = args[args.indexOf(flag) + 1]
        assertEquals("1", valueOf("-reconnect"))
        assertEquals("1", valueOf("-reconnect_streamed"))
        assertEquals("1", valueOf("-reconnect_on_network_error"))
        assertEquals("5", valueOf("-reconnect_max_retries"))
        assertEquals("408,429,500,502,503,504", valueOf("-reconnect_on_http_error"))
        assertEquals("2", valueOf("-reconnect_delay_max"))
        assertEquals("15000000", valueOf("-rw_timeout"))
        assertEquals("BeyGram/1.0", valueOf("-user_agent"))
        assertTrue(valueOf("-headers").contains("Referer: https://soundcloud.com/"))
        assertEquals("00:00:12.500", valueOf("-ss"))
        assertEquals("pipe:1", args.last())
    }

    @Test fun localArgsDoNotContainReconnectFlags() {
        val args = buildDesktopFfmpegArgs(
            DesktopFfmpegInput(ffmpegPath = "ffmpeg.exe", input = "C:/tmp/afterglow.wav", isStream = false),
        )
        assertFalse("-reconnect" in args)
        assertFalse("-headers" in args)
        assertFalse("-ss" in args)
        assertEquals("pipe:1", args.last())
    }

    @Test fun stallWatchdogTripsOnlyAfterTimeoutWithoutNewPcm() {
        val watchdog = PcmStallWatchdog(timeoutNs = 10_000_000_000L)
        assertFalse(watchdog.isStalled(20_000_000_000L), "disarmed watchdog never stalls")
        watchdog.arm(0L)
        assertFalse(watchdog.isStalled(5_000_000_000L))
        watchdog.onPcm(6_000_000_000L)
        assertFalse(watchdog.isStalled(15_000_000_000L))
        assertTrue(watchdog.isStalled(16_000_000_000L))
        watchdog.reset()
        assertFalse(watchdog.isStalled(99_000_000_000L))
    }

    @Test fun stderrSanitizerRemovesSignedUrlsPathsAndControlChars() {
        val raw = "https://strm.example/audio.mp3?sig=SECRET123 C:\\Users\\Alice\\music\\track.mp3\nDuration: 00:03:00.00"
        val safe = sanitizeStderrTail(raw)
        assertFalse("SECRET123" in safe)
        assertFalse("Alice" in safe)
        assertFalse("strm.example" in safe)
        assertTrue("Duration: 00:03:00.00" in safe)
        assertFalse(safe.contains('\n'))
    }
}
