package com.beykus.beygram.kmp.notifications

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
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
    private val dir = Path.of(databaseDirectory).toAbsolutePath().let { it.parent ?: it }.resolve("trigger-words")
    private fun file(account: Long): Path {
        require(account > 0L)
        return dir.resolve("$account.json")
    }
    override fun read(account: Long): String? {
        val target = file(account)
        if (Files.notExists(target,LinkOption.NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS) && Files.size(target) <= TRIGGER_MAX_DISK_BYTES)
        return Files.readString(target)
    }
    override fun write(account: Long,value: String) {
        require(value.toByteArray(Charsets.UTF_8).size <= TRIGGER_MAX_DISK_BYTES)
        Files.createDirectories(dir)
        val temp = Files.createTempFile(dir,".trigger-",".tmp")
        try {
            if (Files.getFileStore(temp).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(temp,PosixFilePermissions.fromString("rw-------"))
            }
            Files.writeString(temp,value)
            try {
                Files.move(temp,file(account),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp,file(account),StandardCopyOption.REPLACE_EXISTING)
            }
        } finally { Files.deleteIfExists(temp) }
    }
}
