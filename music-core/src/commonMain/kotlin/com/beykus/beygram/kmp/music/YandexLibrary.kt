package com.beykus.beygram.kmp.music

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun parseYandexCover(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.any { it.isWhitespace() || it.code < 0x20 || it == '\\' }) return null
    val lower = value.lowercase()
    if (lower.startsWith("http://")) return null
    val url = if (lower.startsWith("https://")) value else "https://$value"
    return url.replace("%%", "400x400")
}

internal fun parseYandexTrack(o: JsonObject): Track? {
    val id = o.textOrNull("id") ?: return null
    val title = o.textOrNull("title") ?: return null
    if (o.boolOrNull("available") == false) return null
    val artists = o.arrayOrNull("artists")?.mapNotNull { (it as? JsonObject)?.textOrNull("name") }.orEmpty()
    val firstAlbum = o.arrayOrNull("albums")?.firstOrNull() as? JsonObject
    val cover = o.textOrNull("coverUri") ?: firstAlbum?.textOrNull("coverUri")
    return Track(
        id = TrackId(Provider.YANDEX, id),
        title = title,
        artist = artists.joinToString(", "),
        durationMs = o.longOrNull("durationMs"),
        albumId = firstAlbum?.textOrNull("id"),
        artworkUrl = parseYandexCover(cover),
    )
}

data class YandexPlaylist(
    val kind: String,
    val title: String,
    val trackCount: Int = 0,
    val ownerUid: String? = null,
    val ownerName: String? = null,
    val artworkUrl: String? = null,
    val isOwn: Boolean = false,
    val uuid: String? = null,
) {
    /** A kind is only unique within one owner's collection. Never substitute the viewer for an unknown owner. */
    val address: YandexPlaylistAddress? get() = ownerUid?.let { YandexPlaylistAddress(it,kind) }?.takeIf { it.valid }
}

data class YandexPlaylistAddress(val ownerUid: String,val kind: String) {
    val valid get() = safePlaylistSegment(ownerUid) && safePlaylistSegment(kind)
}

private fun safePlaylistSegment(value: String): Boolean = value.length in 1..128 && value != "." && value != ".." && !value.equals("null",ignoreCase=true) &&
    value.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' || it in "-_.~" }

private fun idText(o: JsonObject, key: String): String? {
    val element = o[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    return primitive.content.takeIf { it.isNotBlank() && it != "null" }
}

private fun playlistId(o: JsonObject,key: String): String? {
    val value = o[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || (!value.isString && value.content.toLongOrNull() == null)) return null
    return value.content.takeIf(::safePlaylistSegment)
}

private fun parseYandexPlaylist(o: JsonObject, uid: String, liked: Boolean): YandexPlaylist? {
    val kind = playlistId(o,"kind") ?: return null
    val title = o.textOrNull("title") ?: return null
    val owner = o.objOrNull("owner")
    val nestedUid = owner?.let { playlistId(it,"uid") }
    val flatUid = playlistId(o,"uid")
    val hadOwnerId = o.containsKey("owner") || o.containsKey("uid")
    val explicit = nestedUid ?: flatUid
    val ownerUid = when {
        (o.containsKey("owner") && nestedUid == null) || (o.containsKey("uid") && flatUid == null) -> null
        nestedUid != null && flatUid != null && nestedUid != flatUid -> null
        explicit != null -> explicit.takeIf(::safePlaylistSegment)
        // /users/{uid}/playlists/list is the authenticated owner's own-list read.
        // The follows endpoint is not: an omitted or conflicting owner is unusable there.
        !liked && !hadOwnerId -> uid.takeIf(::safePlaylistSegment)
        else -> null
    }
    return YandexPlaylist(
        kind = kind,
        title = title,
        trackCount = o.intOrNull("trackCount") ?: 0,
        ownerUid = ownerUid,
        ownerName = owner?.textOrNull("name") ?: owner?.textOrNull("login"),
        artworkUrl = parseYandexCover(o.objOrNull("cover")?.textOrNull("uri") ?: o.textOrNull("ogImage")),
        isOwn = ownerUid == uid,
        uuid = o.textOrNull("playlistUuid"),
    )
}

private fun encodePath(value: String): String {
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val c = byte.toInt() and 0xFF
        val safe = c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (safe) out.append(c.toChar()) else {
            out.append('%')
            out.append(HEX[c ushr 4])
            out.append(HEX[c and 15])
        }
    }
    return out.toString()
}

private const val HEX = "0123456789ABCDEF"

