package com.beykus.beygram.kmp.proxy.mihomo

/**
 * Compact block-style YAML subset parser and dumper for mihomo profiles.
 * Supports mappings, sequences, flow collections and quoted scalars; enough for mihomo configs.
 */
internal object MiniYaml {
    fun parse(source: String): Any? {
        val lines = preprocess(source)
        if (lines.isEmpty()) return null
        val parser = BlockParser(lines)
        return parser.parseBlock(0, lines[0].indent)
    }

    fun dump(value: Any?): String {
        val sb = StringBuilder()
        writeTop(value, sb)
        if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
        return sb.toString()
    }

    private data class Line(val indent: Int, val text: String)

    private fun preprocess(source: String): List<Line> {
        val out = mutableListOf<Line>()
        for (raw in source.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val stripped = stripComment(raw)
            if (stripped.isBlank()) continue
            if (stripped.trim() == "---" || stripped.trim() == "...") continue
            var indent = 0
            while (indent < stripped.length && stripped[indent] == ' ') indent++
            if (indent < stripped.length && stripped[indent] == '\t') error("Tabs are not supported in YAML")
            val text = stripped.substring(indent).trimEnd()
            if (text.isEmpty()) continue
            out += Line(indent, text)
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

        fun parseBlock(start: Int, indent: Int): Any? {
            index = start
            if (index >= lines.size) return null
            val line = lines[index]
            return if (isSequenceItem(line.text)) parseSequence(indent) else {
                val map = parseMapping(indent)
                map.takeIf { it.isNotEmpty() }
            }
        }

        private fun isSequenceItem(text: String): Boolean = text == "-" || text.startsWith("- ")

        private fun parseSequence(indent: Int): List<Any?> {
            val result = mutableListOf<Any?>()
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent < indent) break
                if (line.indent > indent) break
                if (!isSequenceItem(line.text)) break
                val content = line.text.drop(1).trimStart()
                index++
                when {
                    content.isEmpty() -> {
                        if (index < lines.size && lines[index].indent > indent) {
                            result += parseBlock(index, lines[index].indent)
                        } else result += null
                    }
                    content.startsWith("{") || content.startsWith("[") -> result += FlowParser(content).parseValue()
                    looksLikeMappingEntry(content) -> {
                        val itemIndent = indent + 2
                        val map = linkedMapOf<String, Any?>()
                        parseMappingEntry(content, itemIndent, map)
                        parseMappingContinuation(itemIndent, map)
                        result += map
                    }
                    else -> result += parseScalar(content)
                }
            }
            return result
        }

