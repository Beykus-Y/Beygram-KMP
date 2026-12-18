package com.beykus.beygram.kmp.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Repeat policy shared by the player UI and BG Media queue planning. Off -> All -> One -> Off. */
enum class PlaybackRepeatMode {
    Off,
    All,
    One;

    fun next(): PlaybackRepeatMode = when (this) {
        Off -> All
        All -> One
        One -> Off
    }
}

// ---------------------------------------------------------------------------
// BG Media: BG Mix native status model (ported from BeyGram BgMixStatus.kt)
// ---------------------------------------------------------------------------

data class BgMixDeck(
    val loaded: Boolean = false,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val bpm: Double = 0.0,
    val trackId: Long = 0L,
)

data class BgMixQueueItem(
    val id: Long,
    val name: String = "",
    /** One of: pending, preparing, ready, failed, playing, played. */
    val state: String = "pending",
    val progress: Float = 0f,
    val bpm: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val error: String = "",
)

/** Snapshot of the native BG Mix MixSession decoded from the JSON produced by the JNI layer. */
data class BgMixStatus(
    val paused: Boolean = false,
    val master: Int = 0,
    val transitionActive: Boolean = false,
    val transitionAvailable: Boolean = false,
    val transitionType: String = "off",
    val transitionProgress: Double = 0.0,
    val preparingNext: Boolean = false,
    val preparingName: String = "",
    val preparingProgress: Float = 0f,
    val lastError: String = "",
    val status: String = "",
    val decks: List<BgMixDeck> = emptyList(),
    val queue: List<BgMixQueueItem> = emptyList(),
    val preparedPcmBytes: Long = 0L,
    val retiredPcmBytes: Long = 0L,
    val preparationReservedBytes: Long = 0L,
    val pcmBudgetBytes: Long = 0L,
    val preparedCount: Int = 0,
    val preparingCount: Int = 0,
) {
    companion object {
        /**
         * Audible clock fast path: read only the selected master deck cursor without constructing the
         * full model. Returns null for malformed JSON or malformed deck/queue entries.
         */
        fun parseMasterPosition(bytes: ByteArray?): Double? {
            if (bytes == null || bytes.isEmpty()) return null
            val root = runCatching { parseBgJson(bytes) }.getOrNull() ?: return null
            val decks = root["decks"] as? JsonArray ?: return null
            if (decks.any { it !is JsonObject }) return null
            val queue = root["queue"] as? JsonArray
            if (queue != null && queue.any { it !is JsonObject }) return null
            val masterIndex = (root["master"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            val master = decks.getOrNull(masterIndex) as? JsonObject ?: return null
            return master.doubleOrNull("positionSeconds") ?: 0.0
        }

        /** Returns null for malformed input instead of throwing, so one bad tick never stops playback. */
        fun parse(bytes: ByteArray?): BgMixStatus? {
            if (bytes == null || bytes.isEmpty()) return null
            val root = runCatching { parseBgJson(bytes) }.getOrNull() ?: return null
            return runCatching {
                val decksJson = root["decks"] as? JsonArray
                val queueJson = root["queue"] as? JsonArray
                BgMixStatus(
                    paused = root.boolOrFalse("paused"),
                    master = root.intOrZero("master"),
                    transitionActive = root.boolOrFalse("transitionActive"),
                    transitionAvailable = root.boolOrFalse("transitionAvailable"),
                    transitionType = root.stringOr("transitionType", "off"),
                    transitionProgress = root.doubleOr("transitionProgress", 0.0),
                    preparingNext = root.boolOrFalse("preparingNext"),
                    preparingName = root.stringOr("preparingName", ""),
                    preparingProgress = root.doubleOr("preparingProgress", 0.0).toFloat(),
                    lastError = root.stringOr("lastError", ""),
                    status = root.stringOr("status", ""),
                    preparedPcmBytes = root.longOrZero("preparedPcmBytes"),
                    retiredPcmBytes = root.longOrZero("retiredPcmBytes"),
                    preparationReservedBytes = root.longOrZero("preparationReservedBytes"),
                    pcmBudgetBytes = root.longOrZero("pcmBudgetBytes"),
                    preparedCount = root.intOrZero("preparedCount"),
                    preparingCount = root.intOrZero("preparingCount"),
                    decks = List(decksJson?.size ?: 0) { i ->
                        val d = decksJson!![i] as JsonObject
                        BgMixDeck(
                            loaded = d.boolOrFalse("loaded"),
                            playing = d.boolOrFalse("playing"),
                            ended = d.boolOrFalse("ended"),
                            positionSeconds = d.doubleOr("positionSeconds", 0.0),
                            durationSeconds = d.doubleOr("durationSeconds", 0.0),
                            bpm = d.doubleOr("bpm", 0.0),
                            trackId = d.longOrZero("trackId"),
                        )
                    },
                    queue = List(queueJson?.size ?: 0) { i ->
                        val q = queueJson!![i] as JsonObject
                        BgMixQueueItem(
                            id = q.longOrZero("id"),
                            name = q.stringOr("name", ""),
                            state = q.stringOr("state", "pending"),
                            progress = q.doubleOr("progress", 0.0).toFloat(),
                            bpm = q.doubleOr("bpm", 0.0),
                            durationSeconds = q.doubleOr("durationSeconds", 0.0),
                            error = q.stringOr("error", ""),
                        )
                    },
                )
            }.getOrNull()
        }
    }
}

private fun parseBgJson(bytes: ByteArray): JsonObject {
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    return Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("Expected BG Mix object")
}

private fun JsonObject.primitive(key: String): JsonPrimitive? =
    (this[key] as? JsonPrimitive)?.takeIf { it.contentOrNull != null }

private fun JsonObject.boolOrFalse(key: String): Boolean = primitive(key)?.contentOrNull?.toBooleanStrictOrNull() ?: false
private fun JsonObject.intOrZero(key: String): Int = primitive(key)?.contentOrNull?.toIntOrNull() ?: 0
private fun JsonObject.longOrZero(key: String): Long = primitive(key)?.contentOrNull?.toLongOrNull() ?: 0L
private fun JsonObject.doubleOr(key: String, default: Double): Double = doubleOrNull(key) ?: default
private fun JsonObject.doubleOrNull(key: String): Double? = primitive(key)?.contentOrNull?.toDoubleOrNull()
private fun JsonObject.stringOr(key: String, default: String): String = primitive(key)?.contentOrNull ?: default

// ---------------------------------------------------------------------------
// BG Mix transition line (ported from BeyGram BgMixTransition.kt)
// ---------------------------------------------------------------------------

data class BgMixTransitionUi(
    val fromNativeId: Long?,
    val fromKey: String?,
    val targetKey: String?,
    val progress: Float,
    val paused: Boolean,
)

/**
 * Computes the next transition view for one native status tick. Only a confirmed running transition
 * shows the line; the track pair is fixed when the transition starts and later ticks keep it.
 */
fun nextBgMixTransition(
    previous: BgMixTransitionUi?,
    status: BgMixStatus,
    previousIndex: Int,
    indexOfNative: (Long) -> Int?,
    keyAt: (Int) -> String?,
): BgMixTransitionUi? {
    if (!status.transitionActive) return null
    val progress = status.transitionProgress.toFloat().takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: 0f
    if (previous != null && progress + BG_MIX_RESTART_DROP >= previous.progress) {
        return previous.copy(progress = maxOf(previous.progress, progress), paused = status.paused)
    }
    val fromNativeId = status.queue.firstOrNull { indexOfNative(it.id) == previousIndex }?.id
    val targetIndex = status.queue
        .asSequence()
        .filter { it.state != "played" && it.state != "failed" }
        .mapNotNull { indexOfNative(it.id) }
        .filter { it > previousIndex }
        .minOrNull()
    return BgMixTransitionUi(
        fromNativeId = fromNativeId,
        fromKey = keyAt(previousIndex),
        targetKey = targetIndex?.let(keyAt),
        progress = progress,
        paused = status.paused,
    )
}

/** How far the native progress must fall back for a tick to count as the start of another transition. */
private const val BG_MIX_RESTART_DROP = 0.5f

/** A queued terminal action must not override a newly active or explicitly paused native deck. */
fun bgMixDeferredMasterMatches(previous: BgMixStatus, current: BgMixStatus): Boolean {
    val priorDeck = previous.decks.getOrNull(previous.master)
    val currentDeck = current.decks.getOrNull(current.master)
    return !current.transitionActive && previous.paused == current.paused &&
        priorDeck?.trackId == currentDeck?.trackId && priorDeck?.playing == currentDeck?.playing &&
        priorDeck?.ended == currentDeck?.ended
}

// ---------------------------------------------------------------------------
// BG Media eligibility (ported from BeyGram BgMediaEligibility.kt / BgBeatManager.kt)
// ---------------------------------------------------------------------------

enum class BgMediaIneligibleReason {
    NotMusic,
    PrivateMedia,
    StillDownloading,
    NotDownloaded,
    UnsupportedFormat,
}

object BgMediaEligibility {
    /**
     * The one place that decides whether an audio item can be analysed/mixed for music.
     * A private voice note, a still-downloading file or a missing/.temp file never qualifies.
     */
    fun reasonFor(
        isMusic: Boolean,
        secret: Boolean = false,
        systemPrivate: Boolean = false,
        growing: Boolean = false,
        path: String,
        fileExists: Boolean,
        sizeBytes: Long,
        supportedFormat: Boolean = true,
    ): BgMediaIneligibleReason? {
        if (!isMusic) return BgMediaIneligibleReason.NotMusic
        if (secret || systemPrivate) return BgMediaIneligibleReason.PrivateMedia
        if (growing) return BgMediaIneligibleReason.StillDownloading
        if (!fileExists || sizeBytes <= 0L || path.endsWith(".temp", ignoreCase = true)) {
            return BgMediaIneligibleReason.NotDownloaded
        }
        if (!supportedFormat) return BgMediaIneligibleReason.UnsupportedFormat
        return null
    }

    val BG_MIX_EXTENSIONS = setOf("wav", "mp3", "flac")
    val BG_MIX_MIME_TYPES = setOf(
        "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg",
        "audio/flac", "audio/x-flac", "audio/wav", "audio/x-wav", "audio/wave",
    )

    fun isBgMixExtension(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in BG_MIX_EXTENSIONS

    fun isBgMixCandidate(isMusic: Boolean, systemPrivate: Boolean, path: String, mimeType: String = ""): Boolean =
        isMusic && !systemPrivate && (isBgMixExtension(path) || mimeType.lowercase() in BG_MIX_MIME_TYPES)

    fun isBgMixEligible(
        isMusic: Boolean,
        systemPrivate: Boolean,
        growing: Boolean,
        path: String,
        fileReady: Boolean,
        mimeType: String = "",
    ): Boolean = isMusic && !systemPrivate && !growing && path.isNotBlank() && fileReady &&
        (isBgMixExtension(path) || mimeType.lowercase() in BG_MIX_MIME_TYPES)
}

// ---------------------------------------------------------------------------
// BG Mix queue planning (ported from BeyGram BgMixQueueDriver.kt)
// ---------------------------------------------------------------------------

/** Only one successor is decoded in advance; downloads have a separate window. */
const val BG_MIX_NATIVE_AHEAD = 1

data class BgMixAudible(val cursorSeconds: Double, val bufferedSeconds: Double) {
    val audibleSeconds: Double get() = cursorSeconds - bufferedSeconds
}

/** Exclusive end of a window anchored to the current track, not to the prepared tail. */
fun bgMixWindowEndExclusive(queueSize: Int, currentIndex: Int, ahead: Int): Int {
    if (currentIndex !in 0 until queueSize || ahead < 0) return 0
    return currentIndex + 1 + minOf(ahead, queueSize - currentIndex - 1)
}

/** A key-only queue edit cannot identify which duplicate occurrence should be kept playing. */
fun uniqueBgMixQueueIndices(keys: List<String>): Map<String, Int>? {
    val indices = HashMap<String, Int>(keys.size)
    keys.forEachIndexed { index, key ->
        if (indices.put(key, index) != null) return null
    }
    return indices
}

/** One queue occurrence: the stable key plus an identity of this occurrence. */
data class BgMixQueueRef(val key: String, val occurrenceId: String = key)

/**
 * The queue index an edit must keep for the occurrence that is playing. The exact occurrence wins,
 * then its key, then the old index clamped to the edited queue.
 */
fun bgMixLogicalIndex(queue: List<BgMixQueueRef>, occurrenceId: String?, key: String?, fallbackIndex: Int): Int {
    if (queue.isEmpty()) return -1
    if (occurrenceId != null) {
        val exact = queue.indexOfFirst { it.occurrenceId == occurrenceId }
        if (exact >= 0) return exact
    }
    if (key != null) {
        val sameKey = queue.indexOfFirst { it.key == key }
        if (sameKey >= 0) return sameKey
    }
    return fallbackIndex.coerceIn(0, queue.lastIndex)
}

/** Native tracks to remove, last first, and the queue index where the native queue continues after the playing track. */
data class BgMixRetargetPlan(val removeKeys: List<String>, val appendedUntil: Int)

/**
 * How the native queue follows an edited logical queue. Native items that still match the new order
 * right after the playing track stay; the rest are removed, last first, and join again later.
 */
fun bgMixRetargetPlan(
    oldKeys: List<String>,
    oldCurrent: Int,
    oldAppendedUntil: Int,
    newKeys: List<String>,
    newCurrent: Int,
): BgMixRetargetPlan? {
    if (oldCurrent !in oldKeys.indices || newCurrent !in newKeys.indices || oldKeys[oldCurrent] != newKeys[newCurrent]) return null
    val nativeUpcoming = oldKeys.subList(oldCurrent + 1, oldAppendedUntil.coerceIn(oldCurrent + 1, oldKeys.size))
    var kept = 0
    while (kept < nativeUpcoming.size && newKeys.getOrNull(newCurrent + 1 + kept) == nativeUpcoming[kept]) kept++
    return BgMixRetargetPlan(nativeUpcoming.drop(kept).reversed(), newCurrent + 1 + kept)
}

/**
 * Indexes from [startIndex] on while each one is ready, in order; null when the item at [startIndex]
 * itself is not ready or the index is out of range.
 */
fun <T : Any> bgMixReadyPrefix(ready: List<T?>, startIndex: Int): List<Int>? {
    if (startIndex !in ready.indices || ready[startIndex] == null) return null
    return (startIndex until ready.size).takeWhile { ready[it] != null }
}

/** How far BG Mix is ahead of the ordinary player, in milliseconds. */
fun bgMixAlignmentOffsetMs(audible: BgMixAudible, ordinaryMs: Double): Double =
    audible.audibleSeconds * 1_000.0 - ordinaryMs

/** Where BG Mix must be sought so that, once queued audio played out, it sits at the ordinary player's position. */
fun bgMixAlignmentSeekMs(audible: BgMixAudible, ordinaryMs: Double): Double =
    ordinaryMs + audible.bufferedSeconds * 1_000.0

/** Whether a BG Mix queue that played out its known tracks should wait for the next page of an endless source. */
fun bgMixAwaitsNextPage(
    finished: Boolean,
    pendingIndex: Int?,
    endless: Boolean,
    repeat: PlaybackRepeatMode,
    pageInFlight: Boolean,
): Boolean = finished && pendingIndex == null && endless && repeat == PlaybackRepeatMode.Off && pageInFlight

/** A null prior selects the native analyzer's full local search. */
fun resolveBgMixTempoPrior(key: String, providerTempoEnabled: Boolean, cachedPrior: (String) -> Double?): Double? =
    if (providerTempoEnabled) cachedPrior(key) else null

// ---------------------------------------------------------------------------
// Crossfade ownership and envelope helpers (ported from BeyGram Crossfade.kt)
// ---------------------------------------------------------------------------

const val CROSSFADE_MS = 4_000L
const val CROSSFADE_MIN_TRACK_SECONDS = 30

enum class CrossfadeOwnershipBlock { BgMix, Handover, DeferredSeek }

fun crossfadeOwnershipBlock(
    bgMixActive: Boolean,
    handoverFading: Boolean,
    deferredSeek: Boolean,
): CrossfadeOwnershipBlock? = when {
    bgMixActive -> CrossfadeOwnershipBlock.BgMix
    handoverFading -> CrossfadeOwnershipBlock.Handover
    deferredSeek -> CrossfadeOwnershipBlock.DeferredSeek
    else -> null
}

const val CROSSFADE_PREPARE_LEAD_MS = 3_000L
const val CROSSFADE_ARM_STEP_MS = 20L
const val CROSSFADE_IDLE_STEP_MS = 250L
const val CROSSFADE_STEP_MS = 40L
const val CROSSFADE_PREROLL_SETTLE_MS = 300L
const val CROSSFADE_HANDOFF_MS = 120L
const val CROSSFADE_PREROLL_MS = CROSSFADE_PREROLL_SETTLE_MS + CROSSFADE_HANDOFF_MS
const val CROSSFADE_PREPARE_MIN_MS = 300L + CROSSFADE_PREROLL_SETTLE_MS + CROSSFADE_HANDOFF_MS
const val CROSSFADE_TAIL_START_COMPENSATION_MS = 40L
const val CROSSFADE_SYNC_TOLERANCE_MS = 150L
const val CROSSFADE_TOLERANCE_MS = 250L

fun handoffPrimaryGain(progress: Float): Float = 1f - progress.coerceIn(0f, 1f)
fun handoffTailGain(progress: Float): Float = progress.coerceIn(0f, 1f)

fun crossfadeSwitchMs(durationMs: Long, trailingMs: Long, overlapMs: Long = CROSSFADE_MS): Long? {
    val contentEnd = durationMs - trailingMs.coerceAtLeast(0L)
    val switchAt = contentEnd - overlapMs
    return if (switchAt > 0L) switchAt else null
}

fun crossfadeWaitMs(remainingMs: Long): Long =
    if (remainingMs > CROSSFADE_PREPARE_LEAD_MS) CROSSFADE_IDLE_STEP_MS else CROSSFADE_ARM_STEP_MS

fun isBackwardSeek(previousMs: Long?, positionMs: Long): Boolean =
    previousMs != null && positionMs < previousMs - CROSSFADE_TOLERANCE_MS

fun crossfadeProgress(elapsedMs: Long, overlapMs: Long = CROSSFADE_MS): Float =
    (elapsedMs.toFloat() / overlapMs.coerceAtLeast(1L)).coerceIn(0f, 1f)

fun outgoingGain(progress: Float): Float = cos(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)
fun incomingGain(progress: Float): Float = sin(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

fun crossfadeAllowedBetween(
    currentAlbum: String,
    currentPerformer: String,
    currentDurationSeconds: Int,
    nextAlbum: String,
    nextPerformer: String,
    nextDurationSeconds: Int,
    outgoingTrailingMs: Long?,
): Boolean {
    if (currentDurationSeconds in 1 until CROSSFADE_MIN_TRACK_SECONDS) return false
    if (nextDurationSeconds in 1 until CROSSFADE_MIN_TRACK_SECONDS) return false
    val sameRelease = currentAlbum.isNotBlank() && currentAlbum == nextAlbum &&
        currentPerformer.isNotBlank() && currentPerformer == nextPerformer
    return !sameRelease || (outgoingTrailingMs ?: 0L) > 0L
}
