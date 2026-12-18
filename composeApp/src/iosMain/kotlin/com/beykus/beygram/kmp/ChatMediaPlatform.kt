package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.ImageBitmap

// The Apple framework has no tested, account-scoped media path loader in this change.
internal actual val canReadChatMediaFiles = false
internal actual suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray? =
    error("Chat media file loading is unavailable on iOS")
internal actual suspend fun decodeChatMedia(image: ByteArray): ImageBitmap? = null
