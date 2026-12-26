package com.beykus.beygram.kmp.proxy.mihomo

/**
 * Compact block-style YAML subset parser and dumper for mihomo profiles.
 * Supports mappings, sequences, flow collections and quoted scalars; enough for mihomo configs.
 * Unsupported YAML features (anchors, aliases, multiline flow collections) fail fast instead of
 * silently truncating a subscription.
 */
internal object MiniYaml {
    private const val MAX_DEPTH = 64
    private val NUMERIC_SCALAR = Regex(
        """^[+-]?(?:0[xX][0-9a-fA-F_]+|0[oO][0-7_]+|0[bB][01_]+|[0-9][0-9_]*(?:\.[0-9_]*)?(?:[eE][+-]?[0-9_]+)?|\.[0-9][0-9_]*(?:[eE][+-]?[0-9_]+)?)$""",
    )
    private val TIMESTAMP_SCALAR = Regex("""^\d{4}-\d{2}-\d{2}(?:[Tt ].*)?$""")
    private val SPECIAL_SCALARS = setOf(
        "true", "false", "null", "~", "yes", "no", "on", "off", "y", "n",
        ".inf", "+.inf", "-.inf", ".nan",
    )

    fun parse(source: String): Any? {
        val lines = preprocess(source)
        if (lines.isEmpty()) return null
        return BlockParser(lines).parseDocument()
    }

    fun dump(value: Any?): String {
        val sb = StringBuilder()
        writeTop(value, sb)
        if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
        return sb.toString()
    }

    private data class Line(val indent: Int, val text: String, val number: Int)

    private fun preprocess(source: String): List<Line> {
        val out = mutableListOf<Line>()
        val rawLines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        rawLines.forEachIndexed { lineIndex, raw ->
            val stripped = stripComment(raw)
            if (stripped.isBlank()) return@forEachIndexed
            val marker = stripped.trim()
            if (marker == "---" || marker == "...") return@forEachIndexed
            var indent = 0
            while (indent < stripped.length && stripped[indent] == ' ') indent++
            if (indent < stripped.length && stripped[indent] == '\t') error("Tabs are not supported in YAML")
            val text = stripped.substring(indent).trimEnd()
            if (text.isEmpty()) return@forEachIndexed
            out += Line(indent, text, lineIndex + 1)
        }
        return out
    }

