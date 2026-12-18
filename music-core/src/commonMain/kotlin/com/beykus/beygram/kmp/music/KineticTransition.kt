package com.beykus.beygram.kmp.music

/** Renderer-independent port of BeyGram Android's scene and word movement. */
data class KineticViewport(val width: Int, val height: Int)
data class KineticOffset(val x: Float, val y: Float) { companion object { val Zero = KineticOffset(0f, 0f) } }

enum class KineticTransition { SlideLeft, SlideRight, Lift, PushZoom, Tilt, Crossfade }

data class KineticSceneTransform(
    val offset: KineticOffset,
    val scale: Float,
    val rotation: Float,
)

/** 0 at the first frame of the new line, 1 when the transition is over. */
fun kineticTransitionProgress(positionMs: Long, lineStartMs: Long, durationMs: Long): Float =
    ((positionMs - lineStartMs) / durationMs.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)

/** Keep short phrases from spending their whole vocal interval in a transition. */
fun kineticTransitionDurationMs(lineDurationMs: Long): Long =
    (lineDurationMs / 3L).coerceIn(180L, 380L)

fun outgoingTransform(
    transition: KineticTransition,
    progress: Float,
    viewport: KineticViewport,
): KineticSceneTransform {
    val p = progress.coerceIn(0f, 1f)
    val width = viewport.width.toFloat()
    val height = viewport.height.toFloat()
    return when (transition) {
        KineticTransition.SlideLeft -> KineticSceneTransform(KineticOffset(-width * 0.42f * p, 0f), 1f, 0f)
        KineticTransition.SlideRight -> KineticSceneTransform(KineticOffset(width * 0.42f * p, 0f), 1f, 0f)
        KineticTransition.Lift -> KineticSceneTransform(KineticOffset(0f, -height * 0.46f * p), 1f, 0f)
        KineticTransition.PushZoom -> KineticSceneTransform(KineticOffset(0f, -height * 0.34f * p), 1f - 0.20f * p, 0f)
        KineticTransition.Tilt -> KineticSceneTransform(
            KineticOffset(-width * 0.28f * p, -height * 0.05f * p),
            1f - 0.06f * p,
            -7f * p,
        )
        KineticTransition.Crossfade -> KineticSceneTransform(
            KineticOffset(0f, -height * 0.26f * p),
            1f - 0.08f * p,
            0f,
        )
    }
}

fun incomingTransform(
    transition: KineticTransition,
    progress: Float,
    viewport: KineticViewport,
): KineticSceneTransform {
    val p = progress.coerceIn(0f, 1f)
    val away = 1f - p
    val width = viewport.width.toFloat()
    val height = viewport.height.toFloat()
    return when (transition) {
        KineticTransition.SlideLeft -> KineticSceneTransform(KineticOffset(width * 0.42f * away, 0f), 1f, 0f)
        KineticTransition.SlideRight -> KineticSceneTransform(KineticOffset(-width * 0.42f * away, 0f), 1f, 0f)
        KineticTransition.Lift -> KineticSceneTransform(KineticOffset(0f, height * 0.46f * away), 1f, 0f)
        KineticTransition.PushZoom -> KineticSceneTransform(KineticOffset(0f, height * 0.34f * away), 0.82f + 0.18f * p, 0f)
        KineticTransition.Tilt -> KineticSceneTransform(
            KineticOffset(width * 0.28f * away, height * 0.05f * away),
            0.94f + 0.06f * p,
            7f * away,
        )
        KineticTransition.Crossfade -> KineticSceneTransform(
            KineticOffset(0f, height * 0.26f * away),
            0.94f + 0.06f * p,
            0f,
        )
    }
}

fun incomingAlpha(progress: Float, hasOutgoing: Boolean): Float =
    if (hasOutgoing) 0.35f + 0.65f * progress.coerceIn(0f, 1f) else 1f

/** Wide lines cannot slide past each other without colliding; use the vertical montage instead. */
fun kineticEffectiveTransition(
    preferred: KineticTransition,
    contentWidth: Float,
    viewportWidth: Int,
): KineticTransition = when {
    viewportWidth <= 0 -> preferred
    contentWidth <= viewportWidth * 0.55f -> preferred
    preferred == KineticTransition.SlideLeft ||
        preferred == KineticTransition.SlideRight ||
        preferred == KineticTransition.Tilt -> KineticTransition.Lift
    else -> preferred
}

/** A short inter-line gap holds the outgoing phrase; a real pause fades it out and cuts. */
const val KINETIC_GAP_HOLD_MS = 900L
const val KINETIC_GAP_LONG_MS = 2_500L
const val KINETIC_GAP_FADE_MS = 400L

/** The next scene starts entering before its first word so the montage lands on the vocal. */
const val KINETIC_ENTRY_LEAD_MS = 480L

fun kineticEntryLeadMs(previousEndMs: Long?, lineStartMs: Long): Long {
    if (lineStartMs <= 0L) return 0L
    if (previousEndMs == null) return KINETIC_ENTRY_LEAD_MS
    val gap = lineStartMs - previousEndMs
    if (gap < 160L) return 0L
    return minOf(KINETIC_ENTRY_LEAD_MS, gap)
}

/** Per-word travel on top of the scene montage. It makes words fly, not just the whole block. */
data class KineticWordMotion(
    val offset: KineticOffset = KineticOffset.Zero,
    val rotation: Float = 0f,
    val scale: Float = 1f,
)