internal suspend fun yandexPostForm(
    net: MusicTransport,
    token: suspend () -> String?,
    path: String,
    form: Map<String, String>,
): Lookup<JsonElement> {
    val auth = token() ?: return Lookup.Unauthorized
    val outcome = net.request(
        method = HttpMethod.Post,
        url = "$YANDEX_API_BASE$path",
        token = auth,
        headers = YANDEX_API_HEADERS,
        body = formEncode(form),
        contentType = ContentType.Application.FormUrlEncoded,
    )
    outcome.failureLookup()?.let { return it }
    val response = outcome as? MusicHttpOutcome.Response ?: return Lookup.Retry(null)
    return try {
        Lookup.Found(Json.parseToJsonElement(response.body))
    } catch (_: Exception) {
        Lookup.Invalid(response.status)
    }
}

internal suspend fun yandexSetLiked(
    net: MusicTransport,
    token: suspend () -> String?,
    uid: String,
    trackId: String,
    liked: Boolean,
): Lookup<Unit> {
    if (uid.isBlank() || trackId.isBlank()) return Lookup.Invalid(null)
    val action = if (liked) "add-multiple" else "remove"
    val outcome = net.request(
        method = HttpMethod.Post,
        url = "$YANDEX_API_BASE/users/${encodePath(uid)}/likes/tracks/$action",
        token = token() ?: return Lookup.Unauthorized,
        headers = YANDEX_API_HEADERS,
        body = formEncode(mapOf("track-ids" to trackId)),
        contentType = ContentType.Application.FormUrlEncoded,
    )
    outcome.failureLookup()?.let { return it }
    return Lookup.Found(Unit)
}

internal suspend fun yandexLikedTrackIds(
    net: MusicTransport,
    token: suspend () -> String?,
    uid: String,
): Lookup<List<String>> {
    if (uid.isBlank()) return Lookup.Invalid(null)
    val auth = token() ?: return Lookup.Unauthorized
    return net.read("$YANDEX_API_BASE/users/${encodePath(uid)}/likes/tracks", emptyMap(), auth, YANDEX_API_HEADERS).parseJson { json ->
        val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
        val tracks = root.resultObject().objOrNull("library")?.arrayOrNull("tracks") ?: JsonArray(emptyList())
        tracks.mapNotNull { entry -> (entry as? JsonObject)?.let { idText(it, "id") } }
    }
}

internal suspend fun yandexTracksByIds(
    net: MusicTransport,
    token: suspend () -> String?,
    ids: List<String>,
): Lookup<List<Track>> {
    val cleaned = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleaned.isEmpty()) return Lookup.Found(emptyList())
    val result = ArrayList<Track>(cleaned.size)
    for (chunk in cleaned.chunked(50)) {
        val response = yandexPostForm(net, token, "/tracks", mapOf("track-ids" to chunk.joinToString(",")))
        val json = when (response) {
            is Lookup.Found -> response.value
            is Lookup.Missing -> return response
            is Lookup.Unauthorized -> return response
            is Lookup.Retry -> return response
            is Lookup.Invalid -> return response
        }
        val array = when (json) {
            is JsonArray -> json
            is JsonObject -> (json["result"] as? JsonArray) ?: return Lookup.Invalid(null)
            else -> return Lookup.Invalid(null)
        }
        for (entry in array) {
            parseYandexTrack(entry as? JsonObject ?: continue)?.let(result::add)
        }
    }
    return Lookup.Found(result)
}

internal suspend fun yandexLikedTracks(
    net: MusicTransport,
    token: suspend () -> String?,
    uid: String,
    limit: Int,
): Lookup<List<Track>> {
    val ids = when (val response = yandexLikedTrackIds(net, token, uid)) {
        is Lookup.Found -> response.value.take(limit.coerceAtLeast(0))
        is Lookup.Missing -> return response
        is Lookup.Unauthorized -> return response
        is Lookup.Retry -> return response
        is Lookup.Invalid -> return response
    }
    if (ids.isEmpty()) return Lookup.Found(emptyList())
    val tracks = when (val response = yandexTracksByIds(net, token, ids)) {
        is Lookup.Found -> response.value
        is Lookup.Missing -> return response
        is Lookup.Unauthorized -> return response
        is Lookup.Retry -> return response
        is Lookup.Invalid -> return response
    }
    val byId = tracks.associateBy { it.id.id }
    return Lookup.Found(ids.mapNotNull { byId[it] })
}

