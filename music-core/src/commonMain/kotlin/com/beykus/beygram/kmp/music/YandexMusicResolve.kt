package com.beykus.beygram.kmp.music

import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Authenticated account status returned by `/account/status`. */
data class YandexAccountStatus(
    val uid: String,
    val displayName: String,
    val hasPlus: Boolean,
)

internal fun parseYandexAccountStatus(json: JsonElement): YandexAccountStatus {
    val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
    val result = root.resultObject()
    val account = result.objOrNull("account") ?: throw IllegalArgumentException("Missing account")
    val uid = account.textOrNull("uid") ?: throw IllegalArgumentException("Missing uid")
    val displayName = account.textOrNull("displayName") ?: account.textOrNull("login").orEmpty()
    val plus = result.objOrNull("plus")
    val subscription = result.objOrNull("subscription")
    val hasPlus = listOfNotNull(
        plus?.boolOrNull("has_plus"),
        plus?.boolOrNull("hasPlus"),
        subscription?.boolOrNull("has_plus"),
        subscription?.boolOrNull("hasPlus"),
        result.boolOrNull("has_plus"),
        account.boolOrNull("has_plus"),
    ).any { it }
    return YandexAccountStatus(uid = uid, displayName = displayName, hasPlus = hasPlus)
}

private data class DownloadOption(val bitrateKbps: Int, val url: String, val direct: Boolean)

private val ALLOWED_FILE_CODECS = setOf("mp3", "aac", "he-aac", "heaac")

/** Resolves a full, non-preview MP3 stream for a Yandex track. */
internal suspend fun resolveYandexTrack(
    net: MusicTransport,
    token: suspend () -> String?,
    config: YandexMusicConfig,
    id: TrackId,
): Lookup<PlaybackStream> {
    if (id.provider != Provider.YANDEX) return Lookup.Invalid(null)
    val trackId = id.id.substringBefore(':').trim()
    if (trackId.isEmpty() || !trackId.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
        return Lookup.Invalid(null)
    }
    val auth = token() ?: return Lookup.Unauthorized

    val primary = resolveFromDownloadInfo(net, auth, config, trackId)
    when (primary) {
        is Lookup.Found, is Lookup.Unauthorized, is Lookup.Retry -> return primary
        is Lookup.Missing, is Lookup.Invalid -> Unit
    }
    if (!config.isSigningConfigured) return primary
    val fallback = resolveFromFileInfo(net, auth, config, trackId)
    return when (fallback) {
        is Lookup.Found, is Lookup.Unauthorized -> fallback
        is Lookup.Missing, is Lookup.Retry, is Lookup.Invalid ->
            if (primary is Lookup.Missing) fallback else primary
    }
}

private suspend fun resolveFromDownloadInfo(
    net: MusicTransport,
    auth: String,
    config: YandexMusicConfig,
    trackId: String,
): Lookup<PlaybackStream> {
    val response = net.read("$YANDEX_API_BASE/tracks/$trackId/download-info", emptyMap(), auth, YANDEX_API_HEADERS)
    val parsed = response.parseJson { json -> parseDownloadOptions(json) }
    val options = when (parsed) {
        is Lookup.Found -> parsed.value
        is Lookup.Missing -> return parsed
        is Lookup.Unauthorized -> return parsed
        is Lookup.Retry -> return parsed
        is Lookup.Invalid -> return parsed
    }
    val best = options.maxByOrNull { it.bitrateKbps } ?: return Lookup.Missing
    if (best.direct) {
        if (!YandexSigning.isYandexHttps(best.url)) return Lookup.Invalid(null)
        return Lookup.Found(PlaybackStream(best.url, isHls = false, previewOnly = false))
    }
    if (!config.isDownloadInfoConfigured) return Lookup.Invalid(null)
    if (!YandexSigning.isYandexHttps(best.url)) return Lookup.Invalid(null)
    // The download-info XML lives on a storage host and is fetched without the account token.
    val xmlOutcome = net.request(HttpMethod.Get, best.url, token = null, headers = YANDEX_API_HEADERS)
    xmlOutcome.failureLookup()?.let { return it }
    val xmlResponse = xmlOutcome as? MusicHttpOutcome.Response ?: return Lookup.Retry(null)
    val info = YandexSigning.parseDownloadInfo(xmlResponse.body) ?: return Lookup.Invalid(null)
    val link = YandexSigning.directLink(info, config.mp3Salt)
    return Lookup.Found(PlaybackStream(link, isHls = false, previewOnly = false))
}

