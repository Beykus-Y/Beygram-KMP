package com.beykus.beygram.kmp.proxy.mihomo

/** Small dependency-free JSON reader for mihomo controller replies and vmess links. */
internal object MiniJson {
    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipSpace()
        return value
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun skipSpace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipSpace()
            if (pos >= s.length) error("Unexpected end of JSON")
            return when (val c = s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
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

        private fun parseObject(): Map<String, Any?> {
            pos++
            val map = linkedMapOf<String, Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (pos < s.length) {
                skipSpace()
                val key = parseString()
                skipSpace()
                require(pos < s.length && s[pos] == ':') { "Expected ':' in JSON" }
                pos++
                map[key] = parseValue()
                skipSpace()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                require(pos < s.length && s[pos] == '}') { "Expected '}' in JSON" }
                pos++
                break
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++
            val list = mutableListOf<Any?>()
            skipSpace()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (pos < s.length) {
                list += parseValue()
                skipSpace()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                require(pos < s.length && s[pos] == ']') { "Expected ']' in JSON" }
                pos++
                break
            }
            return list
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
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: 0
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> out.append(e)
                        }
                    }
                    else -> out.append(c)
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Double {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            return s.substring(start, pos).toDouble()
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    fun list(value: Any?): List<Any?>? = value as? List<*>

    fun string(value: Any?): String? = value as? String

    fun number(value: Any?): Double? = (value as? Number)?.toDouble()
}
