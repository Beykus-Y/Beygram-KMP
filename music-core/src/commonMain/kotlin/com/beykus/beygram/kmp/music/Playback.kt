package com.beykus.beygram.kmp.music

enum class Provider { TELEGRAM, YANDEX, SOUNDCLOUD }
data class TrackId(val provider: Provider, val id: String) { init { require(id.isNotBlank()) } }
enum class CatalogVisibility { UNKNOWN, PUBLIC, PRIVATE }
data class Track(val id: TrackId, val title: String, val artist: String, val durationMs: Long? = null,
    val visibility: CatalogVisibility = CatalogVisibility.UNKNOWN, val albumId: String? = null,
    val artworkUrl: String? = null)

/** UI confines this state to one dispatcher. A pagination request must hold the exact
 * ticket from the current account/queue; replacing a queue invalidates outstanding pages. */
class PlaybackQueue {
    class Ticket internal constructor(internal val account: Long)
    private val items = mutableListOf<Track>()
    private val known = mutableSetOf<TrackId>()
    private var ticket: Ticket? = null
    var index: Int = -1
        private set
    val current: Track? get() = items.getOrNull(index)
    fun snapshot(): List<Track> = items.toList()

    fun replace(account: Long, tracks: List<Track>, selected: TrackId? = null): Ticket {
        items.clear()
        known.clear()
        val next = Ticket(account)
        ticket = next
        append(next, tracks)
        index = if (items.isEmpty()) -1 else items.indexOfFirst { it.id == selected }.coerceAtLeast(0)
        return next
    }
    fun clear() {
        ticket = null
        items.clear()
        known.clear()
        index = -1
    }
    fun append(expected: Ticket, page: List<Track>): Boolean {
        if (ticket !== expected) return false
        for (track in page) if (known.add(track.id)) items.add(track)
        if (index < 0 && items.isNotEmpty()) index = 0
        return true
    }
    fun move(delta: Int): Track? {
        val next = index.toLong() + delta
        if (index < 0 || next !in 0L until items.size.toLong()) return null
        index = next.toInt()
        return current
    }
}

/** Port of the Kinetic phrase clock: monotonic media time, independent of render FPS.
 * At a shared boundary the newly starting phrase wins. No line in a genuine timestamp gap. */
data class LyricCue(val startMs: Long, val endMs: Long, val text: String)
class KineticTimeline(cues: List<LyricCue>) {
    private val ordered = cues.filter { it.startMs >= 0 && it.endMs > it.startMs && it.text.isNotBlank() }
        .sortedBy { it.startMs }
    fun at(positionMs: Long): LyricCue? {
        var lo = 0
        var hi = ordered.size
        while (lo < hi) {
            val mid = lo + (hi - lo) / 2
            if (ordered[mid].startMs <= positionMs) lo = mid + 1 else hi = mid
        }
        for (i in lo - 1 downTo 0) if (positionMs < ordered[i].endMs) return ordered[i]
        return null
    }
}

enum class AudioTarget { ANDROID, DESKTOP, IOS }
/** Native adapter owns decoded audio, focus, and device resources. No simulated playback. */
interface BgMixEngine {
    /** Stage the selected track without making the new deck audible. */
    suspend fun prepare(track: TrackId)
    /** Queue a verified, eligible successor. The native engine owns mix scheduling. */
    suspend fun enqueue(track: TrackId)
    /** Returns actual native transition progress (null if no transition). */
    fun transitionProgress(): Float?
    suspend fun play()
    suspend fun pause()
    suspend fun seekTo(positionMs: Long)
    suspend fun close()
}
fun interface BgMixFactory { fun open(target: AudioTarget): BgMixEngine? }
expect fun openBgMix(factory: BgMixFactory): BgMixEngine?