internal suspend fun yandexPlaylists(
    net: MusicTransport,
    token: suspend () -> String?,
    uid: String,
    liked: Boolean,
): Lookup<List<YandexPlaylist>> {
    if (uid.isBlank()) return Lookup.Invalid(null)
    val auth = token() ?: return Lookup.Unauthorized
    val path = if (liked) "/users/${encodePath(uid)}/likes/playlists" else "/users/${encodePath(uid)}/playlists/list"
    return net.read("$YANDEX_API_BASE$path", emptyMap(), auth, YANDEX_API_HEADERS).parseJson { json ->
        val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
        val array = root["result"] as? JsonArray ?: throw IllegalArgumentException("Missing result")
        array.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            val target = if (liked) item.objOrNull("playlist") ?: item else item
            parseYandexPlaylist(target, uid, liked)
        }
    }
}

internal suspend fun yandexPlaylistTracks(
    net: MusicTransport,
    token: suspend () -> String?,
    uid: String,
    kind: String,
): Lookup<List<Track>> {
    if (!YandexPlaylistAddress(uid,kind).valid) return Lookup.Invalid(null)
    val auth = token() ?: return Lookup.Unauthorized
    return net.read("$YANDEX_API_BASE/users/${encodePath(uid)}/playlists/${encodePath(kind)}", emptyMap(), auth, YANDEX_API_HEADERS).parseJson { json ->
        val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
        val result = root.resultObject()
        // Some responses omit the header. If they do name a different playlist,
        // refuse the rows instead of displaying another collection under this title.
        val reportedKind = playlistId(result,"kind")
        val ownerObject = result.objOrNull("owner")
        val nestedOwner = ownerObject?.let { playlistId(it,"uid") }
        val flatOwner = playlistId(result,"uid")
        require(!result.containsKey("kind") || reportedKind == kind) { "Unexpected playlist kind" }
        require((!result.containsKey("owner") || nestedOwner == uid) &&
            (!result.containsKey("uid") || flatOwner == uid)) { "Unexpected playlist owner" }
        val items = result.arrayOrNull("tracks") ?: JsonArray(emptyList())
        items.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            parseYandexTrack(item.objOrNull("track") ?: item)
        }
    }
}

/** Stable library albums and their native disc-ordered track page. */
data class YandexAlbum(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val year: Int? = null,
    val trackCount: Int? = null,
    val artworkUrl: String? = null,
) {
    val artist: String get() = artists.joinToString(", ")
}

data class YandexAlbumDetails(
    val album: YandexAlbum,
    val volumes: List<List<Track>>,
    val genre: String? = null,
    val labels: List<String> = emptyList(),
) {
    val tracks: List<Track> get() = volumes.flatten()
}

fun validYandexAlbumId(id: String): Boolean = safePlaylistSegment(id)

private const val MAX_LIKED_ALBUMS = 256
private const val MAX_ALBUM_VOLUMES = 64
private const val MAX_ALBUM_TRACK_ROWS = 512

private fun JsonObject.albumText(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString && it !is JsonNull }
        ?.content?.takeIf { it.isNotBlank() }

private fun parseYandexAlbum(o: JsonObject): YandexAlbum? {
    val id = playlistId(o, "id") ?: return null
    val title = o.albumText("title") ?: return null
    return YandexAlbum(
        id = id,
        title = title,
        artists = o.arrayOrNull("artists").orEmpty().mapNotNull { (it as? JsonObject)?.albumText("name") },
        year = o.intOrNull("year")?.takeIf { it > 0 },
        trackCount = o.intOrNull("trackCount")?.takeIf { it >= 0 },
        artworkUrl = parseYandexCover(o.albumText("coverUri")),
    )
}

/** Original Stable library uses rich=true and accepts both wrapped and direct
 * album rows. Never default an invalid album ID to a different collection. */
internal suspend fun yandexLikedAlbums(
    net: MusicTransport, token: suspend () -> String?, uid: String,
): Lookup<List<YandexAlbum>> {
    if (!safePlaylistSegment(uid)) return Lookup.Invalid(null)
    val auth = token() ?: return Lookup.Unauthorized
    return net.read("$YANDEX_API_BASE/users/${encodePath(uid)}/likes/albums",
        mapOf("rich" to "true"), auth, YANDEX_API_HEADERS).parseJson { json ->
        val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
        val rows = root["result"] as? JsonArray ?: throw IllegalArgumentException("Missing result")
        // The current shelf is not paginated; reject oversized input rather
        // than misrepresent a truncated list as the complete library.
        require(rows.size <= MAX_LIKED_ALBUMS) { "Too many albums" }
        val albums = rows.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            val album = if (item.containsKey("album")) item.objOrNull("album") ?: return@mapNotNull null
                else item
            parseYandexAlbum(album)
        }.distinctBy { it.id }
        require(rows.isEmpty() || albums.isNotEmpty()) { "Invalid album library" }
        albums
    }
}

