package com.beykus.beygram.kmp

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal actual val supportsLoginQrRendering: Boolean = true

internal actual fun encodeLoginQr(token: QrLoginToken): LoginQrMatrix? = try {
    val matrix = QRCodeWriter().encode(token.link, BarcodeFormat.QR_CODE, 1, 1, mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 4,
    ))
    check(matrix.width == matrix.height)
    LoginQrMatrix(matrix.width, BooleanArray(matrix.width * matrix.height) {
        matrix[it % matrix.width, it / matrix.width]
    })
} catch (_: Exception) {
    null // Never surface a renderer exception containing the login token.
}