fun kineticIncomingWordMotion(
    transition: KineticTransition,
    progress: Float,
    index: Int,
    viewport: KineticViewport,
): KineticWordMotion {
    val out = FloatArray(4)
    writeKineticWordMotion(transition, progress, index, viewport, exiting = false, out = out)
    return KineticWordMotion(KineticOffset(out[0], out[1]), out[2], out[3])
}

fun kineticOutgoingWordMotion(
    transition: KineticTransition,
    progress: Float,
    index: Int,
    viewport: KineticViewport,
): KineticWordMotion {
    val out = FloatArray(4)
    writeKineticWordMotion(transition, progress, index, viewport, exiting = true, out = out)
    return KineticWordMotion(KineticOffset(out[0], out[1]), out[2], out[3])
}

/** Writes x, y, rotation, scale into [out] so the draw path allocates nothing per glyph. */
fun writeKineticWordMotion(
    transition: KineticTransition,
    progress: Float,
    index: Int,
    viewport: KineticViewport,
    exiting: Boolean,
    out: FloatArray,
) {
    out[0] = 0f
    out[1] = 0f
    out[2] = 0f
    out[3] = 1f
    val width = viewport.width.toFloat()
    val height = viewport.height.toFloat()
    val stagger = 1f + (if (exiting) 0.14f else 0.18f) * (index % 4)
    val side = if (index % 2 == 0) -1f else 1f
    if (exiting) {
        val p = progress.coerceIn(0f, 1f)
        when (transition) {
            KineticTransition.SlideLeft -> {
                out[0] = -width * 0.08f * p * stagger; out[1] = 0f
            }
            KineticTransition.SlideRight -> {
                out[0] = width * 0.08f * p * stagger; out[1] = 0f
            }
            KineticTransition.Lift -> {
                out[0] = 0f; out[1] = -height * 0.10f * p * stagger
            }
            KineticTransition.PushZoom -> {
                out[0] = 0f; out[1] = 0f; out[3] = 1f - 0.12f * p
            }
            KineticTransition.Tilt -> {
                out[0] = 0f; out[1] = -height * 0.02f * p; out[2] = side * 10f * p
            }
            KineticTransition.Crossfade -> {
                out[0] = 0f; out[1] = side * height * 0.03f * p
            }
        }
        return
    }
    val away = 1f - progress.coerceIn(0f, 1f)
    if (away <= 0f) return
    when (transition) {
        KineticTransition.SlideLeft -> {
            out[0] = width * 0.10f * away * stagger; out[1] = 0f
        }
        KineticTransition.SlideRight -> {
            out[0] = -width * 0.10f * away * stagger; out[1] = 0f
        }
        KineticTransition.Lift -> {
            out[0] = 0f; out[1] = height * 0.14f * away * stagger
        }
        KineticTransition.PushZoom -> {
            out[0] = 0f; out[1] = side * height * 0.05f * away; out[3] = 1f - 0.25f * away
        }
        KineticTransition.Tilt -> {
            out[0] = 0f; out[1] = height * 0.03f * away; out[2] = side * 8f * away
        }
        KineticTransition.Crossfade -> {
            out[0] = 0f; out[1] = side * height * 0.04f * away; out[3] = 1f - 0.08f * away
        }
    }
}

fun kineticGapAlpha(positionMs: Long, endMs: Long, nextStartMs: Long?): Float {
    if (positionMs < endMs) return 1f
    val gap = positionMs - endMs
    val nextGap = nextStartMs?.let { it - endMs }
    // Phrases that follow soon stay on screen until their montage takes over.
    if (nextGap != null && nextGap <= KINETIC_GAP_HOLD_MS) return 1f
    // A moderate pause keeps the phrase until the next line is close, then fades it out just
    // before that line; there is no long empty hole in the middle of connected lyrics.
    if (nextGap != null && nextGap <= KINETIC_GAP_LONG_MS) {
        val fadeStart = (nextGap - KINETIC_GAP_FADE_MS).coerceAtLeast(0L)
        if (gap <= fadeStart) return 1f
        return (1f - (gap - fadeStart) / KINETIC_GAP_FADE_MS.toFloat()).coerceIn(0f, 1f)
    }
    // Instrumental break or no following line: fade early instead of holding old words.
    val fadeStart = KINETIC_GAP_HOLD_MS / 2L
    if (gap <= fadeStart) return 1f
    return (1f - (gap - fadeStart) / KINETIC_GAP_FADE_MS.toFloat()).coerceIn(0f, 1f)
}

/** After a real pause the old phrase must not be brought back as a transition. */
fun kineticGapSuppressesTransition(gapMs: Long): Boolean =
    gapMs > KINETIC_GAP_HOLD_MS

/** Reveal decorative artwork only after the real lyric gap is long and the outgoing words have fully cleared. */
fun kineticSceneCoverRevealVisible(
    positionMs: Long,
    previousEndMs: Long,
    nextStartMs: Long?,
    outgoingCleared: Boolean,
): Boolean {
    val next = nextStartMs ?: return false
    val gap = next - previousEndMs
    if (!outgoingCleared || gap <= KINETIC_GAP_LONG_MS) return false
    val outgoingFadeEnd = previousEndMs + KINETIC_GAP_HOLD_MS / 2L + KINETIC_GAP_FADE_MS
    return positionMs >= outgoingFadeEnd && positionMs + KINETIC_ENTRY_LEAD_MS < next
}
