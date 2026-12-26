package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.platformTimeMillis
import com.beykus.beygram.kmp.music.LyricWord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Persistent key-value storage for the lyrics cache. Keys are already hashed by [LyricsCache]. */
interface LyricsDiskStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

/** In-memory + optional disk cache with TTL. Only found and not-found results are cached. */
class LyricsCache(
    private val disk: LyricsDiskStorage? = null,
    private val maxMemoryEntries: Int = 64,
    private val foundTtlMs: Long = DEFAULT_FOUND_TTL_MS,
    private val notFoundTtlMs: Long = DEFAULT_NOT_FOUND_TTL_MS,
    private val now: () -> Long = { platformTimeMillis() },
) {
    private data class Entry(
        val result: LyricsFetchResult,
        val storedAtMs: Long,
        val ttlMs: Long,
    )

    private val memory = LinkedHashMap<String, Entry>()

    fun get(cacheKey: String, nowMs: Long = now()): LyricsFetchResult? =
        lyricsSynchronized(memory) { getLocked(cacheKey, nowMs) }

    fun put(cacheKey: String, result: LyricsFetchResult, nowMs: Long = now()) =
        lyricsSynchronized(memory) { putLocked(cacheKey, result, nowMs) }

    fun remove(cacheKey: String) = lyricsSynchronized(memory) { removeLocked(cacheKey) }

    fun clear() = lyricsSynchronized(memory) {
        // Also drop persisted entries so cleared memory cannot be resurrected from disk.
        val storage = disk
        if (storage != null) {
            memory.keys.toList().forEach { key -> runCatching { storage.remove(hashKey(key)) } }
        }
        memory.clear()
    }

    private fun getLocked(cacheKey: String, nowMs: Long): LyricsFetchResult? {
        memory[cacheKey]?.let { entry ->
            if (isFresh(entry, nowMs)) {
                memory.remove(cacheKey)
                memory[cacheKey] = entry
                return entry.result
            }
            memory.remove(cacheKey)
        }
        val storage = disk ?: return null
        val raw = runCatching { storage.read(hashKey(cacheKey)) }.getOrNull() ?: return null
        val entry = decodeEntry(raw) ?: run {
            runCatching { storage.remove(hashKey(cacheKey)) }
            return null
        }
        if (!isFresh(entry, nowMs)) {
            runCatching { storage.remove(hashKey(cacheKey)) }
            return null
        }
        putMemory(cacheKey, entry)
        return entry.result
    }

    private fun putLocked(cacheKey: String, result: LyricsFetchResult, nowMs: Long) {
        val ttl = when (result) {
            is LyricsFetchResult.Found -> foundTtlMs
            LyricsFetchResult.NotFound -> notFoundTtlMs
            is LyricsFetchResult.Error -> return
        }
        if (ttl <= 0L) return
        val entry = Entry(result, nowMs, ttl)
        putMemory(cacheKey, entry)
        val storage = disk ?: return
        runCatching {
            val encoded = encodeEntry(entry)
            if (encoded.length <= MAX_RECORD_CHARS) storage.write(hashKey(cacheKey),encoded)
            else storage.remove(hashKey(cacheKey))
        }
    }

    private fun removeLocked(cacheKey: String) {
        memory.remove(cacheKey)
        runCatching { disk?.remove(hashKey(cacheKey)) }
    }

    private fun putMemory(cacheKey: String, entry: Entry) {
        memory.remove(cacheKey)
        memory[cacheKey] = entry
        while (memory.size > maxMemoryEntries.coerceAtLeast(1)) {
            val oldest = memory.keys.firstOrNull() ?: break
            memory.remove(oldest)
        }
    }

    private fun isFresh(entry: Entry, nowMs: Long): Boolean =
        entry.storedAtMs > 0L && entry.ttlMs > 0L && nowMs >= entry.storedAtMs &&
            nowMs - entry.storedAtMs < entry.ttlMs

    private fun encodeEntry(entry: Entry): String {
        val result = entry.result
        val obj = JsonObject(
            buildMap {
                put("version", JsonPrimitive(FORMAT_VERSION))
                put("storedAtMs", JsonPrimitive(entry.storedAtMs))
                put("ttlMs", JsonPrimitive(entry.ttlMs))
                when (result) {
                    is LyricsFetchResult.Found -> {
                        put("kind", JsonPrimitive("found"))
                        put("document", encodeDocument(result.document))
                    }
                    LyricsFetchResult.NotFound -> put("kind", JsonPrimitive("notFound"))
                    is LyricsFetchResult.Error -> put("kind", JsonPrimitive("error"))
                }
            },
        )
        return obj.toString()
    }

    private fun decodeEntry(raw: String): Entry? {
        if (raw.length > MAX_RECORD_CHARS) return null
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        if (obj.int("version") != FORMAT_VERSION) return null
        val storedAt = obj.long("storedAtMs") ?: return null
        val ttl = obj.long("ttlMs") ?: return null
        val result = when (obj.string("kind")) {
            "found" -> {
                val doc = (obj["document"] as? JsonObject)?.let(::decodeDocument) ?: return null
                LyricsFetchResult.Found(doc)
            }
            "notFound" -> LyricsFetchResult.NotFound
            else -> return null
        }
        return Entry(result, storedAt, ttl)
    }

    private fun encodeDocument(doc: LyricsDocument): JsonObject = JsonObject(
        buildMap {
            put("mode", JsonPrimitive(doc.mode.name))
            put("source", JsonPrimitive(doc.source.name))
            val lines = if (doc.isSynced) validatedTimedLines(doc.lines) else doc.withoutWordTimings().lines
            put("lines", JsonArray(lines.map { line ->
                JsonObject(
                    buildMap {
                        put("ts", line.timestampMs?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("text", JsonPrimitive(line.text))
                        if (line.words.isNotEmpty()) put("words",JsonArray(line.words.map(::encodeWord)))
                    },
                )
            }))
            put("plainText", doc.plainText?.let { JsonPrimitive(it) } ?: JsonNull)
            put("title", doc.title?.let { JsonPrimitive(it) } ?: JsonNull)
            put("artist", doc.artist?.let { JsonPrimitive(it) } ?: JsonNull)
            put("copyrightHolder", doc.copyrightHolder?.let { JsonPrimitive(it) } ?: JsonNull)
            put("instrumental", JsonPrimitive(doc.instrumental))
        },
    )

    private fun decodeDocument(obj: JsonObject): LyricsDocument? {
        val mode = runCatching { LyricsMode.valueOf(obj.string("mode").orEmpty()) }.getOrNull() ?: return null
        val source = runCatching { LyricsSource.valueOf(obj.string("source").orEmpty()) }.getOrNull()
            ?: LyricsSource.Unknown
        val lines = (obj["lines"] as? JsonArray)?.mapNotNull { element ->
            val line = element as? JsonObject ?: return@mapNotNull null
            val text = line.string("text") ?: return@mapNotNull null
            val ts = line["ts"]
            val timestamp = if (ts == null || ts is JsonNull) null else (ts as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            LyricsLine(timestamp,text,decodeWords(line,text))
        }.orEmpty()
        return LyricsDocument(
            mode = mode,
            lines = if (mode == LyricsMode.Synced) validatedTimedLines(lines) else lines.map { it.copy(words = emptyList()) },
            plainText = obj.string("plainText"),
            title = obj.string("title"),
            artist = obj.string("artist"),
            source = source,
            copyrightHolder = obj.string("copyrightHolder"),
            instrumental = (obj["instrumental"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false,
        )
    }

    private fun encodeWord(word: LyricWord): JsonObject = JsonObject(mapOf(
        "start" to JsonPrimitive(word.startMs),
        "end" to JsonPrimitive(word.endMs),
        "from" to JsonPrimitive(word.startCharIndex),
        "to" to JsonPrimitive(word.endCharIndexExclusive),
        "background" to JsonPrimitive(word.isBackgroundVocal),
    ))

    /** v1 entries without words remain readable; a malformed word list degrades to line-only. */
    private fun decodeWords(line: JsonObject, text: String): List<LyricWord> {
        val raw = line["words"] as? JsonArray ?: return emptyList()
        if (raw.size > MAX_WORDS_PER_LINE) return emptyList()
        val words = ArrayList<LyricWord>(raw.size)
        for (element in raw) {
            val obj = element as? JsonObject ?: return emptyList()
            val start = obj.long("start") ?: return emptyList()
            val end = obj.long("end") ?: return emptyList()
            val from = obj.int("from") ?: return emptyList()
            val to = obj.int("to") ?: return emptyList()
            val background = (obj["background"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            words += LyricWord.validated(text,start,end,from,to,background) ?: return emptyList()
        }
        return words
    }

    private fun JsonObject.string(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.contentOrNull
    }

    private fun JsonObject.long(key: String): Long? = string(key)?.toLongOrNull()
    private fun JsonObject.int(key: String): Int? = string(key)?.toIntOrNull()

    companion object {
        const val DEFAULT_FOUND_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val DEFAULT_NOT_FOUND_TTL_MS = 6L * 60 * 60 * 1000
        private const val FORMAT_VERSION = 1
        private const val MAX_RECORD_CHARS = 2 * 1024 * 1024

        internal fun hashKey(key: String): String {
            var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
            for (byte in key.encodeToByteArray()) {
                hash = hash xor (byte.toLong() and 0xFF)
                hash *= 1099511628211L
            }
            return hash.toULong().toString(16).padStart(16, '0')
        }
    }
}
