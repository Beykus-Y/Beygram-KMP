package com.beykus.beygram.kmp.music

import kotlinx.serialization.json.*

internal const val YANDEX_API_BASE = "https://api.music.yandex.net"
internal const val YANDEX_OAUTH_BASE = "https://oauth.yandex.ru"
internal const val YANDEX_CLIENT_HEADER = "YandexMusicAndroid/24024312"
internal const val YANDEX_USER_AGENT = "okhttp/4.12.0"

internal val YANDEX_API_HEADERS: Map<String, String> = mapOf(
    "User-Agent" to YANDEX_USER_AGENT,
    "X-Yandex-Music-Client" to YANDEX_CLIENT_HEADER,
    "Accept" to "application/json",
)

internal val YANDEX_OAUTH_HEADERS: Map<String, String> = mapOf(
    "User-Agent" to YANDEX_USER_AGENT,
)

internal fun JsonObject.textOrNull(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return primitive.contentOrNull?.takeIf { it.isNotBlank() }
}

internal fun JsonObject.boolOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

internal fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

internal fun JsonObject.longOrNull(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

internal fun JsonObject.objOrNull(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arrayOrNull(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonObject.resultObject(): JsonObject = objOrNull("result") ?: this

internal fun <T> Lookup<JsonElement>.parseJson(parse: (JsonElement) -> T): Lookup<T> = when (this) {
    is Lookup.Found -> try {
        Lookup.Found(parse(value))
    } catch (_: IllegalArgumentException) {
        Lookup.Invalid(null)
    }
    is Lookup.Missing -> this
    is Lookup.Unauthorized -> this
    is Lookup.Retry -> this
    is Lookup.Invalid -> this
}

/** Null when the response is a usable 2xx; otherwise the corresponding Lookup failure. */
internal fun MusicHttpOutcome.failureLookup(): Lookup<Nothing>? = when (this) {
    MusicHttpOutcome.RejectedToken -> Lookup.Unauthorized
    MusicHttpOutcome.NetworkError -> Lookup.Retry(null)
    is MusicHttpOutcome.Response -> when {
        truncated -> Lookup.Invalid(status)
        status in 200..299 -> null
        status == 404 -> Lookup.Missing
        status == 401 || status == 403 -> Lookup.Unauthorized
        status == 408 || status == 429 || status in 500..599 -> Lookup.Retry(status, retryAfter)
        else -> Lookup.Invalid(status)
    }
}

/** application/x-www-form-urlencoded body with UTF-8 percent encoding. */
internal fun formEncode(fields: Map<String, String>): String =
    fields.entries.joinToString("&") { (key, value) -> "${formEncodePart(key)}=${formEncodePart(value)}" }

private fun formEncodePart(value: String): String {
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val c = byte.toInt() and 0xFF
        val safe = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '*'.code
        when {
            safe -> out.append(c.toChar())
            c == ' '.code -> out.append('+')
            else -> {
                out.append('%')
                out.append(HEX_UPPER[c ushr 4])
                out.append(HEX_UPPER[c and 15])
            }
        }
    }
    return out.toString()
}

private const val HEX_UPPER = "0123456789ABCDEF"
