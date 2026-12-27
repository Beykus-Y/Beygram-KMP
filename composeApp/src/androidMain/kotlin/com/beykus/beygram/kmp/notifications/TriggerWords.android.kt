package com.beykus.beygram.kmp.notifications

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

internal actual val triggerWordsSupported = true

private val formatting = Regex("[\\p{Cf}]+")
private val spaces = Regex("[\\p{Z}\\s]+")
internal actual fun foldTriggerText(text: String, ignoreCase: Boolean): String {
    var value = formatting.replace(Normalizer.normalize(text,Normalizer.Form.NFKC),"")
    if (ignoreCase) value = value.uppercase(Locale.ROOT).lowercase(Locale.ROOT)
    return spaces.replace(value," ").trim()
}

private val nonSpacedScripts = setOf(
    Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,Character.UnicodeScript.THAI,
    Character.UnicodeScript.LAO,Character.UnicodeScript.KHMER,Character.UnicodeScript.MYANMAR,
)

private val wordTypes = setOf(Character.NON_SPACING_MARK.toInt(),Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt(),Character.LETTER_NUMBER.toInt(),Character.OTHER_NUMBER.toInt())
private fun wordCodePoint(cp: Int): Boolean = cp == '_'.code || Character.isLetterOrDigit(cp) ||
    Character.getType(cp) in wordTypes

internal actual fun containsTriggerWord(text: String,pattern: String): Boolean {
    if (pattern.isEmpty()) return false
    val segmented = pattern.codePoints().anyMatch { Character.UnicodeScript.of(it) in nonSpacedScripts }
    val breaks by lazy { BreakIterator.getWordInstance(Locale.ROOT).also { it.setText(text) } }
    val first = pattern.codePointAt(0)
    val last = pattern.codePointBefore(pattern.length)
    var from = 0
    while (from <= text.length) {
        val start = text.indexOf(pattern,from)
        if (start < 0) return false
        val end = start + pattern.length
        val leftOk = !wordCodePoint(first) || start == 0 || !wordCodePoint(text.codePointBefore(start))
        val rightOk = !wordCodePoint(last) || end == text.length || !wordCodePoint(text.codePointAt(end))
        if ((leftOk && rightOk) || (segmented && breaks.isBoundary(start) && breaks.isBoundary(end))) return true
        from = start + 1
    }
    return false
}

internal actual fun platformTriggerDisk(databaseDirectory: String): TriggerDisk = object : TriggerDisk {
    private val dir = File(File(databaseDirectory).absoluteFile.parentFile ?: File(databaseDirectory),"trigger-words")
    private fun file(account: Long): AtomicFile {
        require(account > 0L)
        return AtomicFile(File(dir,"$account.json"))
    }
    override fun read(account: Long): String? {
        val target = file(account)
        return try {
            target.openRead().use { input ->
                val buffer = ByteArray(TRIGGER_MAX_DISK_BYTES + 1)
                var used = 0
                while (used < buffer.size) {
                    val count = input.read(buffer,used,buffer.size-used)
                    if (count < 0) break
                    used += count
                }
                require(used <= TRIGGER_MAX_DISK_BYTES)
                String(buffer,0,used,Charsets.UTF_8)
            }
        } catch (_: java.io.FileNotFoundException) {
            if (target.baseFile.exists()) throw IOException("Trigger rules unavailable")
            null
        }
    }
    override fun write(account: Long,value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= TRIGGER_MAX_DISK_BYTES)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Trigger rules unavailable")
        val target = file(account)
        val output = target.startWrite()
        try {
            output.write(bytes)
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }
}
