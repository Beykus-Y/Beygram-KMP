package com.beykus.beygram.kmp.music

/**
 * Why the active platform player has not handed the current track over to BG Mix yet.
 * Used for both privacy-safe diagnostics (no track titles/paths/IDs logged) and
 * keeping the UI "BG" preparing indicator aligned with real handover eligibility.
 */
enum class BgMixHandoverBlockReason {
    Ready,
    Disabled,
    NativeUnavailable,
    NotMusicOrPrivate,
    FormatNotCandidate,
    Retiring,
    TrackRejected,
    AttemptsExhausted,
    NotPlaying,
    SpeedNotNormal,
    WindowTooShort,
    FileNotReady,
}

fun bgMixHandoverBlockReason(
    enabled: Boolean,
    nativeAvailable: Boolean,
    isMusic: Boolean,
    systemPrivate: Boolean,
    isCandidate: Boolean,
    isRetiring: Boolean,
    isRejected: Boolean,
    isAttemptsExhausted: Boolean,
    playing: Boolean,
    intentPlaying: Boolean,
    ended: Boolean,
    waitingForNetwork: Boolean,
    hasDeferredSeek: Boolean,
    speed: Float,
    remainingMs: Long?,
    minRemainingMs: Long,
    fileReady: Boolean,
): BgMixHandoverBlockReason = when {
    !enabled -> BgMixHandoverBlockReason.Disabled
    !nativeAvailable -> BgMixHandoverBlockReason.NativeUnavailable
    !isMusic || systemPrivate -> BgMixHandoverBlockReason.NotMusicOrPrivate
    !isCandidate -> BgMixHandoverBlockReason.FormatNotCandidate
    isRetiring -> BgMixHandoverBlockReason.Retiring
    isRejected -> BgMixHandoverBlockReason.TrackRejected
    isAttemptsExhausted -> BgMixHandoverBlockReason.AttemptsExhausted
    !playing || !intentPlaying || ended || waitingForNetwork || hasDeferredSeek -> BgMixHandoverBlockReason.NotPlaying
    speed != 1f -> BgMixHandoverBlockReason.SpeedNotNormal
    remainingMs != null && remainingMs < minRemainingMs -> BgMixHandoverBlockReason.WindowTooShort
    !fileReady -> BgMixHandoverBlockReason.FileNotReady
    else -> BgMixHandoverBlockReason.Ready
}

/**
 * Only show the grey "BG" preparing mark when handover is actively waiting on a local file,
 * waiting for a retiring host, or actively preparing the native session.
 */
fun BgMixHandoverBlockReason.showsPreparingIndicator(): Boolean =
    this == BgMixHandoverBlockReason.Ready ||
        this == BgMixHandoverBlockReason.FileNotReady ||
        this == BgMixHandoverBlockReason.Retiring

/**
 * How far the silent native output may still be from the platform player when the alignment corrections are spent. A handover
 * around this bound is heard as the same moment of the song; a bigger offset is heard as a jump and must not be
 * committed. The tight measurement target stays 8 ms; this is only the safety limit for a handover that never reached
 * that target.
 */
const val BG_HANDOVER_UNALIGNED_LIMIT_MS = 300L

/** What the silent alignment measured; a handover is only safe when the final offset is known and close enough. */
data class BgMixAlignmentResult(
    val alignedInTolerance: Boolean,
    val offsetsMs: List<Long>,
) {
    val measured: Boolean get() = offsetsMs.isNotEmpty()
    val lastOffsetMs: Long? get() = offsetsMs.lastOrNull()
    val safeToHandOver: Boolean
        get() {
            val offset = lastOffsetMs ?: return false
            return offset in -BG_HANDOVER_UNALIGNED_LIMIT_MS..BG_HANDOVER_UNALIGNED_LIMIT_MS
        }
}

