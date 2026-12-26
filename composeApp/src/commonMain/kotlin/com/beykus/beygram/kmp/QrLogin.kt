package com.beykus.beygram.kmp

/** Login secrets never appear in generic state dumps or UI accessibility text. */
class QrLoginToken private constructor(val link: String) {
    override fun toString(): String = "QrLoginToken(***)"
    override fun equals(other: Any?): Boolean = other is QrLoginToken && link == other.link
    override fun hashCode(): Int = link.hashCode()

    companion object {
        private const val PREFIX = "tg://login?token="
        private val tokenPattern = Regex("[A-Za-z0-9_-]{1,512}")
        fun parse(raw: String?): QrLoginToken? {
            if (raw == null || !raw.startsWith(PREFIX)) return null
            return if (tokenPattern.matches(raw.removePrefix(PREFIX))) QrLoginToken(raw) else null
        }
    }
}

sealed interface QrLoginState {
    data object None : QrLoginState
    data object Requesting : QrLoginState
    data class Code(val token: QrLoginToken) : QrLoginState
    data object Restarting : QrLoginState
    data object Failed : QrLoginState
    data object Expired : QrLoginState
}

internal const val QR_LOGIN_REFRESH_TIMEOUT_MS = 75_000L
internal const val QR_LOGIN_REQUEST_TIMEOUT_MS = 15_000L

internal class LoginQrMatrix(val size: Int, private val modules: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}
internal expect val supportsLoginQrRendering: Boolean
internal expect fun encodeLoginQr(token: QrLoginToken, sizePx: Int): LoginQrMatrix?
