package com.beykus.beygram.kmp.proxy.mihomo

/** Base64 and percent-decoding helpers for subscription and proxy URI parsing. */
internal object MihomoBase64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun decodeText(value: String): String? {
        val bytes = decode(value) ?: return null
        return runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
    }

    fun decode(input: String): ByteArray? {
        val cleaned = input.trim().filterNot { it.isWhitespace() }
            .replace('-', '+').replace('_', '/').trimEnd('=')
        if (cleaned.isEmpty()) return ByteArray(0)
        // Base64 never has a length congruent to 1 modulo 4.
        if (cleaned.length % 4 == 1) return null
        val out = ArrayList<Byte>(cleaned.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (c in cleaned) {
            val value = ALPHABET.indexOf(c)
            if (value < 0) return null
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out += ((buffer shr bits) and 0xFF).toByte()
            }
        }
        return out.toByteArray()
    }

    fun encode(text: String): String {
        val bytes = text.encodeToByteArray()
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            out.append(ALPHABET[b0 shr 2])
            out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 shr 4)])
            out.append(if (i + 1 < bytes.size) ALPHABET[((b1 and 0x0F) shl 2) or (b2 shr 6)] else '=')
            out.append(if (i + 2 < bytes.size) ALPHABET[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    /**
     * Percent-decodes [value] at the byte level and interprets the result as UTF-8.
     * Non-ASCII characters are encoded to UTF-8 first, so e.g. `%D0%BF` and literal `п` both survive.
     */
    fun decodeUriPart(value: String): String {
        if ('%' !in value) return value
        val out = ArrayList<Byte>(value.length + 4)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hi = hexDigit(value[i + 1])
                val lo = hexDigit(value[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out += ((hi shl 4) or lo).toByte()
                    i += 3
                    continue
                }
            }
            if (c.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                val encoded = value.substring(i, i + 2).encodeToByteArray()
                for (b in encoded) out += b
                i += 2
            } else {
                val encoded = c.toString().encodeToByteArray()
                for (b in encoded) out += b
                i++
            }
        }
        return runCatching { out.toByteArray().decodeToString(throwOnInvalidSequence = true) }.getOrElse { value }
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
