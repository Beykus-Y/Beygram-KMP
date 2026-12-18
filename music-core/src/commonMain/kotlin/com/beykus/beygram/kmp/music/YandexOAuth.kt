package com.beykus.beygram.kmp.music

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Device code shown to the user; the device secret itself is never printed. */
data class YandexDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int,
) {
    override fun toString(): String =
        "YandexDeviceCode(userCode=$userCode, verificationUrl=$verificationUrl, expiresInSec=$expiresInSec, intervalSec=$intervalSec)"
}

/** OAuth tokens. Never logged or persisted by this module; [toString] is redacted. */
data class YandexTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtMs: Long = 0L,
) {
    override fun toString(): String =
        "YandexTokens(accessToken=<redacted>, refreshToken=${if (refreshToken != null) "<redacted>" else "null"}, expiresAtMs=$expiresAtMs)"
}

sealed interface YandexPollOutcome {
    data class Tokens(val tokens: YandexTokens) : YandexPollOutcome
    data object Pending : YandexPollOutcome
    data object SlowDown : YandexPollOutcome
    data object AccessDenied : YandexPollOutcome
    data object Expired : YandexPollOutcome
    data object NetworkError : YandexPollOutcome
    data class Failed(val status: Int?, val retryAfter: String? = null) : YandexPollOutcome
}

/** OAuth device flow against `oauth.yandex.ru`. Credentials come only from [YandexMusicConfig]. */
class YandexOAuth(
    private val net: MusicTransport,
    private val now: () -> Long = { platformTimeMillis() },
) {
    suspend fun requestDeviceCode(
        config: YandexMusicConfig,
        deviceId: String,
        deviceName: String = "BeyGram",
    ): Lookup<YandexDeviceCode> {
        if (!config.isOAuthConfigured || deviceId.isBlank()) return Lookup.Invalid(null)
        val outcome = net.request(
            method = HttpMethod.Post,
            url = "$YANDEX_OAUTH_BASE/device/code",
            headers = YANDEX_OAUTH_HEADERS,
            body = formEncode(
                mapOf(
                    "client_id" to config.clientId,
                    "device_id" to deviceId,
                    "device_name" to deviceName,
                ),
            ),
            contentType = ContentType.Application.FormUrlEncoded,
        )
        outcome.failureLookup()?.let { return it }
        val response = outcome as? MusicHttpOutcome.Response ?: return Lookup.Retry(null)
        val json = parseObject(response.body) ?: return Lookup.Invalid(response.status)
        val deviceCode = json.textOrNull("device_code")
        val userCode = json.textOrNull("user_code")
        val verificationUrl = json.textOrNull("verification_url")
        if (deviceCode == null || userCode == null || verificationUrl == null) {
            return Lookup.Invalid(response.status)
        }
        return Lookup.Found(
            YandexDeviceCode(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUrl = verificationUrl,
                expiresInSec = (json.intOrNull("expires_in") ?: 300).coerceAtLeast(1),
                intervalSec = (json.intOrNull("interval") ?: 5).coerceAtLeast(1),
            ),
        )
    }

    /** One poll of the token endpoint. Call again after the interval while the outcome is Pending or SlowDown. */
    suspend fun pollToken(config: YandexMusicConfig, deviceCode: String): YandexPollOutcome {
        if (!config.isOAuthConfigured) return YandexPollOutcome.Failed(null)
        val outcome = net.request(
            method = HttpMethod.Post,
            url = "$YANDEX_OAUTH_BASE/token",
            headers = YANDEX_OAUTH_HEADERS,
            body = formEncode(
                mapOf(
                    "grant_type" to "device_code",
                    "code" to deviceCode,
                    "client_id" to config.clientId,
                    "client_secret" to config.clientSecret,
                ),
            ),
            contentType = ContentType.Application.FormUrlEncoded,
        )
        return when (outcome) {
            MusicHttpOutcome.RejectedToken -> YandexPollOutcome.Failed(401)
            MusicHttpOutcome.NetworkError -> YandexPollOutcome.NetworkError
            is MusicHttpOutcome.Response -> when {
                outcome.truncated -> YandexPollOutcome.Failed(outcome.status, outcome.retryAfter)
                outcome.status in 200..299 -> {
                    val tokens = tokensFrom(outcome.body)
                    if (tokens != null) YandexPollOutcome.Tokens(tokens)
                    else YandexPollOutcome.Failed(outcome.status)
                }
                else -> {
                    val error = parseObject(outcome.body)?.textOrNull("error")
                    when (error) {
                        "authorization_pending" -> YandexPollOutcome.Pending
                        "slow_down" -> YandexPollOutcome.SlowDown
                        "access_denied" -> YandexPollOutcome.AccessDenied
                        "expired_token" -> YandexPollOutcome.Expired
                        else -> YandexPollOutcome.Failed(
                            status = outcome.status,
                            retryAfter = outcome.retryAfter.takeIf {
                                outcome.status == 429 || outcome.status == 408 || outcome.status in 500..599
                            },
                        )
                    }
                }
            }
        }
    }

    /** Refreshes an access token. A refused refresh token maps to [Lookup.Unauthorized] (sign in again). */
    suspend fun refresh(config: YandexMusicConfig, refreshToken: String): Lookup<YandexTokens> {
        if (!config.isOAuthConfigured || refreshToken.isBlank()) return Lookup.Invalid(null)
        val outcome = net.request(
            method = HttpMethod.Post,
            url = "$YANDEX_OAUTH_BASE/token",
            headers = YANDEX_OAUTH_HEADERS,
            body = formEncode(
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to refreshToken,
                    "client_id" to config.clientId,
                    "client_secret" to config.clientSecret,
                ),
            ),
            contentType = ContentType.Application.FormUrlEncoded,
        )
        return when (outcome) {
            MusicHttpOutcome.RejectedToken -> Lookup.Unauthorized
            MusicHttpOutcome.NetworkError -> Lookup.Retry(null)
            is MusicHttpOutcome.Response -> when {
                outcome.truncated -> Lookup.Invalid(outcome.status)
                outcome.status in 200..299 -> tokensFrom(outcome.body)?.let { Lookup.Found(it) }
                    ?: Lookup.Invalid(outcome.status)
                outcome.status in 400..403 -> Lookup.Unauthorized
                outcome.status == 429 || outcome.status == 408 || outcome.status in 500..599 ->
                    Lookup.Retry(outcome.status, outcome.retryAfter)
                outcome.status == 404 -> Lookup.Missing
                else -> Lookup.Invalid(outcome.status)
            }
        }
    }

    private fun tokensFrom(body: String): YandexTokens? {
        val json = parseObject(body) ?: return null
        val access = json.textOrNull("access_token") ?: return null
        val refresh = json.textOrNull("refresh_token")
        val expiresIn = json.longOrNull("expires_in") ?: DEFAULT_TOKEN_LIFETIME_SEC
        return YandexTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = now() + expiresIn * 1000L,
        )
    }

    private fun parseObject(body: String): JsonObject? = try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val DEFAULT_TOKEN_LIFETIME_SEC = 30L * 24 * 3600
    }
}
