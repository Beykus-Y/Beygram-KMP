package com.beykus.beygram.kmp

// No iOS QR renderer yet. The gate hides QR entry; an existing native QR
// authorization still shows cancellation rather than attempting an invalid phone request.
internal actual val supportsLoginQrRendering: Boolean = false
internal actual fun encodeLoginQr(token: QrLoginToken, sizePx: Int): LoginQrMatrix? = null
