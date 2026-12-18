package com.beykus.beygram.kmp.stickers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal actual suspend fun validatedAccountMediaPath(
    accountRoot: String,
    path: String,
    limit: Int,
): String? = withContext(Dispatchers.IO) {
    if (path.isBlank() || limit <= 0) return@withContext null
    val root = File(accountRoot).canonicalFile
    val target = File(path).canonicalFile
    if (!root.isAbsolute || !target.path.startsWith(root.path + File.separator) || !target.isFile) {
        return@withContext null
    }
    if (target.length() !in 1..limit.toLong()) return@withContext null
    target.path
}
