package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlin.test.*

class QrLoginTest {
    private val firstLink = "tg://login?token=fixture_A-123"
    private val secondLink = "tg://login?token=fixture_B-456"

    @Test fun tokenParsingAndStateDumpsDoNotExposeSecret() {
        val token = assertNotNull(QrLoginToken.parse(firstLink))
        assertEquals(firstLink, token.link)
        assertFalse(token.toString().contains(firstLink))
        assertFalse(QrLoginState.Code(token).toString().contains("fixture_A-123"))
        listOf(null, "", "https://login?token=example", "tg://login?token=", "tg://login?token=A&B=1",
            "tg://login?token=abc%2Ddef", "tg://login?token=abc=def", firstLink + " ",
            "tg://login?token=" + "a".repeat(513)).forEach { assertNull(QrLoginToken.parse(it)) }
    }

    @Test fun nativeQrRequestRefreshExpiryAndRetryUseNewClientThenTwoFactor() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-qr-refresh", fixture, GhostModeController(),
                persistGhost = false, qrRefreshTimeoutMs = 4_000)
            try {
                loginToPhone(gateway)
                val firstClient = fixture.currentClientId
                gateway.requestQrLogin()
                val request = fixture.awaitRequest("requestQrCodeAuthentication")
                assertEquals(firstClient, request.getValue("@client_id").jsonPrimitive.int)
                assertTrue(request["other_user_ids"]?.jsonArray?.isEmpty() != false)
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = firstLink)
                awaitCode(gateway, firstLink)
                gateway.login.first { it == LoginStep.Qr }
                gateway.requestQrLogin() // TDLib alone rotates an active token.
                assertEquals(1, fixture.requestsOf("requestQrCodeAuthentication").size)
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = secondLink)
                awaitCode(gateway, secondLink)
                gateway.qrLogin.first { it == QrLoginState.Expired }
                gateway.requestQrLogin()
                val refreshedRequest = fixture.awaitRequest("requestQrCodeAuthentication", {
                    it.getValue("@client_id").jsonPrimitive.int != firstClient
                })
                val newClient = refreshedRequest.getValue("@client_id").jsonPrimitive.int
                assertNotEquals(firstClient, newClient)
                assertEquals(1, fixture.requestsOf("close").size)
                assertTrue(fixture.requestsOf("logOut").isEmpty())
                assertEquals(2, fixture.requestsOf("setTdlibParameters").size)
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", firstClient, firstLink)
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", newClient, secondLink)
                awaitCode(gateway, secondLink)
                fixture.emitAuth("authorizationStateWaitPassword", newClient)
                gateway.login.first { it == LoginStep.Password }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                gateway.authenticate(LoginStep.Password, "fixture-password")
                gateway.login.first { it == LoginStep.Ready }
                assertTrue(fixture.requestsOf("logOut").isEmpty())
            } finally { gateway.shutdown(); fixture.finish() }
        } }
    }

    @Test fun cancellationSuppressesLateQrAndPreservesConcurrentSuccessfulSession() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture().apply { deferQr = true; deferClose = true }
            val gateway = TdGateway("fixture-qr-cancel", fixture, GhostModeController())
            try {
                loginToPhone(gateway)
                val oldClient = fixture.currentClientId
                gateway.requestQrLogin()
                await { fixture.deferredQr != null }
                gateway.cancelQrLogin()
                await { fixture.deferredClose != null }
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", oldClient, firstLink)
                // Unsupported updates from the client already closing belong to the QR reset owner.
                fixture.emitAuth("authorizationStateWaitEmailAddress", oldClient)
                fixture.completeQr(fail = true)
                fixture.emitConnectionState("connectionStateReady")
                gateway.connectionState.first { it == TdConnectionStatus.Ready }
                assertEquals(QrLoginState.Restarting, gateway.qrLogin.value)
                assertEquals(LoginStep.Loading, gateway.login.first())
                assertTrue(fixture.requestsOf("logOut").isEmpty())
                // Confirmation wins before the asynchronous close completes.
                fixture.restoreReadyOnConfigure = true
                fixture.emitAuth("authorizationStateReady", oldClient)
                gateway.login.first { it == LoginStep.Ready }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                fixture.deferClose = false
                fixture.completeClose()
                fixture.awaitRequest("setTdlibParameters", {
                    it.getValue("@client_id").jsonPrimitive.int != oldClient
                })
                gateway.login.first { it == LoginStep.Ready }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                assertTrue(fixture.requestsOf("logOut").isEmpty())
                assertEquals(1, fixture.requestsOf("requestQrCodeAuthentication").size)
            } finally { fixture.deferClose = false; gateway.shutdown(); fixture.finish() }
        } }
    }

    @Test fun invalidLinkAndCancelReturnToRealPhoneCodeFlow() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-qr-phone", fixture, GhostModeController())
            try {
                loginToPhone(gateway)
                val oldClient = fixture.currentClientId
                gateway.requestQrLogin()
                fixture.awaitRequest("requestQrCodeAuthentication")
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = "https://invalid")
                gateway.qrLogin.first { it == QrLoginState.Failed }
                assertFailsWith<IllegalStateException> { gateway.authenticate(LoginStep.Phone, "+10000000000") }
                gateway.cancelQrLogin()
                fixture.awaitRequest("setTdlibParameters", {
                    it.getValue("@client_id").jsonPrimitive.int != oldClient
                })
                gateway.login.first { it == LoginStep.Phone }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                gateway.authenticate(LoginStep.Phone, "+10000000000")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code, "12345")
                gateway.login.first { it == LoginStep.Ready }
                assertEquals(1, fixture.requestsOf("setAuthenticationPhoneNumber").size)
                assertTrue(fixture.requestsOf("logOut").isEmpty())
            } finally { gateway.shutdown(); fixture.finish() }
        } }
    }

    @Test fun restoredQrOnFreshClientCanBeRetriedAndCancelled() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-qr-restored", fixture, GhostModeController(),
                persistGhost = false)
            try {
                loginToPhone(gateway)
                val oldClient = fixture.currentClientId
                gateway.requestQrLogin()
                fixture.awaitRequest("requestQrCodeAuthentication")
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = "invalid")
                gateway.qrLogin.first { it == QrLoginState.Failed }
                fixture.restoreQrOnConfigure = true
                gateway.requestQrLogin() // retry reopens the client whose TDLib state may already be QR
                val restored = fixture.awaitRequest("setTdlibParameters", {
                    it.getValue("@client_id").jsonPrimitive.int != oldClient
                }).getValue("@client_id").jsonPrimitive.int
                awaitCode(gateway, "tg://login?token=fixture")
                gateway.login.first { it == LoginStep.Qr }
                assertEquals(1, fixture.requestsOf("requestQrCodeAuthentication").size)
                fixture.restoreQrOnConfigure = false
                gateway.cancelQrLogin()
                fixture.awaitRequest("setTdlibParameters", {
                    it.getValue("@client_id").jsonPrimitive.int > restored
                })
                gateway.login.first { it == LoginStep.Phone }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                assertEquals(2, fixture.requestsOf("close").size)
                assertTrue(fixture.requestsOf("logOut").isEmpty())
            } finally { gateway.shutdown(); fixture.finish() }
        } }
    }

    @Test fun readyRacingRejectedCloseDoesNotBlockSubsequentPhoneAuthorization() = runTest {
        readyAfterUnsuccessfulClose(timeout = false)
    }

    @Test fun readyRacingCloseTimeoutDoesNotBlockSubsequentPhoneAuthorization() = runTest {
        readyAfterUnsuccessfulClose(timeout = true)
    }

    private suspend fun readyAfterUnsuccessfulClose(timeout: Boolean) = withContext(Dispatchers.Default) {
        withTimeout(15_000) {
            val fixture = EngineTdFixture().apply { deferClose = true }
            val gateway = TdGateway("fixture-qr-close-race", fixture, GhostModeController(),
                persistGhost = false, qrCloseTimeoutMs = 2_000)
            try {
                loginToPhone(gateway)
                val clientId = fixture.currentClientId
                gateway.requestQrLogin()
                fixture.awaitRequest("requestQrCodeAuthentication")
                fixture.emitAuth("authorizationStateWaitOtherDeviceConfirmation", qrLink = firstLink)
                awaitCode(gateway, firstLink)
                gateway.cancelQrLogin()
                await { fixture.deferredClose != null }
                fixture.emitAuth("authorizationStateReady", clientId)
                gateway.login.first { it == LoginStep.Ready }
                if (timeout) {
                    // Hold the real Close RPC past the injected deadline (no native Closed event).
                    delay(2_200)
                } else {
                    fixture.completeClose(fail = true)
                }
                fixture.emitAuth("authorizationStateWaitPhoneNumber", clientId)
                gateway.login.first { it == LoginStep.Phone }
                assertEquals(QrLoginState.None, gateway.qrLogin.value)
                gateway.authenticate(LoginStep.Phone, "+10000000000")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code, "12345")
                gateway.login.first { it == LoginStep.Ready }
                assertEquals(clientId, fixture.currentClientId)
                assertEquals(1, fixture.requestsOf("setAuthenticationPhoneNumber").size)
                assertTrue(fixture.requestsOf("logOut").isEmpty())
            } finally { fixture.deferClose = false; gateway.shutdown(); fixture.finish() }
        }
    }

    private suspend fun loginToPhone(gateway: TdGateway) {
        gateway.start()
        gateway.login.first { it == LoginStep.AppKeys }
        gateway.configure(123, "fixture-api-key")
        gateway.login.first { it == LoginStep.Phone }
    }

    private suspend fun awaitCode(gateway: TdGateway, link: String) {
        gateway.qrLogin.first { it is QrLoginState.Code && it.token.link == link }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(4_000) {
        while (!condition()) delay(10)
    }
}
