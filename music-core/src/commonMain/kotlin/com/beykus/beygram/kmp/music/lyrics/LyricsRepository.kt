package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.platformTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates primary and fallback providers with caching and in-flight deduplication.
 * Parallel calls for the same track share one network request.
 */
class LyricsRepository(
    private val primary: LyricsProvider? = null,
    private val fallback: LyricsProvider? = null,
    private val cache: LyricsCache = LyricsCache(),
    private val primaryTimeoutMs: Long = DEFAULT_PRIMARY_TIMEOUT_MS,
    private val fallbackTimeoutMs: Long = DEFAULT_FALLBACK_TIMEOUT_MS,
    private val now: () -> Long = { platformTimeMillis() },
) {
    private val mutex = Mutex()
    private val inFlight = mutableMapOf<String, CompletableDeferred<LyricsLoadState>>()

    suspend fun load(track: LyricsTrack, forceRefresh: Boolean = false, allowExternalFallback: Boolean = false): LyricsLoadState {
        // Never reuse an earlier external result or in-flight request after opt-in is absent.
        // Version the key so older unrestricted cache entries cannot bypass the policy.
        val externalAllowed = allowExternalFallback && track.externalLookupPublic
        val key = policyKey(track, externalAllowed)
        if (!forceRefresh) {
            cache.get(key, now())?.let { return it.toLoadState() }
        }
        return loadShared(key) { fetchAndCache(track, key, externalAllowed) }
    }

    /** Removes a cached entry and lets the next call fetch it again. */
    fun invalidate(track: LyricsTrack) {
        cache.remove(track.cacheKey)
        cache.remove(policyKey(track, false))
        cache.remove(policyKey(track, true))
        cache.remove("lyrics-policy-v2:external:${track.cacheKey}")
    }

    private fun policyKey(track: LyricsTrack, allowed: Boolean): String {
        if (!allowed) return "lyrics-policy-v2:primary:${track.cacheKey}"
        // External word cues are meaningful only for the metadata/duration that was verified.
        // Old external cache entries remain isolated and cannot replay a different recording.
        val timingScope = buildString {
            for (value in listOf(track.title,track.artist,track.album.orEmpty(),track.durationMs?.toString().orEmpty())) {
                append(value.length).append(':').append(value)
            }
        }
        return "lyrics-policy-v3:external:${track.cacheKey}:${LyricsCache.hashKey(timingScope)}"
    }

    private suspend fun fetchAndCache(track: LyricsTrack, key: String, allowExternalFallback: Boolean): LyricsLoadState {
        val result = fetchWithFallback(track, allowExternalFallback)
        when (result) {
            is LyricsFetchResult.Found -> {
                cache.put(key, result, now())
                return LyricsLoadState.Ready(result.document)
            }
            LyricsFetchResult.NotFound -> {
                cache.put(key, result, now())
                return LyricsLoadState.NotFound
            }
            is LyricsFetchResult.Error -> return LyricsLoadState.Error(result.retryable)
        }
    }

    private suspend fun fetchWithFallback(track: LyricsTrack, allowExternalFallback: Boolean): LyricsFetchResult {
        val primaryResult = primary?.let { provider ->
            runProvider(provider, track, primaryTimeoutMs)
        } ?: LyricsFetchResult.NotFound
        if (primaryResult is LyricsFetchResult.Found || !allowExternalFallback) return primaryResult

        val fallbackResult = fallback?.let { provider ->
            runProvider(provider, track, fallbackTimeoutMs)
        } ?: LyricsFetchResult.NotFound
        return when {
            fallbackResult is LyricsFetchResult.Found -> fallbackResult
            primaryResult is LyricsFetchResult.Error && fallbackResult is LyricsFetchResult.NotFound -> primaryResult
            fallbackResult is LyricsFetchResult.Error -> fallbackResult
            else -> primaryResult
        }
    }

    private suspend fun runProvider(
        provider: LyricsProvider,
        track: LyricsTrack,
        timeoutMs: Long,
    ): LyricsFetchResult {
        if (timeoutMs <= 0L) return LyricsFetchResult.Error(retryable = true)
        return try {
            withTimeoutOrNull(timeoutMs) { provider.fetch(track) }
                ?: LyricsFetchResult.Error(retryable = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            LyricsFetchResult.Error(retryable = true)
        }
    }

    private suspend fun loadShared(
        key: String,
        block: suspend () -> LyricsLoadState,
    ): LyricsLoadState {
        val (owner, gate) = mutex.withLock {
            val existing = inFlight[key]
            if (existing != null && !existing.isCompleted) {
                false to existing
            } else {
                val created = CompletableDeferred<LyricsLoadState>()
                inFlight[key] = created
                true to created
            }
        }
        if (!owner) return gate.await()
        try {
            val state = block()
            gate.complete(state)
            return state
        } catch (e: CancellationException) {
            gate.complete(LyricsLoadState.Error(retryable = true))
            throw e
        } catch (_: Throwable) {
            val state = LyricsLoadState.Error(retryable = true)
            gate.complete(state)
            return state
        } finally {
            mutex.withLock {
                if (inFlight[key] === gate) inFlight.remove(key)
            }
        }
    }

    private fun LyricsFetchResult.toLoadState(): LyricsLoadState = when (this) {
        is LyricsFetchResult.Found -> LyricsLoadState.Ready(document)
        LyricsFetchResult.NotFound -> LyricsLoadState.NotFound
        is LyricsFetchResult.Error -> LyricsLoadState.Error(retryable)
    }

    private companion object {
        const val DEFAULT_PRIMARY_TIMEOUT_MS = 12_000L
        const val DEFAULT_FALLBACK_TIMEOUT_MS = 8_000L
    }
}
