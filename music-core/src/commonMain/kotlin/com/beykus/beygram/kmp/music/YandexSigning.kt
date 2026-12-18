package com.beykus.beygram.kmp.music

/**
 * Configuration of the Yandex Music integration. Nothing here has a real default: values are supplied by the host
 * through the generated build config, environment variables or another secret store and never committed.
 */
data class YandexMusicConfig(
    val clientId: String = "",
    val clientSecret: String = "",
    /** Salt of the download-info direct link (`MP3_SALT`). Never hardcoded. */
    val mp3Salt: String = "",
    /** Key of the legacy `/get-file-info` signature (`SIGN_KEY`). Blank disables the fallback path. */
    val signKey: String = "",
) {
    val isOAuthConfigured: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    val isDownloadInfoConfigured: Boolean get() = mp3Salt.isNotBlank()
    val isSigningConfigured: Boolean get() = signKey.isNotBlank()

    /** Redacted: safe for diagnostics, never prints key material. */
    override fun toString(): String =
        "YandexMusicConfig(oauth=$isOAuthConfigured, downloadInfo=$isDownloadInfoConfigured, signing=$isSigningConfigured)"
}

/**
 * Pure helpers for Yandex Music links and signatures. No platform crypto: the same code runs on Android, JVM and iOS.
 */
object YandexSigning {
    data class DownloadInfo(val host: String, val path: String, val ts: String, val s: String) {
        override fun toString(): String = "DownloadInfo(host=$host, ts=$ts)"
    }

    const val SPECIAL_AUDIO_CODECS: String = "mp3,aac,he-aac"
    const val DEFAULT_QUALITY: String = "nq"
    const val TRANSPORT: String = "raw"

    /** Parses the four fields of a `/download-info` XML document. DOCTYPE/ENTITY declarations are rejected outright. */
    fun parseDownloadInfo(xml: String): DownloadInfo? {
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) return null
        val host = field(xml, "host") ?: return null
        val path = field(xml, "path") ?: return null
        val ts = field(xml, "ts") ?: return null
        val s = field(xml, "s") ?: return null
        // The host is embedded in an https URL; only a plain DNS name is accepted.
        if (!host.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?"))) return null
        if (!path.startsWith("/") || path.any { it.isWhitespace() || it.code < 0x20 } || "://" in path) return null
        if (ts.any { it.isWhitespace() } || s.any { it.isWhitespace() }) return null
        return DownloadInfo(host, path, ts, s)
    }

    private fun field(xml: String, name: String): String? {
        val match = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return null
        return match.groupValues[1].removePrefix("<![CDATA[").removeSuffix("]]>").trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Direct MP3 link built from download-info fields: MD5(salt + path without the leading slash + s). The salt comes
     * from configuration and is never defaulted here.
     */
    fun directLink(info: DownloadInfo, mp3Salt: String): String {
        require(mp3Salt.isNotEmpty()) { "mp3Salt is required" }
        val sign = md5Hex(mp3Salt + info.path.removePrefix("/") + info.s)
        return "https://${info.host}/get-mp3/$sign/${info.ts}${info.path}"
    }

    /**
     * Signature of `/get-file-info`: Base64(HMAC-SHA256(key, ts + trackId + quality + codecs + transport)) with the
     * commas removed; the trailing Base64 character is dropped, as the reference client does for this endpoint only.
     */
    fun fileInfoSign(
        trackId: String,
        timeStamp: String,
        quality: String,
        codecs: String,
        transport: String,
        key: String,
    ): String {
        val message = (timeStamp + trackId + quality + codecs + transport).replace(",", "")
        return hmacSha256Base64(key, message).dropLast(1)
    }

    fun md5Hex(text: String): String = md5Hex(text.encodeToByteArray())

    fun md5Hex(bytes: ByteArray): String {
        val digest = PureCrypto.md5(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4])
            out.append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    fun hmacSha256Base64(key: String, message: String): String =
        base64(PureCrypto.hmacSha256(key.encodeToByteArray(), message.encodeToByteArray()))

    fun base64(bytes: ByteArray): String = PureCrypto.base64(bytes)

    /** True for an https URL on a Yandex host with no userinfo, fragment or non-default port. */
    fun isYandexHttps(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        if (url.any { it == '#' || it == '\\' || it.isWhitespace() || it.code < 0x20 }) return false
        val rest = url.substring("https://".length)
        if (rest.isEmpty()) return false
        val authority = rest.substringBefore('/').substringBefore('?')
        if (authority.isEmpty() || '@' in authority || '[' in authority || ']' in authority) return false
        val host: String
        val port: String?
        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            host = authority.substring(0, colon)
            port = authority.substring(colon + 1)
        } else {
            host = authority
            port = null
        }
        if (port != null && port != "443") return false
        val h = host.lowercase()
        if (h.isEmpty() || h.endsWith(".")) return false
        return h == "yandex.net" || h.endsWith(".yandex.net") || h == "yandex.ru" || h.endsWith(".yandex.ru")
    }

