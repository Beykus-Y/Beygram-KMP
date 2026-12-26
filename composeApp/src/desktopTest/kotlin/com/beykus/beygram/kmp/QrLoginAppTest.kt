package com.beykus.beygram.kmp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class QrLoginAppTest {
    @Test fun loginScreenUsesNativeQrGatewayAndRendersScannableRotatedCode() = runDesktopComposeUiTest(980, 840) {
        val native = EngineTdFixture()
        val gateway = TdGateway("fixture-qr-ui", native, GhostModeController())
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun decodedQr(): String {
            val image = onNodeWithTag("loginQrImage", useUnmergedTree = true).captureToImage()
            val pixels = image.toPixelMap()
            val argb = IntArray(image.width * image.height) { pixels[it % image.width, it / image.width].toArgb() }
            return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, argb)))).text
        }
        try {
            setContent { CompositionLocalProvider(AllowEmbeddedTelegramIdentity provides false) { App(gateway) } }
            waitUntil(timeoutMillis = 8_000) { exists("loginHashField") }
            onNodeWithTag("loginField").performTextInput("123")
            onNodeWithTag("loginHashField").performTextInput("fixture-api-key")
            onNodeWithTag("loginSubmit").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("loginQrStart") }
            onNodeWithTag("loginQrStart").performClick()
            waitUntil(timeoutMillis = 8_000) { native.requestsOf("requestQrCodeAuthentication").size == 1 }
            val first = "tg://login?token=ui_fixture_FIRST"
            val second = "tg://login?token=ui_fixture_SECOND"
            native.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = first)
            waitUntil(timeoutMillis = 8_000) { exists("loginQrImage") }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(first, decodedQr())
            native.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = second)
            waitUntil(timeoutMillis = 8_000) {
                val state = gateway.qrLogin.value
                state is QrLoginState.Code && state.token.link == second
            }
            waitUntil(timeoutMillis = 8_000) { exists("loginQrImage") && runCatching { decodedQr() == second }.getOrDefault(false) }
            assertEquals(second, decodedQr())
            onNodeWithTag("loginField").assertDoesNotExist()
            onNodeWithTag("loginQrCancel").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("loginField") && exists("loginQrStart") }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("loginField").assertIsDisplayed()
            assertTrue(native.requestsOf("logOut").isEmpty())
            assertEquals(1, native.requestsOf("close").size)
        } finally { runBlocking { gateway.shutdown() }; native.finish() }
    }
}
