package com.beykus.beygram.kmp.ui

/** Keep an initial's visible emoji cluster intact: variation selectors, skin tone,
 * keycaps, regional flags, tag flags, and zero-width-joiner families/professions. */
internal fun avatarInitials(title: String): String = title.trim().split(Regex("\\s+")).take(2)
    .joinToString("") { firstInitialCluster(it).uppercase() }.ifBlank { "?" }

internal expect fun firstInitialCluster(text: String): String

internal fun firstInitialClusterPortable(text: String): String {
    if (text.isEmpty()) return ""
    fun point(i: Int): Int {
        val high = text[i].code
        val low = text.getOrNull(i+1)?.code ?: 0
        return if (high in 0xD800..0xDBFF && low in 0xDC00..0xDFFF)
            0x10000 + ((high-0xD800) shl 10) + (low-0xDC00) else high
    }
    fun step(i: Int) = if (point(i) > 0xffff) 2 else 1
    fun regional(value: Int) = value in 0x1F1E6..0x1F1FF
    fun extends(value: Int): Boolean = when (value) {
        in 0xFE00..0xFE0F, in 0xE0100..0xE01EF, in 0x1F3FB..0x1F3FF, in 0xE0020..0xE007F -> true
        in 0..0xFFFF -> value.toChar().category in setOf(CharCategory.NON_SPACING_MARK,
            CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)
        else -> false
    }
    var end = step(0)
    if (regional(point(0)) && end < text.length && regional(point(end))) end += step(end)
    while (end < text.length) {
        val next = point(end)
        if (extends(next)) end += step(end)
        else if (next == 0x200D && end + 1 < text.length) end += 1 + step(end + 1)
        else break
    }
    return text.substring(0,end)
}
