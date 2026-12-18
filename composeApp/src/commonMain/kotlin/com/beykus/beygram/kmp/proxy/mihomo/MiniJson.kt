package com.beykus.beygram.kmp.proxy.mihomo

/** Small dependency-free JSON reader/writer for mihomo controller replies and vmess links. */
internal object MiniJson {
    private const val MAX_DEPTH = 64

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue(0)
        parser.skipSpace()
        if (!parser.atEnd()) error("Trailing data in JSON")
        return value
    }

    /** Encodes [value] as a strictly escaped JSON string literal. */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    if (c.code < 0x20 || c == '\u2028' || c == '\u2029') {
                        out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(c)
                    }
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= s.length

        fun skipSpace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) error("JSON nesting is too deep")
            skipSpace()
            if (pos >= s.length) error("Unexpected end of JSON")
            return when (val c = s[pos]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> if (c == '-' || c.isDigit()) parseNumber() else error("Unexpected JSON char '$c'")
            }
        }

        private fun expect(word: String) {
            require(s.startsWith(word, pos)) { "Unexpected JSON token" }
            pos += word.length
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++
            val map = linkedMapOf<String, Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (pos < s.length) {
                skipSpace()
                if (pos >= s.length || s[pos] != '"') error("Expected object key in JSON")
                val key = parseString()
                skipSpace()
                require(pos < s.length && s[pos] == ':') { "Expected ':' in JSON" }
                pos++
                map[key] = parseValue(depth + 1)
                skipSpace()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                require(pos < s.length && s[pos] == '}') { "Expected '}' in JSON" }
                pos++
                return map
            }
            error("Unterminated JSON object")
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++
            val list = mutableListOf<Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (pos < s.length) {
                list += parseValue(depth + 1)
                skipSpace()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                require(pos < s.length && s[pos] == ']') { "Expected ']' in JSON" }
                pos++
                return list
            }
            error("Unterminated JSON array")
        }

        private fun parseString(): String {
            require(pos < s.length && s[pos] == '"') { "Expected string in JSON" }
            pos++
            val out = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        require(pos < s.length) { "Bad escape" }
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                require(pos + 4 <= s.length) { "Bad unicode escape" }
                                var code = 0
                                for (i in 0 until 4) {
                                    val digit = s[pos + i].digitToIntOrNull(16)
                                        ?: error("Bad unicode escape")
                                    code = (code shl 4) or digit
                                }
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> error("Unsupported escape in JSON string")
                        }
                    }
                    else -> {
                        if (c.code < 0x20) error("Unescaped control character in JSON string")
                        out.append(c)
                    }
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Double {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length || !s[pos].isDigit()) error("Bad JSON number")
            if (s[pos] == '0') {
                pos++
            } else {
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && s[pos] == '.') {
                pos++
                if (pos >= s.length || !s[pos].isDigit()) error("Bad JSON number")
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || !s[pos].isDigit()) error("Bad JSON number")
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            return s.substring(start, pos).toDoubleOrNull() ?: error("Bad JSON number")
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    fun list(value: Any?): List<Any?>? = value as? List<*>

    fun string(value: Any?): String? = value as? String

    fun number(value: Any?): Double? = (value as? Number)?.toDouble()
}