/** `/get-file-info` signed request. The URL is built from the config key and returned only after validation. */
private suspend fun resolveFromFileInfo(
    net: MusicTransport,
    auth: String,
    config: YandexMusicConfig,
    trackId: String,
): Lookup<PlaybackStream> {
    val timeStamp = (platformTimeMillis() / 1000L).toString()
    val quality = YandexSigning.DEFAULT_QUALITY
    val codecs = YandexSigning.SPECIAL_AUDIO_CODECS
    val transport = YandexSigning.TRANSPORT
    val sign = YandexSigning.fileInfoSign(trackId, timeStamp, quality, codecs, transport, config.signKey)
    val params = mapOf(
        "ts" to timeStamp,
        "trackId" to trackId,
        "quality" to quality,
        "codecs" to codecs,
        "transports" to transport,
        "sign" to sign,
    )
    val response = net.read("$YANDEX_API_BASE/get-file-info", params, auth, YANDEX_API_HEADERS)
    return when (response) {
        is Lookup.Found -> parseFileInfo(response.value, requestedQuality = quality)
        is Lookup.Missing -> response
        is Lookup.Unauthorized -> response
        is Lookup.Retry -> response
        is Lookup.Invalid -> response
    }
}

private fun parseDownloadOptions(json: JsonElement): List<DownloadOption> {
    val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
    val array = root["result"] as? JsonArray ?: return emptyList()
    return array.mapNotNull { entry ->
        val item = entry as? JsonObject ?: return@mapNotNull null
        val codec = item.textOrNull("codec")?.lowercase() ?: return@mapNotNull null
        if (codec != "mp3") return@mapNotNull null
        if (item.boolOrNull("preview") == true) return@mapNotNull null
        val url = item.textOrNull("downloadInfoUrl") ?: item.textOrNull("url") ?: return@mapNotNull null
        DownloadOption(
            bitrateKbps = item.intOrNull("bitrateInKbps") ?: 0,
            url = url,
            direct = item.boolOrNull("direct") == true,
        )
    }
}

private fun parseFileInfo(json: JsonElement, requestedQuality: String): Lookup<PlaybackStream> {
    val root = json as? JsonObject ?: return Lookup.Invalid(null)
    val info = root.resultObject().objOrNull("downloadInfo") ?: root.objOrNull("downloadInfo")
        ?: return Lookup.Invalid(null)
    if (info.boolOrNull("preview") == true || info.boolOrNull("encrypted") == true ||
        hasValue(info, "key") || hasValue(info, "encryptionKey")
    ) {
        return Lookup.Invalid(null)
    }
    val codec = info.textOrNull("codec")?.lowercase() ?: return Lookup.Invalid(null)
    if (codec !in ALLOWED_FILE_CODECS) return Lookup.Invalid(null)
    val quality = info.textOrNull("quality") ?: return Lookup.Invalid(null)
    if (!quality.equals(requestedQuality, ignoreCase = true)) return Lookup.Missing
    val url = info.textOrNull("url") ?: info.arrayOrNull("urls")?.firstNotNullOfOrNull { entry ->
        val primitive = entry as? JsonPrimitive ?: return@firstNotNullOfOrNull null
        if (primitive is JsonNull || !primitive.isString) return@firstNotNullOfOrNull null
        primitive.content.takeIf { it.isNotBlank() }
    } ?: return Lookup.Invalid(null)
    if (!YandexSigning.isYandexHttps(url)) return Lookup.Invalid(null)
    return Lookup.Found(PlaybackStream(url, isHls = false, previewOnly = false))
}

private fun hasValue(obj: JsonObject, key: String): Boolean = obj[key] != null && obj[key] !is JsonNull