    private const val HEX = "0123456789abcdef"
}

/** Minimal common Kotlin implementation of MD5, SHA-256, HMAC-SHA256 and Base64 (no JVM/Android dependencies). */
internal object PureCrypto {
    private val MD5_K = intArrayOf(
        0xd76aa478L.toInt(), 0xe8c7b756L.toInt(), 0x242070dbL.toInt(), 0xc1bdceeeL.toInt(),
        0xf57c0fafL.toInt(), 0x4787c62aL.toInt(), 0xa8304613L.toInt(), 0xfd469501L.toInt(),
        0x698098d8L.toInt(), 0x8b44f7afL.toInt(), 0xffff5bb1L.toInt(), 0x895cd7beL.toInt(),
        0x6b901122L.toInt(), 0xfd987193L.toInt(), 0xa679438eL.toInt(), 0x49b40821L.toInt(),
        0xf61e2562L.toInt(), 0xc040b340L.toInt(), 0x265e5a51L.toInt(), 0xe9b6c7aaL.toInt(),
        0xd62f105dL.toInt(), 0x02441453L.toInt(), 0xd8a1e681L.toInt(), 0xe7d3fbc8L.toInt(),
        0x21e1cde6L.toInt(), 0xc33707d6L.toInt(), 0xf4d50d87L.toInt(), 0x455a14edL.toInt(),
        0xa9e3e905L.toInt(), 0xfcefa3f8L.toInt(), 0x676f02d9L.toInt(), 0x8d2a4c8aL.toInt(),
        0xfffa3942L.toInt(), 0x8771f681L.toInt(), 0x6d9d6122L.toInt(), 0xfde5380cL.toInt(),
        0xa4beea44L.toInt(), 0x4bdecfa9L.toInt(), 0xf6bb4b60L.toInt(), 0xbebfbc70L.toInt(),
        0x289b7ec6L.toInt(), 0xeaa127faL.toInt(), 0xd4ef3085L.toInt(), 0x04881d05L.toInt(),
        0xd9d4d039L.toInt(), 0xe6db99e5L.toInt(), 0x1fa27cf8L.toInt(), 0xc4ac5665L.toInt(),
        0xf4292244L.toInt(), 0x432aff97L.toInt(), 0xab9423a7L.toInt(), 0xfc93a039L.toInt(),
        0x655b59c3L.toInt(), 0x8f0ccc92L.toInt(), 0xffeff47dL.toInt(), 0x85845dd1L.toInt(),
        0x6fa87e4fL.toInt(), 0xfe2ce6e0L.toInt(), 0xa3014314L.toInt(), 0x4e0811a1L.toInt(),
        0xf7537e82L.toInt(), 0xbd3af235L.toInt(), 0x2ad7d2bbL.toInt(), 0xeb86d391L.toInt(),
    )
    private val MD5_S1 = intArrayOf(7, 12, 17, 22)
    private val MD5_S2 = intArrayOf(5, 9, 14, 20)
    private val MD5_S3 = intArrayOf(4, 11, 16, 23)
    private val MD5_S4 = intArrayOf(6, 10, 15, 21)

