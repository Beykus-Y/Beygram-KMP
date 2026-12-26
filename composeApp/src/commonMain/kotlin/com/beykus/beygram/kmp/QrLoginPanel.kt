package com.beykus.beygram.kmp

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun QrLoginPanel(state: QrLoginState, busy: Boolean, onRetry: () -> Unit, onCancel: () -> Unit) {
    Text("Вход по QR-коду", style = MaterialTheme.typography.h6)
    if (state is QrLoginState.Code && supportsLoginQrRendering) {
        Text("Откройте Telegram на другом устройстве: Настройки → Устройства → Подключить устройство.")
        // Recreate the renderer immediately when TDLib rotates the token, so even
        // while background encoding runs the old, potentially expired image is gone.
        key(state.token) { LoginQrImage(state.token) }
        Text("Ожидаем подтверждения. Код обновляется автоматически.")
    } else {
        Text(when {
            !supportsLoginQrRendering -> "QR-вход на этой платформе пока недоступен."
            state == QrLoginState.Restarting -> "Возвращаемся к авторизации…"
            state == QrLoginState.Expired -> "QR-код устарел. Запросите новый."
            state == QrLoginState.Failed -> "Не удалось получить QR-код. Повторите попытку или вернитесь к номеру."
            else -> "Получаем QR-код…"
        })
        if (supportsLoginQrRendering && (state == QrLoginState.Failed || state == QrLoginState.Expired)) {
            Button(onClick = onRetry, enabled = !busy, modifier = Modifier.testTag("loginQrRetry")) {
                Text("Повторить")
            }
        }
    }
    TextButton(onClick = onCancel, enabled = !busy && state != QrLoginState.Restarting,
        modifier = Modifier.testTag("loginQrCancel")) { Text("Войти по номеру телефона") }
}

private sealed interface LoginQrRender {
    data object Loading : LoginQrRender
    data object Failed : LoginQrRender
    data class Ready(val bitmap: ImageBitmap) : LoginQrRender
}

/** Render the validated writer grid into an isolated opaque bitmap. No fractional on-screen module rectangles. */
private fun LoginQrMatrix.toBitmap(): ImageBitmap {
    val bitmap = ImageBitmap(size, size)
    val canvas = Canvas(bitmap)
    val paint = Paint().apply { color = Color.White; isAntiAlias = false }
    canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
    paint.color = Color.Black
    // Draw contiguous runs in physical pixels, with anti-aliasing off, in the
    // isolated raster. All four-module quiet zones already belong to the matrix.
    for (y in 0 until size) {
        var x = 0
        while (x < size) {
            if (!this[x, y]) { x++; continue }
            val start = x
            while (x < size && this[x, y]) x++
            canvas.drawRect(start.toFloat(), y.toFloat(), x.toFloat(), (y + 1).toFloat(), paint)
        }
    }
    return bitmap
}

@Composable
internal fun LoginQrImage(token: QrLoginToken, preferredSize: Dp = 240.dp) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val size = minOf(preferredSize, maxWidth)
        val sizePx = with(LocalDensity.current) { size.roundToPx() }.coerceAtMost(1024)
        // Resizing or rotating the login link immediately discards the old image.
        key(token, sizePx) {
            val render by produceState<LoginQrRender>(LoginQrRender.Loading, token, sizePx) {
                value = withContext(Dispatchers.Default) {
                    try {
                        encodeLoginQr(token, sizePx)?.let { LoginQrRender.Ready(it.toBitmap()) }
                            ?: LoginQrRender.Failed
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { LoginQrRender.Failed }
                }
            }
            when (val state = render) {
                LoginQrRender.Loading -> CircularProgressIndicator(Modifier.size(32.dp))
                is LoginQrRender.Ready -> Image(
                    bitmap = state.bitmap,
                    contentDescription = "QR-код входа в Telegram",
                    modifier = Modifier.size(size).testTag("loginQrImage"),
                    filterQuality = FilterQuality.None,
                )
                LoginQrRender.Failed -> Text("Не удалось отобразить QR-код. Вернитесь к номеру телефона и запросите новый код.",
                    color = MaterialTheme.colors.error)
            }
        }
    }
}