/** Real album metadata and disc volumes. Bind the response to the explicit
 * requested ID before exposing any tracks; no download/resolve in this read. */
internal suspend fun yandexAlbumDetails(
    net: MusicTransport, token: suspend () -> String?, albumId: String,
): Lookup<YandexAlbumDetails> {
    if (!validYandexAlbumId(albumId)) return Lookup.Invalid(null)
    val auth = token() ?: return Lookup.Unauthorized
    return net.read("$YANDEX_API_BASE/albums/${encodePath(albumId)}/with-tracks",
        emptyMap(), auth, YANDEX_API_HEADERS).parseJson { json ->
        val root = json as? JsonObject ?: throw IllegalArgumentException("Expected object")
        val result = root.objOrNull("result") ?: throw IllegalArgumentException("Missing result")
        val album = parseYandexAlbum(result) ?: throw IllegalArgumentException("Invalid album")
        require(album.id == albumId) { "Unexpected album id" }
        val discs = result.arrayOrNull("volumes") ?: throw IllegalArgumentException("Missing album volumes")
        require(discs.size <= MAX_ALBUM_VOLUMES) { "Too many volumes" }
        var totalRows = 0
        var validRows = 0
        val volumes = discs.map { disc ->
            val rows = disc as? JsonArray ?: throw IllegalArgumentException("Invalid volume")
            totalRows += rows.size
            require(totalRows <= MAX_ALBUM_TRACK_ROWS) { "Too many album tracks" }
            rows.mapNotNull { raw ->
                val row = raw as? JsonObject ?: return@mapNotNull null
                // Reuse the same availability/parser policy as the existing catalog;
                // do not introduce track ids that could name arbitrary paths.
                val id = playlistId(row, "id") ?: return@mapNotNull null
                val available = row.boolOrNull("available")
                if (row.containsKey("available") && available == null) return@mapNotNull null
                // A structurally valid unavailable stub may omit its title.
                if (available == false) {
                    validRows++
                    return@mapNotNull null
                }
                if (row.albumText("title") == null) return@mapNotNull null
                val track = parseYandexTrack(row)?.takeIf { it.id.id == id } ?: return@mapNotNull null
                validRows++
                if (track.albumId == null) track.copy(albumId = album.id) else track
            }
        }
        require(totalRows == 0 || validRows > 0) { "Invalid album tracks" }
        val labels = result.arrayOrNull("labels").orEmpty().mapNotNull { label ->
            when (label) {
                is JsonObject -> label.albumText("name")
                is JsonPrimitive -> label.content.takeIf { label.isString && it.isNotBlank() }
                else -> null
            }
        }
        YandexAlbumDetails(album, volumes, result.albumText("genre"), labels)
    }
}

// ---------------------------------------------------------------------------
// «Моя волна» settings (ported from BeyGram YandexWaveSettings.kt / WaveCatalog.kt)
// ---------------------------------------------------------------------------

data class YandexWaveSettings(
    val activity: Activity = Activity.NONE,
    val mood: Mood = Mood.DEFAULT,
    val character: Character = Character.DEFAULT,
    val language: Language = Language.DEFAULT,
) {
    enum class Activity(val seed: String?) {
        NONE(null),
        WORK("activity:work"),
        FOCUS("activity:focus"),
        WORKOUT("activity:workout"),
        RELAX("activity:relax"),
    }

    enum class Mood(val seed: String?) {
        DEFAULT(null),
        CALM("settingMoodEnergy:calm"),
        ENERGETIC("settingMoodEnergy:energetic"),
    }

    enum class Character(val seed: String?) {
        DEFAULT(null),
        DISCOVER("settingDiversity:discover"),
        POPULAR("settingDiversity:popular"),
    }

    enum class Language(val seed: String?) {
        DEFAULT(null),
        RUSSIAN("settingLanguage:russian"),
        FOREIGN("settingLanguage:not-russian"),
    }

    /** Seeds of a radio starting from [base] with these settings, in a fixed order. */
    fun seeds(base: String = YandexWave.MY_WAVE_SEED): List<String> =
        listOfNotNull(base, activity.seed, mood.seed, character.seed, language.seed)

    /** Text kept per account: `group=value` pairs joined by `;`. */
    fun encode(): String = listOf(
        "activity=${activity.name}",
        "mood=${mood.name}",
        "character=${character.name}",
        "language=${language.name}",
    ).joinToString(";")

    companion object {
        val DEFAULTS = YandexWaveSettings()

        fun decode(text: String?): YandexWaveSettings {
            if (text.isNullOrBlank()) return DEFAULTS
            val values = text.split(';').mapNotNull { pair ->
                pair.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
            }.toMap()
            return YandexWaveSettings(
                activity = enumOr(values["activity"], Activity.NONE),
                mood = enumOr(values["mood"], Mood.DEFAULT),
                character = enumOr(values["character"], Character.DEFAULT),
                language = enumOr(values["language"], Language.DEFAULT),
            )
        }

        private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: default
    }
}

