package com.beykus.beygram.kmp.ui.stickers

actual suspend fun decompressTgsBytes(bytes: ByteArray): String? {
    if (bytes.isEmpty() || bytes.size > MAX_TGS_JSON_BYTES) return null
    val isGzip = bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0x1F &&
        (bytes[1].toInt() and 0xFF) == 0x8B
    return if (isGzip) null else bytes.decodeToString()
}
