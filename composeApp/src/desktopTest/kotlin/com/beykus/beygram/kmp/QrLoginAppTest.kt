package com.beykus.beygram.kmp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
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
        fun verifyQr(expected: String, phase: String) {
            assertCapturedQr(onNodeWithTag("loginQrImage", useUnmergedTree = true).captureToImage(), expected, phase)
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
            waitUntil(conditionDescription = "first QR image rendered", timeoutMillis = 8_000) { exists("loginQrImage") }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertIsDisplayed()
            verifyQr(first, "first App QR")
            val firstImageId = checkNotNull(renderedQrId())
            native.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = second)
            waitUntil(conditionDescription = "TDLib rotation reached gateway", timeoutMillis = 8_000) {
                val state = gateway.qrLogin.value
                state is QrLoginState.Code && state.token.link == second
            }
            // key(token) disposes the first image before the new encoding completes.
            // Await actual replacement, then decode captured pixels outside the wait loop.
            waitUntil(conditionDescription = "rotated QR image replaced the first node", timeoutMillis = 8_000) {
                renderedQrId()?.let { it != firstImageId } == true
            }
            onNodeWithTag("loginQrImage", useUnmergedTree = true).assertIsDisplayed()
            verifyQr(second, "rotated App QR")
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

    @Test fun nonIntegralQrModuleSizesRemainOpaqueAndScannableAfterRotation() {
        for (size in listOf(173, 301)) runDesktopComposeUiTest(480, 480) {
            val first = "tg://login?token=ui_fixture_FIRST"
            val second = "tg://login?token=ui_fixture_SECOND"
            val token = mutableStateOf(checkNotNull(QrLoginToken.parse(first)))
            fun imageId(): Int? = onAllNodesWithTag("loginQrImage", useUnmergedTree = true)
                .fetchSemanticsNodes().singleOrNull()?.id
            setContent { LoginQrImage(token.value, preferredSize = size.dp) }
            waitUntil(conditionDescription = "first QR image at ${size}dp", timeoutMillis = 8_000) { imageId() != null }
            val firstId = checkNotNull(imageId())
            assertCapturedQr(onNodeWithTag("loginQrImage", useUnmergedTree = true).captureToImage(),
                first, "first QR at ${size}dp")
            runOnIdle { token.value = checkNotNull(QrLoginToken.parse(second)) }
            waitUntil(conditionDescription = "rotated QR image at ${size}dp", timeoutMillis = 8_000) {
                imageId()?.let { it != firstId } == true
            }
            assertCapturedQr(onNodeWithTag("loginQrImage", useUnmergedTree = true).captureToImage(),
                second, "rotated QR at ${size}dp")
        }
    }

    private fun assertCapturedQr(image: ImageBitmap, expected: String, phase: String) {
        assertEquals(image.width, image.height, "$phase: image must be square")
        val size = image.width
        val argb = IntArray(size * size)
        image.readPixels(argb)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val blackCount = argb.count { it == black }
        val whiteCount = argb.count { it == white }
        val nonBinary = argb.size - blackCount - whiteCount
        val diagnostic = "$phase: ${size}x$size; black=$blackCount white=$whiteCount other=$nonBinary"
        assertTrue(blackCount > 0 && whiteCount > 0, diagnostic)
        assertEquals(0, nonBinary, "$diagnostic; pixels must be opaque black/white")
        // Four physical pixels is the minimum possible quiet zone, even at
        // one pixel per module. The writer normally supplies substantially more.
        for (y in 0 until size) for (x in 0 until size) {
            if (x < 4 || y < 4 || x >= size - 4 || y >= size - 4) {
                assertEquals(white, argb[y * size + x], "$diagnostic; quiet zone")
            }
        }
        val decoded = try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, argb)))).text
        } catch (e: ReaderException) {
            throw AssertionError("$diagnostic; ordinary QR decoder failed: ${e::class.simpleName}", e)
        }
        assertEquals(expected, decoded, "$diagnostic; exact synthetic TDLib token")
    }
}
