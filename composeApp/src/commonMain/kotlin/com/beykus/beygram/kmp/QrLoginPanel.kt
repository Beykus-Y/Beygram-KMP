package com.beykus.beygram.kmp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.floor

@Composable
internal fun QrLoginPanel(state: QrLoginState, busy: Boolean, onRetry: () -> Unit, onCancel: () -> Unit) {
    Text("Вход по QR-коду", style = MaterialTheme.typography.h6)
    if (state is QrLoginState.Code && supportsLoginQrRendering) {
        Text("Откройте Telegram на другом устройстве: Настройки → Устройства → Подключить устройство.")
        // Recreate the renderer immediately when TDLib rotates the token, so even
        // while background encoding runs the old, potentially expired image is gone.
        key(state.token) { LoginQrImage(state.token) }
        Text("Ожидаем подтверждения. Код обновляется автоматически.")
        val clipboard = LocalClipboardManager.current
        TextButton(onClick = { clipboard.setText(AnnotatedString(state.token.link)) }) {
            Text("Скопировать ссылку")
        }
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

@Composable
private fun LoginQrImage(token: QrLoginToken) {
    var finished by remember { mutableStateOf(false) }
    val matrix by produceState<LoginQrMatrix?>(null, token) {
        value = withContext(Dispatchers.Default) { encodeLoginQr(token) }
        finished = true
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val code = matrix
        if (code != null) {
            Canvas(Modifier.size(240.dp).testTag("loginQrImage")
                .semantics { contentDescription = "QR-код входа в Telegram" }) {
                // Integer pixel modules and a four-module quiet zone keep the
                // image readable in every theme and desktop scaling factor.
                drawRect(Color.White)
                val module = floor(size.minDimension / code.size)
                if (module >= 1f) {
                    val left = floor((size.width - module * code.size) / 2f)
                    val top = floor((size.height - module * code.size) / 2f)
                    for (y in 0 until code.size) for (x in 0 until code.size) {
                        if (code[x, y]) drawRect(Color.Black,
                            topLeft = Offset(left + x * module, top + y * module),
                            size = Size(module, module))
                    }
                }
            }
        } else if (!finished) CircularProgressIndicator(Modifier.size(32.dp))
        else Text("Не удалось отобразить QR-код. Вернитесь к номеру телефона.",
            color = MaterialTheme.colors.error)
    }
}
