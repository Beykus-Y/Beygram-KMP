package com.beykus.beygram.kmp.voicerecorder

import java.io.File
import java.io.DataInputStream
import java.util.UUID

/** Canonicalize both the account and its expected relative location; reject symlinked entries. */
private fun ownedFile(account: String, path: String): File? = runCatching {
    val route = File(account).absoluteFile
    val routes = route.parentFile ?: return null
    val base = routes.parentFile?.canonicalFile ?: return null
    if (routes.name != "voice-routes" || route.name.toLongOrNull()?.toString() != route.name) return null
    val file = File(path).absoluteFile
    val session = file.parentFile ?: return null
    if (session.name != UUID.fromString(session.name).toString() || file.name != "voice-note.ogg") return null
    // The trusted account root may itself use a legitimate OS alias (Windows RUNNER~1,
    // Darwin /var). Only canonicalize that anchor; reject redirection of its children.
    val expected = File(base, "voice-routes").resolve(route.name).resolve("voice-drafts")
        .resolve(session.name).resolve("voice-note.ogg")
    if (file.canonicalFile != expected || expected.canonicalFile != expected || !expected.isFile) return null
    expected
}.getOrNull()

internal actual fun ownedOpusDraft(root: String, path: String): Boolean {
    val f = ownedFile(root, path) ?: return false
    if (f.length() !in 64L..MAX_VOICE_BYTES.toLong()) return false
    return runCatching {
        DataInputStream(f.inputStream().buffered()).use { input ->
            val h = ByteArray(27).also(input::readFully)
            if (h.copyOfRange(0,4).decodeToString() != "OggS" || h[4] != 0.toByte() ||
                h[5].toInt() != 2 || h[26].toInt() != 1 || input.readUnsignedByte() != 19) return false
            val opus = ByteArray(19).also(input::readFully)
            opus.copyOfRange(0,8).decodeToString() == "OpusHead" && opus[8].toInt() == 1 &&
                opus[9].toInt() == 1 && opus[18].toInt() == 0
        }
    }.getOrDefault(false)
}

internal actual fun discardOwnedDraft(root: String, path: String) {
    val file = ownedFile(root, path) ?: return
    if (file.delete()) file.parentFile?.delete() // Only an empty, generated directory.
}