    private fun stripComment(line: String): String {
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (quote != null) {
                if (quote == '"' && c == '\\') { i += 2; continue }
                if (c == quote) {
                    if (quote == '\'' && i + 1 < line.length && line[i + 1] == '\'') { i += 2; continue }
                    quote = null
                }
            } else {
                if (c == '"' || c == '\'') quote = c
                else if (c == '#' && (i == 0 || line[i - 1].isWhitespace())) return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private class BlockParser(private val lines: List<Line>) {
        private var index = 0

        fun parseDocument(): Any? {
            if (lines.isEmpty()) return null
            val value = parseBlock(lines[0].indent, 0)
            if (index < lines.size) {
                val line = lines[index]
                error("Unsupported YAML structure at line ${line.number}")
            }
            return value
        }

        private fun parseBlock(indent: Int, depth: Int): Any? {
            if (depth > MAX_DEPTH) error("YAML nesting is too deep")
            if (index >= lines.size) return null
            val line = lines[index]
            return if (isSequenceItem(line.text)) parseSequence(indent, depth) else {
                val map = parseMapping(indent, depth)
                map.takeIf { it.isNotEmpty() }
            }
        }

        private fun isSequenceItem(text: String): Boolean = text == "-" || text.startsWith("- ")

        private fun parseSequence(indent: Int, depth: Int): List<Any?> {
            val result = mutableListOf<Any?>()
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent != indent) break
                if (!isSequenceItem(line.text)) break
                val content = line.text.drop(1).trimStart()
                index++
                when {
                    content.isEmpty() -> {
                        if (index < lines.size && lines[index].indent > indent) {
                            result += parseBlock(lines[index].indent, depth + 1)
                        } else result += null
                    }
                    content.startsWith("{") || content.startsWith("[") -> result += FlowParser(content).parseValue()
                    content.startsWith("&") || content.startsWith("*") ->
                        error("YAML anchors and aliases are not supported (line ${line.number})")
                    looksLikeMappingEntry(content) -> {
                        val itemIndent = indent + 2
                        val map = linkedMapOf<String, Any?>()
                        parseMappingEntry(content, itemIndent, map, depth + 1)
                        parseMappingContinuation(itemIndent, map, depth + 1)
                        result += map
                    }
                    else -> result += parseScalar(content)
                }
            }
            return result
        }

        private fun parseMapping(indent: Int, depth: Int): Map<String, Any?> {
            val map = linkedMapOf<String, Any?>()
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent != indent) break
                if (isSequenceItem(line.text)) break
                if (!looksLikeMappingEntry(line.text)) break
                index++
                parseMappingEntry(line.text, indent, map, depth)
            }
            return map
        }

        private fun parseMappingContinuation(indent: Int, map: MutableMap<String, Any?>, depth: Int) {
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent != indent) break
                if (isSequenceItem(line.text)) break
                if (!looksLikeMappingEntry(line.text)) break
                index++
                parseMappingEntry(line.text, indent, map, depth)
            }
        }

        private fun parseMappingEntry(text: String, indent: Int, map: MutableMap<String, Any?>, depth: Int) {
            if (depth > MAX_DEPTH) error("YAML nesting is too deep")
            val split = splitKeyValue(text) ?: error("Unsupported YAML mapping entry: $text")
            val rawKey = split.first.trim()
            if (rawKey.startsWith("&") || rawKey.startsWith("*") || rawKey.startsWith("<<")) {
                error("YAML anchors, aliases and merge keys are not supported")
            }
            val key = unquoteKey(rawKey)
            val rawValue = split.second.trim()
            if (rawValue.startsWith("&") || rawValue.startsWith("*")) {
                error("YAML anchors and aliases are not supported")
            }
            val value: Any? = when {
                rawValue.isEmpty() -> {
                    val next = lines.getOrNull(index)
                    if (next != null && (next.indent > indent || (next.indent == indent && isSequenceItem(next.text)))) {
                        parseBlock(next.indent, depth + 1)
                    } else null
                }
                rawValue == "|" || rawValue == ">" || rawValue == "|-" || rawValue == ">-" ||
                    rawValue == "|+" || rawValue == ">+" -> {
                    val collected = mutableListOf<String>()
                    while (index < lines.size && lines[index].indent > indent) {
                        collected += lines[index].text
                        index++
                    }
                    collected.joinToString(if (rawValue.startsWith(">")) " " else "\n")
                }
                rawValue.startsWith("{") || rawValue.startsWith("[") -> FlowParser(rawValue).parseValue()
                else -> parseScalar(rawValue)
            }
            map[key] = value
        }
    }

    private fun looksLikeMappingEntry(text: String): Boolean = splitKeyValue(text) != null

    private fun splitKeyValue(text: String): Pair<String, String>? {
        var quote: Char? = null
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (quote == '"' && c == '\\') { i += 2; continue }
                if (quote == '\'' && c == '\'' && i + 1 < text.length && text[i + 1] == '\'') { i += 2; continue }
                if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    '[', '{' -> depth++
                    ']', '}' -> depth--
                    ':' -> if (depth == 0 && (i + 1 == text.length || text[i + 1].isWhitespace())) {
                        return text.substring(0, i) to text.substring(i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun unquoteKey(key: String): String =
        if (key.length >= 2 && ((key.first() == '"' && key.last() == '"') || (key.first() == '\'' && key.last() == '\''))) {
            unquote(key)
        } else key

    private fun parseScalar(raw: String): Any? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("&") || text.startsWith("*")) error("YAML anchors and aliases are not supported")
        if (text.startsWith("\"") || text.startsWith("'")) {
            if (text.length < 2 || text.last() != text.first()) error("Unterminated YAML quoted scalar")
            return unquote(text)
        }
        return parsePlainScalar(text)
    }

    private fun parsePlainScalar(text: String): Any? = when (text.lowercase()) {
        "null", "~" -> null
        "true" -> true
        "false" -> false
        else -> text.toLongOrNull()?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it } ?: text
    }

    private fun unquote(text: String): String {
        if (text.length >= 2 && text.first() == '\'' && text.last() == '\'') {
            return text.substring(1, text.length - 1).replace("''", "'")
        }
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') {
            return decodeDoubleQuoted(text.substring(1, text.length - 1))
        }
        return text
    }

    private fun decodeDoubleQuoted(inner: String): String {
        val out = StringBuilder(inner.length)
        var i = 0
        while (i < inner.length) {
            val c = inner[i++]
            if (c != '\\') {
                out.append(c)
                continue
            }
            if (i >= inner.length) error("Unterminated YAML escape")
            when (val e = inner[i++]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                '/' -> out.append('/')
                '0' -> out.append('\u0000')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'u' -> {
                    if (i + 4 > inner.length) error("Bad unicode escape in YAML")
                    var code = 0
                    for (j in 0 until 4) {
                        val digit = inner[i + j].digitToIntOrNull(16) ?: error("Bad unicode escape in YAML")
                        code = (code shl 4) or digit
                    }
                    out.append(code.toChar())
                    i += 4
                }
                else -> error("Unsupported YAML escape \\$e")
            }
        }
        return out.toString()
    }

    private class FlowParser(private val s: String) {
        private var pos = 0

        fun parseValue(): Any? {
            val value = parseValueAt(0)
            skip()
            if (pos < s.length) error("Unsupported trailing content in YAML flow collection")
            return value
        }

        private fun parseValueAt(depth: Int): Any? {
            if (depth > MAX_DEPTH) error("YAML nesting is too deep")
            skip()
            if (pos >= s.length) error("Unexpected end of YAML flow collection")
            return when (val c = s[pos]) {
                '{' -> parseMap(depth)
                '[' -> parseList(depth)
                '"', '\'' -> parseQuoted()
                else -> parseBareScalar(",]}")
            }
        }

        private fun parseMap(depth: Int): Map<String, Any?> {
            pos++
            val map = linkedMapOf<String, Any?>()
            skip()
            if (peek() == '}') { pos++; return map }
            while (pos < s.length) {
                skip()
                if (pos >= s.length) error("Multiline YAML flow collections are not supported")
                val key = when (peek()) {
                    '"', '\'' -> parseQuoted()
                    else -> {
                        val start = pos
                        while (pos < s.length && s[pos] != ':' && s[pos] != '}' && s[pos] != ',' && s[pos] != ']') pos++
                        if (pos >= s.length) error("Unsupported trailing content in YAML flow collection")
                        s.substring(start, pos).trim()
                    }
                }
                skip()
                if (peek() != ':') error("Expected ':' in YAML flow mapping")
                pos++
                skip()
                val value = if (peek() == ',' || peek() == '}') null else parseValueAt(depth + 1)
                if (key.startsWith("&") || key.startsWith("*") || key.startsWith("<<") || key.startsWith('*')) {
                    error("YAML anchors, aliases and merge keys are not supported")
                }
                map[key] = value
                skip()
                when (peek()) {
                    ',' -> {
                        pos++
                        skip()
                        if (peek() == '}') { pos++; return map }
                        continue
                    }
                    '}' -> { pos++; return map }
                    null -> error("Multiline YAML flow collections are not supported")
                    else -> error("Unexpected character '${peek()}' in YAML flow mapping")
                }
            }
            error("Multiline YAML flow collections are not supported")
        }

        private fun parseList(depth: Int): List<Any?> {
            pos++
            val list = mutableListOf<Any?>()
            skip()
            if (peek() == ']') { pos++; return list }
            while (pos < s.length) {
                list += parseValueAt(depth + 1)
                skip()
                when (peek()) {
                    ',' -> {
                        pos++
                        skip()
                        if (peek() == ']') { pos++; return list }
                        continue
                    }
                    ']' -> { pos++; return list }
                    null -> error("Multiline YAML flow collections are not supported")
                    else -> error("Unexpected character '${peek()}' in YAML flow sequence")
                }
            }
            error("Multiline YAML flow collections are not supported")
        }

        private fun parseQuoted(): String {
            val quote = s[pos++]
            if (quote == '\'') {
                val out = StringBuilder()
                while (pos < s.length) {
                    val c = s[pos++]
                    if (c == '\'') {
                        if (pos < s.length && s[pos] == '\'') { out.append('\''); pos++; continue }
                        return out.toString()
                    }
                    out.append(c)
                }
                error("Unterminated YAML string")
            }
            val start = pos
            while (pos < s.length) {
                val c = s[pos]
                if (c == '\\') {
                    if (pos + 1 >= s.length) error("Unterminated YAML string")
                    pos += 2
                    continue
                }
                if (c == '"') {
                    val inner = s.substring(start, pos)
                    pos++
                    return decodeDoubleQuoted(inner)
                }
                pos++
            }
            error("Unterminated YAML string")
        }

        private fun parseBareScalar(terminators: String): Any? {
            skip()
            val start = pos
            var depth = 0
            while (pos < s.length) {
                val c = s[pos]
                if (c == '{' || c == '[') depth++
                if (c == '}' || c == ']') {
                    if (depth == 0 && c in terminators) break
                    if (depth > 0) depth--
                }
                if (c == ',' && depth == 0 && ',' in terminators) break
                pos++
            }
            val raw = s.substring(start, pos).trim()
            if (raw.startsWith("&") || raw.startsWith("*")) error("YAML anchors and aliases are not supported")
            return parsePlainScalar(raw)
        }

        private fun skip() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? = if (pos < s.length) s[pos] else null
    }

    private fun writeTop(value: Any?, sb: StringBuilder) {
        when (value) {
            is Map<*, *> -> writeMapEntries(value.entries.toList(), 0, sb, null)
            is List<*> -> writeList(value, 0, sb)
            null -> sb.append("null\n")
            else -> { sb.append(scalar(value)); sb.append('\n') }
        }
    }

    private fun writeMapEntries(
        entries: List<Map.Entry<*, *>>,
        indent: Int,
        sb: StringBuilder,
        firstPrefix: String?,
    ) {
        var prefix = firstPrefix
        for ((k, v) in entries) {
            val key = dumpKey(k?.toString() ?: "null")
            if (prefix != null) {
                sb.append(prefix)
                prefix = null
            } else {
                appendIndent(sb, indent)
            }
            when {
                v is Map<*, *> && v.isNotEmpty() -> {
                    sb.append(key).append(":\n")
                    writeMapEntries(v.entries.toList(), indent + 2, sb, null)
                }
                v is List<*> && v.isNotEmpty() -> {
                    sb.append(key).append(":\n")
                    writeList(v, indent + 2, sb)
                }
                v is Map<*, *> -> sb.append(key).append(": {}\n")
                v is List<*> -> sb.append(key).append(": []\n")
                v == null -> sb.append(key).append(": null\n")
                else -> sb.append(key).append(": ").append(scalar(v)).append('\n')
            }
        }
    }

    private fun writeList(list: List<*>, indent: Int, sb: StringBuilder) {
        for (item in list) {
            when {
                item is Map<*, *> && item.isNotEmpty() -> {
                    val entries = item.entries.toList()
                    val first = entries.first()
                    val firstKey = dumpKey(first.key?.toString() ?: "null")
                    val v = first.value
                    when {
                        v is Map<*, *> && v.isNotEmpty() -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(":\n")
                            writeMapEntries(v.entries.toList(), indent + 4, sb, null)
                        }
                        v is List<*> && v.isNotEmpty() -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(":\n")
                            writeList(v, indent + 4, sb)
                        }
                        v is Map<*, *> -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(": {}\n")
                        }
                        v is List<*> -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(": []\n")
                        }
                        v == null -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(": null\n")
                        }
                        else -> {
                            appendIndent(sb, indent)
                            sb.append("- ").append(firstKey).append(": ").append(scalar(v)).append('\n')
                        }
                    }
                    if (entries.size > 1) {
                        // Remaining keys are indented 2 spaces deeper than the dash.
                        val rest = entries.drop(1)
                        val pad = indent + 2
                        for ((rk, rv) in rest) {
                            val key = dumpKey(rk?.toString() ?: "null")
                            when {
                                rv is Map<*, *> && rv.isNotEmpty() -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(":\n")
                                    writeMapEntries(rv.entries.toList(), pad + 2, sb, null)
                                }
                                rv is List<*> && rv.isNotEmpty() -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(":\n")
                                    writeList(rv, pad + 2, sb)
                                }
                                rv is Map<*, *> -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(": {}\n")
                                }
                                rv is List<*> -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(": []\n")
                                }
                                rv == null -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(": null\n")
                                }
                                else -> {
                                    appendIndent(sb, pad)
                                    sb.append(key).append(": ").append(scalar(rv)).append('\n')
                                }
                            }
                        }
                    }
                }
                item is Map<*, *> -> {
                    appendIndent(sb, indent)
                    sb.append("- {}\n")
                }
                item is List<*> && item.isNotEmpty() -> {
                    appendIndent(sb, indent)
                    sb.append("-\n")
                    writeList(item, indent + 2, sb)
                }
                item is List<*> -> {
                    appendIndent(sb, indent)
                    sb.append("- []\n")
                }
                item == null -> {
                    appendIndent(sb, indent)
                    sb.append("- null\n")
                }
                else -> {
                    appendIndent(sb, indent)
                    sb.append("- ").append(scalar(item)).append('\n')
                }
            }
        }
    }

    private fun appendIndent(sb: StringBuilder, indent: Int) {
        repeat(indent) { sb.append(' ') }
    }

    private fun dumpKey(key: String): String = if (needsQuotes(key, isKey = true)) quote(key) else key

    private fun scalar(value: Any): String = when (value) {
        is String -> if (needsQuotes(value, isKey = false)) quote(value) else value
        is Boolean -> value.toString()
        is Int, is Long, is Short, is Byte -> value.toString()
        is Double -> when {
            value.isNaN() -> ".nan"
            value == Double.POSITIVE_INFINITY -> ".inf"
            value == Double.NEGATIVE_INFINITY -> "-.inf"
            value == value.toLong().toDouble() -> value.toLong().toString()
            else -> value.toString()
        }
        is Float -> when {
            value.isNaN() -> ".nan"
            value == Float.POSITIVE_INFINITY -> ".inf"
            value == Float.NEGATIVE_INFINITY -> "-.inf"
            else -> value.toString()
        }
        else -> quote(value.toString())
    }

    private fun needsQuotes(text: String, isKey: Boolean): Boolean {
        if (text.isEmpty()) return true
        if (text != text.trim()) return true
        if (text.lowercase() in SPECIAL_SCALARS) return true
        if (text.toLongOrNull() != null || text.toDoubleOrNull() != null) return true
        if (NUMERIC_SCALAR.matches(text)) return true
        if (TIMESTAMP_SCALAR.matches(text)) return true
        if (text.first() in "-?:,[]{}#&*!|>'\"%@`") return true
        if (text.any { it.code < 0x20 || it.code == 0x7F || it == '\u0085' || it == '\u2028' || it == '\u2029' || it == '\uFEFF' }) return true
        if (text.contains(": ") || text.endsWith(":") || text.contains(" #")) return true
        if (!isKey && text.contains(':')) return true
        if (isKey && (text.contains(':') || text.contains('#') || text.contains('{') || text.contains('}'))) return true
        if ('"' in text || '\'' in text) return true
        return false
    }

    private fun quote(text: String): String {
        val out = StringBuilder("\"")
        for (c in text) {
            when (c) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\u0000' -> out.append("\\0")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> {
                    if (c.code < 0x20 || c.code == 0x7F || c == '\u0085' || c == '\u2028' || c == '\u2029' || c == '\uFEFF') {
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
}
