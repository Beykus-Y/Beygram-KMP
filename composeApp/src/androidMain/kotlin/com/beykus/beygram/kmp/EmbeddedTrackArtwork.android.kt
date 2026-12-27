package com.beykus.beygram.kmp

import android.graphics.BitmapFactory
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal actual fun telegramEmbeddedArtworkSource(
    root: String, preparedRef: String, byteLimit: Int, allowed: () -> Boolean,
): LocalTrackArtworkSource? = LocalTrackArtworkSource {
    try {
        val ctx = currentCoroutineContext()
        fun current(): Boolean { ctx.ensureActive(); return allowed() }
        if (!current()) return@LocalTrackArtworkSource null
        // Only the file URI returned by checkedTelegramMusicPath after explicit
        // TDLib prepare. A user-picked content URI is not an absolute file path.
        val uri = Uri.parse(preparedRef)
        require(uri.scheme == "file" && uri.authority.isNullOrEmpty())
        val target = File(checkNotNull(uri.path)).absoluteFile
        val account = File(root).canonicalFile
        fun checked(): StructStat {
            require(current() && target.canonicalFile == target && File(root).canonicalFile == account &&
                target.path.startsWith(account.path + File.separator))
            return Os.lstat(target.path).also {
                require(OsConstants.S_ISREG(it.st_mode) && it.st_size in 1..byteLimit.toLong())
            }
        }
        fun same(before: StructStat, after: StructStat): Boolean =
            OsConstants.S_ISREG(after.st_mode) && before.st_size == after.st_size &&
                before.st_mtime == after.st_mtime && before.st_dev == after.st_dev && before.st_ino == after.st_ino
        val before = checked()
        val fd = Os.open(target.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val picture = try {
            require(same(before, Os.fstat(fd)) && same(before, checked()))
            val extracted = readEmbeddedId3Picture(before.st_size) { offset, dest ->
                if (!current() || offset < 0 || dest.size.toLong() > before.st_size - offset) false
                else {
                    var written = 0
                    while (written < dest.size && current()) {
                        val n = Os.pread(fd, dest, written, dest.size - written, offset + written)
                        if (n <= 0) break
                        written += n
                    }
                    written == dest.size && current()
                }
            }
            require(same(before, Os.fstat(fd)) && same(before, checked()))
            extracted
        } finally { Os.close(fd) }
        if (picture == null || !current() || !same(before, checked())) return@LocalTrackArtworkSource null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size, bounds)
        if (!validEmbeddedArtworkSize(bounds.outWidth, bounds.outHeight) || bounds.outMimeType != picture.mime ||
            !current() || !same(before, checked())) return@LocalTrackArtworkSource null
        val bitmap = BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size) ?: return@LocalTrackArtworkSource null
        var retained = false
        try {
            if (!current() || bitmap.width != bounds.outWidth || bitmap.height != bounds.outHeight ||
                !same(before, checked())) null
            else bitmap.asImageBitmap().also { retained = true }
        } finally {
            if (!retained) bitmap.recycle()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