data class YandexWaveSettingValue(
    val id: String,
    val title: String,
    val seed: String?,
    val unspecified: Boolean = false,
)

data class YandexWaveSettingGroup(val id: String, val title: String, val values: List<YandexWaveSettingValue>)

data class YandexWaveCatalog(val groups: List<YandexWaveSettingGroup>, val serializedSeed: String? = null)

fun YandexWaveCatalog.seedsFor(choice: Map<String, String>): List<String> =
    groups.mapNotNull { group -> choice[group.id]?.let { id -> group.values.firstOrNull { it.id == id }?.seed } }

fun YandexWaveCatalog.titlesFor(choice: Map<String, String>): List<String> =
    groups.mapNotNull { group ->
        val id = choice[group.id] ?: return@mapNotNull null
        val value = group.values.firstOrNull { it.id == id } ?: return@mapNotNull null
        if (value.unspecified || value.seed == null) null else value.title
    }

internal fun parseYandexWaveCatalog(json: JsonElement): YandexWaveCatalog? {
    val root = json as? JsonObject ?: return null
    val result = root.resultObject()
    val groups = mutableListOf<YandexWaveSettingGroup>()
    val blocks = result.arrayOrNull("blocks")
    if (blocks != null) {
        for (blockEl in blocks) {
            val block = blockEl as? JsonObject ?: continue
            if (block.textOrNull("type") != "contexts") continue
            val items = block.arrayOrNull("items") ?: continue
            val values = items.mapNotNull { itemEl ->
                val item = itemEl as? JsonObject ?: return@mapNotNull null
                val idObj = item.objOrNull("id")
                val idType = idObj?.textOrNull("type")
                val idTag = idObj?.textOrNull("tag")
                val seed = if (idType != null && idTag != null) "$idType:$idTag"
                    else item.textOrNull("serializedSeed") ?: item.textOrNull("seed")
                val id = seed ?: idText(item, "id") ?: return@mapNotNull null
                val title = item.textOrNull("name") ?: id
                YandexWaveSettingValue(id = id, title = title, seed = seed, unspecified = false)
            }
            if (values.isNotEmpty()) {
                groups += YandexWaveSettingGroup(
                    id = "contexts",
                    title = block.textOrNull("title") ?: "Настроение",
                    values = values,
                )
            }
        }
    }
    val restrictions = result.objOrNull("settingRestrictions")
    if (restrictions != null) {
        restrictions.keys.sorted().forEach { key ->
            val group = restrictions.objOrNull(key) ?: return@forEach
            val possible = group.arrayOrNull("possibleValues") ?: return@forEach
            val values = possible.mapNotNull { valueEl ->
                val value = valueEl as? JsonObject ?: return@mapNotNull null
                val unspecified = value.boolOrNull("unspecified") == true
                val rawSeed = value.textOrNull("serializedSeed") ?: value.textOrNull("seed")
                val id = value.textOrNull("id") ?: value.textOrNull("value") ?: rawSeed
                    ?: value.textOrNull("name")?.takeIf { unspecified } ?: return@mapNotNull null
                YandexWaveSettingValue(
                    id = id,
                    title = value.textOrNull("name") ?: id,
                    seed = if (unspecified) null else rawSeed,
                    unspecified = unspecified,
                )
            }
            if (values.isNotEmpty()) {
                groups += YandexWaveSettingGroup(id = key, title = group.textOrNull("name") ?: key, values = values)
            }
        }
    }
    if (groups.isEmpty() && restrictions == null) return null
    return YandexWaveCatalog(groups = groups, serializedSeed = result.textOrNull("serializedSeed"))
}

internal suspend fun yandexWaveSettings(net: MusicTransport, token: suspend () -> String?): Lookup<YandexWaveCatalog> {
    val auth = token() ?: return Lookup.Unauthorized
    return net.read("$YANDEX_API_BASE/rotor/wave/settings", emptyMap(), auth, YANDEX_API_HEADERS).parseJson { json ->
        parseYandexWaveCatalog(json) ?: throw IllegalArgumentException("Invalid wave settings")
    }
}
