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
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled(), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        fun renderedQrId(): Int? = onAllNodesWithTag("loginQrImage", useUnmergedTree = true)
            .fetchSemanticsNodes().singleOrNull()?.id
        fun decodedQr(): String {
            val image = onNodeWithTag("loginQrImage", useUnmergedTree = true).captureToImage()
            val pixels = image.toPixelMap()
            val argb = IntArray(image.width * image.height) { pixels[it % image.width, it / image.width].toArgb() }
            return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, argb)))).text
        }
        try {
            setContent { CompositionLocalProvider(AllowEmbeddedTelegramIdentity provides false) { App(gateway) } }
            waitUntil(conditionDescription = "manual app identity form", timeoutMillis = 8_000) { exists("loginHashField") }
            onNodeWithTag("loginField").performTextInput("123")
            onNodeWithTag("loginHashField").performTextInput("fixture-api-key")
            onNodeWithTag("loginSubmit").assertIsEnabled().performClick()
            // The phone route can be visible before configure finishes its final native request.
            // Clicking its disabled QR button is not a request.
            waitUntil(conditionDescription = "QR entry enabled after app identity setup", timeoutMillis = 8_000) {
                enabled("loginQrStart")
            }
            onNodeWithTag("loginQrStart").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "exactly one native QR request", timeoutMillis = 8_000) {
                native.requestsOf("requestQrCodeAuthentication").size == 1
            }
            val first = "tg://login?token=ui_fixture_FIRST"
            val second = "tg://login?token=ui_fixture_SECOND"
            native.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = first)
            waitUntil(conditionDescription = "first QR Canvas rendered", timeoutMillis = 8_000) { exists("loginQrImage") }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(first, decodedQr(), "first Canvas must decode to first synthetic TDLib token")
            val firstCanvasId = checkNotNull(renderedQrId())
            native.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = second)
            waitUntil(conditionDescription = "TDLib rotation reached gateway", timeoutMillis = 8_000) {
                val state = gateway.qrLogin.value
                state is QrLoginState.Code && state.token.link == second
            }
            // key(token) disposes the first Canvas before the new encoding completes.
            // Await the actual replacement node, then decode outside the wait loop so
            // malformed images and capture errors surface directly instead of timing out.
            waitUntil(conditionDescription = "rotated QR Canvas replaced the first node", timeoutMillis = 8_000) {
                renderedQrId()?.let { it != firstCanvasId } == true
            }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(second, decodedQr(), "replacement Canvas must decode to rotated synthetic TDLib token")
            onNodeWithTag("loginField").assertDoesNotExist()
            onNodeWithTag("loginQrCancel").assertIsEnabled().performClick()
            waitUntil(conditionDescription = "phone form restored with enabled QR entry", timeoutMillis = 8_000) {
                exists("loginField") && enabled("loginQrStart")
            }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("loginField").assertIsDisplayed()
            assertTrue(native.requestsOf("logOut").isEmpty())
            assertEquals(1, native.requestsOf("requestQrCodeAuthentication").size)
            assertEquals(1, native.requestsOf("close").size)
        } finally { runBlocking { gateway.shutdown() }; native.finish() }
    }
}
