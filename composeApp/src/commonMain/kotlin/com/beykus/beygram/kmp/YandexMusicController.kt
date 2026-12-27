package com.beykus.beygram.kmp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.YandexAccountStatus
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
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
    // The generation and token are one immutable snapshot, never independently observable.
    private class LoginSnapshot(val tokens: YandexTokens?,val generation: Int)
    private var login by mutableStateOf(LoginSnapshot(tokenStore.read(),0))
    private class CatalogAccountProof(val session: LoginSnapshot,val uid: String)
    private var catalogAccount: CatalogAccountProof? = null
    val tokens get() = login.tokens

    /** Incremented on explicit sign-in, logout and account reset — never on a silent token refresh. */
    val signInGeneration get() = login.generation

    val api: YandexMusic = YandexMusic(transport, config) { tokens?.accessToken }
    val radio: YandexRadio = YandexRadio(transport) { tokens?.accessToken }

    private val refreshMutex = Mutex()
    private val sessionMutex = Mutex()
    private val ownerContext = scope.coroutineContext.minusKey(Job)
    private val jobs = LinkedHashMap<String, Job>()

    // All session mutations and their durable writes share this short lock.
    // No HTTP request is made while it is held.
    private fun replaceLocked(next: YandexTokens?, newSignIn: Boolean = false) {
        login = LoginSnapshot(next,login.generation + (if (newSignIn) 1 else 0))
        if (newSignIn || next == null) catalogAccount = null
        tokenStore.write(next)
    }

    private suspend fun retireLocked(next: YandexTokens?) {
        replaceLocked(next,newSignIn=true)
        // Clearing the durable session and stopping its owned deck are one
        // admission transaction. Resolver calls can arrive on the IO dispatcher.
        // The stop must run on the persistent player owner even if it cancels
        // the preparation that discovered the revoked credentials.
        withContext(ownerContext + NonCancellable) {
            cancelAll()
            onLogout()
        }
    }

    suspend fun updateTokens(next: YandexTokens?, newSignIn: Boolean = false) = withContext(ownerContext) {
        sessionMutex.withLock {
            if (!scope.isActive) return@withLock
            if (login.tokens != null && (newSignIn || next == null)) retireLocked(next)
            else replaceLocked(next,newSignIn)
        }
    }

    suspend fun refreshSession(failedAccessToken: String? = null,expectedGeneration: Int = signInGeneration): Boolean = refreshMutex.withLock {
        val snapshot = sessionMutex.withLock { login }
        if (!scope.isActive || snapshot.generation != expectedGeneration) return false
        val current = snapshot.tokens ?: return false
        if (failedAccessToken != null && current.accessToken != failedAccessToken) return true
        val refreshToken = current.refreshToken
        if (refreshToken.isNullOrBlank()) {
            // A provider-rejected access token without a refresh credential has
            // no recovery path. Do not retain its live queue or durable login.
            if (failedAccessToken != null) withContext(ownerContext) {
                sessionMutex.withLock { if (scope.isActive && login === snapshot) retireLocked(null) }
            }
            return false
        }
        try {
            val result = withTimeout(18_000) { auth.refresh(config, refreshToken) }
            withContext(ownerContext) { sessionMutex.withLock commit@{
                if (!scope.isActive || login.generation != expectedGeneration || login.tokens == null) return@commit false
                if (login !== snapshot) return@commit true
                when (result) {
                    is Lookup.Found -> { replaceLocked(result.value); true }
                    Lookup.Unauthorized -> { retireLocked(null); false }
                    else -> false
                }
            } }
        } catch (_: TimeoutCancellationException) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun <T> authorized(block: suspend () -> Lookup<T>): Lookup<T> {
        val generation = signInGeneration
        val usedToken = tokens?.accessToken
        var result = withTimeout(20_000) { block() }
        if (signInGeneration != generation) return Lookup.Unauthorized
        if (result is Lookup.Unauthorized) {
            if (refreshSession(usedToken,generation) && signInGeneration == generation)
                result = withTimeout(20_000) { block() }
        }
        return if (signInGeneration == generation) result else Lookup.Unauthorized
    }

    /** Establish the positive account identity on the exact token used for the status reply. */
    suspend fun catalogAccountStatus(expectedGeneration: Int,stillWanted: () -> Boolean): Lookup<YandexAccountStatus> =
        readCatalog(expectedGeneration,stillWanted,expectedUid=null,proofFrom={ it.uid }) { it.accountStatus() }

    /** Read-only library/playlist actions bind the OAuth token to this exact captured generation.
     * Each retry is a new captured client for the same generation, not the dynamic panel API.
     * A token rotation must also prove the same viewer UID before it can read a retained collection.
     */
    suspend fun <T> authorizedCatalogRead(expectedGeneration: Int,stillWanted: () -> Boolean = { true },
                                          expectedUid: String? = null,onFound: ((T) -> Unit)? = null,block: suspend (YandexMusic) -> Lookup<T>): Lookup<T> =
        readCatalog(expectedGeneration,stillWanted,expectedUid,proofFrom=null,onFound=onFound,block=block)

    private suspend fun <T> readCatalog(expectedGeneration: Int,stillWanted: () -> Boolean,
                                      expectedUid: String?,proofFrom: ((T) -> String)?,
                                      onFound: ((T) -> Unit)? = null,block: suspend (YandexMusic) -> Lookup<T>): Lookup<T> {
        fun current() = scope.isActive && signInGeneration == expectedGeneration && tokens != null && stillWanted()
        suspend fun attempt(): Pair<String?,Lookup<T>> {
            val snapshot = sessionMutex.withLock { login }
            val access = snapshot.tokens?.accessToken
            if (snapshot.generation != expectedGeneration || access == null || !current())
                return null to Lookup.Unauthorized
            val scoped = YandexMusic(transport,config) {
                val now = login
                access.takeIf { scope.isActive && now === snapshot && stillWanted() }
            }
            val proof = sessionMutex.withLock { catalogAccount }
            val requiredUid = expectedUid ?: proof?.takeIf { it.session.generation == expectedGeneration }?.uid
            // A same-generation token refresh is not proof of account continuity.
            suspend fun verify(uid: String): Boolean = withContext(ownerContext) { sessionMutex.withLock {
                if (login !== snapshot || !current()) return@withLock false
                val previous = catalogAccount?.takeIf { it.session.generation == expectedGeneration }
                if ((requiredUid != null && requiredUid != uid) || (previous != null && previous.uid != uid)) {
                    // A contradictory positive identity invalidates the entire old workspace,
                    // not merely this request. A fresh explicit login is required.
                    retireLocked(null)
                    false
                } else {
                    catalogAccount = CatalogAccountProof(snapshot,uid)
                    true
                }
            } }
            if (requiredUid != null && proofFrom == null) {
                if (proof?.session === snapshot) {
                    if (!verify(proof.uid)) return access to Lookup.Unauthorized
                } else {
                    val status = withTimeout(20_000) { scoped.accountStatus() }
                    if (!current() || login !== snapshot) return access to Lookup.Unauthorized
                    when (status) {
                        is Lookup.Found -> if (!verify(status.value.uid)) return access to Lookup.Unauthorized
                        Lookup.Missing -> return access to Lookup.Missing
                        Lookup.Unauthorized -> return access to Lookup.Unauthorized
                        is Lookup.Retry -> return access to status
                        is Lookup.Invalid -> return access to status
                    }
                }
            }
            val result = withTimeout(20_000) { block(scoped) }
            if (!current() || login !== snapshot) return access to Lookup.Unauthorized
            if (proofFrom != null && result is Lookup.Found && !verify(proofFrom(result.value)))
                return access to Lookup.Unauthorized
            if (result is Lookup.Found && onFound != null) {
                val committed = withContext(ownerContext) { sessionMutex.withLock {
                    if (login !== snapshot || !current()) false
                    else { onFound(result.value); true }
                } }
                if (!committed) return access to Lookup.Unauthorized
            }
            return access to result
        }
        val (used,result) = attempt()
        if (result != Lookup.Unauthorized || used == null || !current()) return result
        if (!refreshSession(used,expectedGeneration) || !current()) return Lookup.Unauthorized
        return attempt().second
    }

    suspend fun requestDeviceCode(deviceId: String): Lookup<YandexDeviceCode> =
        withTimeout(18_000) { auth.requestDeviceCode(config, deviceId) }

    suspend fun pollToken(deviceCode: String): YandexPollOutcome = auth.pollToken(config, deviceCode)

    /** Starts (or replaces) a named job. Starting a new job for a key cancels the previous one. */
    fun launch(key: String, panelScope: CoroutineScope = scope, block: suspend CoroutineScope.() -> Unit): Job {
        jobs.remove(key)?.cancel()
        val job = panelScope.launch(block = block)
        // Bounded named slots, only the UI owner mutates this map. A panel
        // disappearing cancels its own scope, not the persistent OAuth owner.
        jobs[key] = job
        return job
    }

    fun cancel(key: String) {
        jobs.remove(key)?.cancel()
    }

    fun cancelAll() {
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
    }

    suspend fun logout() = withContext(ownerContext) { sessionMutex.withLock {
        if (scope.isActive) retireLocked(null)
    } }

    /** The caller may immediately navigate away; the player owner completes sign-out. */
    fun requestLogout(): Job = scope.launch { logout() }
}
