package com.beykus.beygram.kmp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexDeviceCode
import com.beykus.beygram.kmp.music.YandexMusic
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexOAuth
import com.beykus.beygram.kmp.music.YandexPollOutcome
import com.beykus.beygram.kmp.music.YandexRadio
import com.beykus.beygram.kmp.music.YandexTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** Thin seam over the OAuth endpoints so the controller can be tested with a deterministic fake. */
internal interface YandexAuthApi {
    suspend fun requestDeviceCode(config: YandexMusicConfig, deviceId: String): Lookup<YandexDeviceCode>
    suspend fun pollToken(config: YandexMusicConfig, deviceCode: String): YandexPollOutcome
    suspend fun refresh(config: YandexMusicConfig, refreshToken: String): Lookup<YandexTokens>
}

private class OAuthApiAdapter(private val delegate: YandexOAuth) : YandexAuthApi {
    override suspend fun requestDeviceCode(config: YandexMusicConfig, deviceId: String) =
        delegate.requestDeviceCode(config, deviceId)
    override suspend fun pollToken(config: YandexMusicConfig, deviceCode: String) =
        delegate.pollToken(config, deviceCode)
    override suspend fun refresh(config: YandexMusicConfig, refreshToken: String) =
        delegate.refresh(config, refreshToken)
}

/**
 * Owns Yandex Music auth/token refresh and in-flight catalog jobs independently of the panel
 * composition. A single [Mutex] serialises token refresh; a concurrent caller that waited for the
 * mutex reuses the refreshed token instead of firing a second rotation. [logout] cancels all
 * in-flight work and stops the player.
 */
internal class YandexMusicController(
    val transport: MusicTransport,
    val config: YandexMusicConfig,
    private val tokenStore: YandexTokensStore,
    private val scope: CoroutineScope,
    private val auth: YandexAuthApi = OAuthApiAdapter(YandexOAuth(transport)),
    private val onLogout: () -> Unit = {},
) {
    var tokens by mutableStateOf(tokenStore.read())
        private set

    /** Incremented on explicit sign-in, logout and account reset — never on a silent token refresh. */
    var signInGeneration by mutableStateOf(0)
        private set

    val api: YandexMusic = YandexMusic(transport, config) { tokens?.accessToken }
    val radio: YandexRadio = YandexRadio(transport) { tokens?.accessToken }

    private val refreshMutex = Mutex()
    private val jobs = LinkedHashMap<String, Job>()

    fun updateTokens(next: YandexTokens?, newSignIn: Boolean = false) {
        tokens = next
        tokenStore.write(next)
        if (newSignIn) signInGeneration++
    }

    suspend fun refreshSession(failedAccessToken: String? = null): Boolean = refreshMutex.withLock {
        val current = tokens ?: return false
        if (failedAccessToken != null && current.accessToken != failedAccessToken) return true
        val refreshToken = current.refreshToken ?: return false
        try {
            when (val res = withTimeout(18_000) { auth.refresh(config, refreshToken) }) {
                is Lookup.Found -> {
                    // Do not clobber a newer token written while refresh was in flight.
                    if (tokens?.accessToken == current.accessToken || tokens?.refreshToken == null) {
                        updateTokens(res.value)
                    }
                    true
                }
                Lookup.Unauthorized -> {
                    // If another caller rotated the token while we waited on the mutex, the
                    // rotated token is still valid: do not clear it and report success.
                    if (tokens?.accessToken == current.accessToken) {
                        updateTokens(null)
                        false
                    } else {
                        true
                    }
                }
                else -> false
            }
        } catch (_: TimeoutCancellationException) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun <T> authorized(block: suspend () -> Lookup<T>): Lookup<T> {
        val usedToken = tokens?.accessToken
        var result = withTimeout(20_000) { block() }
        if (result is Lookup.Unauthorized) {
            if (refreshSession(usedToken)) result = withTimeout(20_000) { block() }
        }
        return result
    }

    suspend fun requestDeviceCode(deviceId: String): Lookup<YandexDeviceCode> =
        withTimeout(18_000) { auth.requestDeviceCode(config, deviceId) }

    suspend fun pollToken(deviceCode: String): YandexPollOutcome = auth.pollToken(config, deviceCode)

    /** Starts (or replaces) a named job. Starting a new job for a key cancels the previous one. */
    fun launch(key: String, block: suspend CoroutineScope.() -> Unit): Job {
        jobs.remove(key)?.cancel()
        val job = scope.launch(block = block)
        jobs[key] = job
        job.invokeOnCompletion { if (jobs[key] === job) jobs.remove(key) }
        return job
    }

    fun cancel(key: String) {
        jobs.remove(key)?.cancel()
    }

    fun cancelAll() {
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
    }

    fun logout() {
        cancelAll()
        onLogout()
        tokens = null
        tokenStore.write(null)
        signInGeneration++
    }
}