        private fun parseMapping(indent: Int): Map<String, Any?> {
            val map = linkedMapOf<String, Any?>()
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent < indent) break
                if (line.indent > indent) break
                if (isSequenceItem(line.text)) break
                if (!looksLikeMappingEntry(line.text)) break
                index++
                parseMappingEntry(line.text, indent, map)
            }
            return map
        }

        private fun parseMappingContinuation(indent: Int, map: MutableMap<String, Any?>) {
            while (index < lines.size) {
                val line = lines[index]
                if (line.indent < indent) break
                if (line.indent > indent) break
                if (isSequenceItem(line.text)) break
                if (!looksLikeMappingEntry(line.text)) break
                index++
                parseMappingEntry(line.text, indent, map)
            }
        }

        private fun parseMappingEntry(text: String, indent: Int, map: MutableMap<String, Any?>) {
            val split = splitKeyValue(text) ?: return
            val key = unquoteKey(split.first.trim())
            val rawValue = split.second.trim()
            val value: Any? = when {
                rawValue.isEmpty() -> {
                    if (index < lines.size && lines[index].indent > indent) {
                        parseBlock(index, lines[index].indent)
                    } else null
                }
                rawValue == "|" || rawValue == ">" || rawValue == "|-" || rawValue == ">-" -> {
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
        if (text.startsWith("\"") || text.startsWith("'")) return unquote(text)
        return when (text.lowercase()) {
            "null", "~" -> null
            "true" -> true
            "false" -> false
            else -> {
                val intValue = text.toLongOrNull()
                if (intValue != null) {
                    if (intValue in Int.MIN_VALUE..Int.MAX_VALUE) intValue.toInt() else intValue
                } else text
            }
        }
    }

    private fun unquote(text: String): String {
        if (text.length >= 2 && text.first() == '\'' && text.last() == '\'') {
            return text.substring(1, text.length - 1).replace("''", "'")
        }
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') {
            val inner = text.substring(1, text.length - 1)
            val out = StringBuilder()
            var i = 0
            while (i < inner.length) {
                val c = inner[i++]
                if (c == '\\' && i < inner.length) {
                    when (val e = inner[i++]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        'u' -> {
                            if (i + 4 <= inner.length) {
                                val code = inner.substring(i, i + 4).toIntOrNull(16)
                                if (code != null) { out.append(code.toChar()); i += 4 } else out.append("\\u")
                            } else out.append("\\u")
                        }
                        else -> out.append(e)
                    }
                } else out.append(c)
            }
            return out.toString()
        }
        return text
    }

    private class FlowParser(private val s: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skip()
            if (pos >= s.length) return null
            return when (val c = s[pos]) {
                '{' -> parseMap()
                '[' -> parseList()
                '"', '\'' -> parseQuoted()
                else -> parseBareScalar(terminators = ",]}")
            }
        }

        private fun parseMap(): Map<String, Any?> {
            pos++
            val map = linkedMapOf<String, Any?>()
            skip()
            if (peek() == '}') { pos++; return map }
            while (pos < s.length) {
                skip()
                val key = when (peek()) {
                    '"', '\'' -> parseQuoted()
                    else -> {
                        val start = pos
                        while (pos < s.length && s[pos] != ':' && s[pos] != '}' && s[pos] != ',') pos++
                        s.substring(start, pos).trim()
                    }
                }
                skip()
                if (peek() == ':') pos++
                skip()
                val value = if (peek() == ',' || peek() == '}') null else parseValue()
                map[key] = value
                skip()
                when (peek()) {
                    ',' -> { pos++; continue }
                    '}' -> { pos++; break }
                    else -> break
                }
            }
            return map
        }

        private fun parseList(): List<Any?> {
            pos++
            val list = mutableListOf<Any?>()
            skip()
            if (peek() == ']') { pos++; return list }
            while (pos < s.length) {
                list += parseValue()
                skip()
                when (peek()) {
                    ',' -> { pos++; continue }
                    ']' -> { pos++; break }
                    else -> break
                }
            }
            return list
        }

        private fun parseQuoted(): String {
            val quote = s[pos++]
            val start = pos
            val out = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (quote == '"' && c == '\\' && pos < s.length) {
                    val e = s[pos++]
                    when (e) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        else -> { out.append('\\'); out.append(e) }
                    }
                    continue
                }
                if (c == quote) {
                    if (quote == '\'' && pos < s.length && s[pos] == '\'') { out.append('\''); pos++; continue }
                    return out.toString()
                }
                out.append(c)
            }
            return s.substring(start)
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
                    depth--
                }
                if (c == ',' && depth == 0 && ',' in terminators) break
                pos++
            }
            val raw = s.substring(start, pos).trim()
            return when (raw.lowercase()) {
                "null", "~", "" -> null
                "true" -> true
                "false" -> false
                else -> raw.toLongOrNull()?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it } ?: raw
            }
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
        is Double -> if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
        is Float -> value.toString()
        else -> quote(value.toString())
    }

    private fun needsQuotes(text: String, isKey: Boolean): Boolean {
        if (text.isEmpty()) return true
        if (text != text.trim()) return true
        if (text.lowercase() in setOf("true", "false", "null", "~", "yes", "no", "on", "off")) return true
        if (text.toLongOrNull() != null || text.toDoubleOrNull() != null) return true
        if (text.first() in "-?:,[]{}#&*!|>'\"%@`") return true
        if (text.any { it == '\n' || it == '\r' || it == '\t' }) return true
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
                else -> out.append(c)
            }
        }
        out.append('"')
        return out.toString()
    }
}
