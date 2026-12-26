package com.beykus.beygram.kmp

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal actual val supportsLoginQrRendering: Boolean = true

internal actual fun encodeLoginQr(token: QrLoginToken, sizePx: Int): LoginQrMatrix? {
    if (sizePx !in 64..1024) return null
    return try {
        val standardHints = mapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 4,
        )
        // Some valid QR masks confuse ordinary detectors even on a perfect
        // black/white raster (e.g. false finder/alignment candidates). Keep the
        // encoder's preferred mask if scannable; try the other standard masks
        // only if a local, ordinary image decode cannot read this exact token.
        for (mask in -1..7) {
            val hints = if (mask < 0) standardHints else standardHints + (EncodeHintType.QR_MASK_PATTERN to mask)
            // Writer handles the complete integer-pixel grid and quiet zone.
            val matrix = QRCodeWriter().encode(token.link, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            if (matrix.width != sizePx || matrix.height != sizePx) return null
            val pixels = IntArray(sizePx * sizePx) { i ->
                if (matrix[i % sizePx, i / sizePx]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            val decoded = try {
                QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(sizePx, sizePx, pixels)))).text
            } catch (_: ReaderException) {
                null
            }
            if (decoded == token.link) {
                return LoginQrMatrix(sizePx, BooleanArray(pixels.size) { pixels[it] == 0xFF000000.toInt() })
            }
        }
        null
    } catch (_: Exception) {
        null // Never surface a renderer exception containing the login token.
    }
}