    private val SHA256_K = intArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcfL.toInt(), 0xe9b5dba5L.toInt(),
        0x3956c25b, 0x59f111f1, 0x923f82a4L.toInt(), 0xab1c5ed5L.toInt(),
        0xd807aa98L.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1feL.toInt(), 0x9bdc06a7L.toInt(), 0xc19bf174L.toInt(),
        0xe49b69c1L.toInt(), 0xefbe4786L.toInt(), 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152L.toInt(), 0xa831c66dL.toInt(), 0xb00327c8L.toInt(), 0xbf597fc7L.toInt(),
        0xc6e00bf3L.toInt(), 0xd5a79147L.toInt(), 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92eL.toInt(), 0x92722c85L.toInt(),
        0xa2bfe8a1L.toInt(), 0xa81a664bL.toInt(), 0xc24b8b70L.toInt(), 0xc76c51a3L.toInt(),
        0xd192e819L.toInt(), 0xd6990624L.toInt(), 0xf40e3585L.toInt(), 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814L.toInt(), 0x8cc70208L.toInt(),
        0x90befffaL.toInt(), 0xa4506cebL.toInt(), 0xbef9a3f7L.toInt(), 0xc67178f2L.toInt(),
    )

    fun md5(input: ByteArray): ByteArray {
        val msg = padMd5(input)
        var a0 = 0x67452301
        var b0 = 0xefcdab89L.toInt()
        var c0 = 0x98badcfeL.toInt()
        var d0 = 0x10325476
        val m = IntArray(16)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val p = offset + i * 4
                m[i] = (msg[p].toInt() and 0xFF) or
                    ((msg[p + 1].toInt() and 0xFF) shl 8) or
                    ((msg[p + 2].toInt() and 0xFF) shl 16) or
                    ((msg[p + 3].toInt() and 0xFF) shl 24)
            }
            var a = a0
            var b = b0
            var c = c0
            var d = d0
            for (i in 0 until 64) {
                val f: Int
                val g: Int
                when (i ushr 4) {
                    0 -> {
                        f = (b and c) or (b.inv() and d)
                        g = i
                    }
                    1 -> {
                        f = (d and b) or (d.inv() and c)
                        g = (5 * i + 1) and 15
                    }
                    2 -> {
                        f = b xor c xor d
                        g = (3 * i + 5) and 15
                    }
                    else -> {
                        f = c xor (b or d.inv())
                        g = (7 * i) and 15
                    }
                }
                val shift = when (i ushr 4) {
                    0 -> MD5_S1[i and 3]
                    1 -> MD5_S2[i and 3]
                    2 -> MD5_S3[i and 3]
                    else -> MD5_S4[i and 3]
                }
                val sum = a + f + MD5_K[i] + m[g]
                val rotated = (sum shl shift) or (sum ushr (32 - shift))
                a = d
                d = c
                c = b
                b += rotated
            }
            a0 += a
            b0 += b
            c0 += c
            d0 += d
            offset += 64
        }
        val out = ByteArray(16)
        putIntLE(out, 0, a0)
        putIntLE(out, 4, b0)
        putIntLE(out, 8, c0)
        putIntLE(out, 12, d0)
        return out
    }

    private fun padMd5(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val pad = ((56 - (input.size + 1) % 64) + 64) % 64
        val out = ByteArray(input.size + 1 + pad + 8)
        input.copyInto(out, 0)
        out[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            out[out.size - 8 + i] = ((bitLen ushr (8 * i)) and 0xFF).toByte()
        }
        return out
    }

    private fun putIntLE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun sha256(input: ByteArray): ByteArray {
        val msg = padSha256(input)
        val h = intArrayOf(
            0x6a09e667, 0xbb67ae85L.toInt(), 0x3c6ef372, 0xa54ff53aL.toInt(),
            0x510e527f, 0x9b05688cL.toInt(), 0x1f83d9ab, 0x5be0cd19,
        )
        val w = IntArray(64)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val p = offset + i * 4
                w[i] = ((msg[p].toInt() and 0xFF) shl 24) or
                    ((msg[p + 1].toInt() and 0xFF) shl 16) or
                    ((msg[p + 2].toInt() and 0xFF) shl 8) or
                    (msg[p + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val x = w[i - 15]
                val y = w[i - 2]
                val s0 = rotr(x, 7) xor rotr(x, 18) xor (x ushr 3)
                val s1 = rotr(y, 17) xor rotr(y, 19) xor (y ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]
            var b = h[1]
            var c = h[2]
            var d = h[3]
            var e = h[4]
            var f = h[5]
            var g = h[6]
            var hh = h[7]
            for (i in 0 until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + SHA256_K[i] + w[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g
                g = f
                f = e
                e = d + t1
                d = c
                c = b
                b = a
                a = t1 + t2
            }
            h[0] += a
            h[1] += b
            h[2] += c
            h[3] += d
            h[4] += e
            h[5] += f
            h[6] += g
            h[7] += hh
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            val v = h[i]
            out[i * 4] = ((v ushr 24) and 0xFF).toByte()
            out[i * 4 + 1] = ((v ushr 16) and 0xFF).toByte()
            out[i * 4 + 2] = ((v ushr 8) and 0xFF).toByte()
            out[i * 4 + 3] = (v and 0xFF).toByte()
        }
        return out
    }

    private fun padSha256(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val pad = ((56 - (input.size + 1) % 64) + 64) % 64
        val out = ByteArray(input.size + 1 + pad + 8)
        input.copyInto(out, 0)
        out[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            out[out.size - 1 - i] = ((bitLen ushr (8 * i)) and 0xFF).toByte()
        }
        return out
    }

    private fun rotr(value: Int, bits: Int): Int = (value ushr bits) or (value shl (32 - bits))

    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val block = 64
        val k = if (key.size > block) sha256(key) else key
        val ipad = ByteArray(block)
        val opad = ByteArray(block)
        for (i in 0 until block) {
            val kb = if (i < k.size) k[i].toInt() and 0xFF else 0
            ipad[i] = (kb xor 0x36).toByte()
            opad[i] = (kb xor 0x5c).toByte()
        }
        val inner = sha256(ipad + message)
        return sha256(opad + inner)
    }

    fun base64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(alphabet[(triple ushr 18) and 63])
            out.append(alphabet[(triple ushr 12) and 63])
            out.append(if (has1) alphabet[(triple ushr 6) and 63] else '=')
            out.append(if (has2) alphabet[triple and 63] else '=')
            i += 3
        }
        return out.toString()
    }
}
