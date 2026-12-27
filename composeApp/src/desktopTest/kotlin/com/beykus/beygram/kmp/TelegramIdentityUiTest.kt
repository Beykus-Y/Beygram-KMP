package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TelegramIdentityUiTest {
    @Test fun appearanceIsAvailableBeforeAuthAndPreservesLoginState() = runDesktopComposeUiTest(780, 560) {
        val fixture = IdentityFixture(reject = false)
        val store = object : com.beykus.beygram.kmp.ui.AppearanceStore {
            var record: String? = null
            override fun read(): String? = record
            override fun write(record: String) { this.record = record }
        }
        setContent { App(fixture, appearanceStore = store) }
        onNodeWithTag("loginField").performTextInput("123")
        onNodeWithTag("appearanceNavButton").performClick()
        onNodeWithTag("appearanceChoiceAmoled").performClick()
        runOnIdle { assertEquals("1:Amoled:LiquidGlass", store.record) }
        onNodeWithTag("appearanceDone").performClick()
        onNodeWithTag("loginField").assertIsDisplayed()
        // The appearance dialog is device-local and must not send authentication requests.
        onNodeWithTag("loginField").assertTextContains("123")
        runOnIdle {
            assertEquals(
                if (System.getenv("KMP_IDENTITY_PROOF") == "embedded") listOf(42 to "0".repeat(32))
                else emptyList(),
                fixture.configurations,
            )
        }
    }

    @Test fun generatedMusicApplicationConfigurationMatchesSyntheticBuild() {
        // Test the generated build constants, not runtime desktop env override.
        // This fixture never receives repository credentials and never calls Yandex.
        val expected = if (System.getenv("KMP_IDENTITY_PROOF") == "embedded")
            listOf("fixture-client-id", "fixture-client-secret", "fixture-salt", "fixture-sign-key")
        else List(4) { "" }
        assertEquals(expected, listOf(YandexBuildConfig.OAUTH_CLIENT_ID, YandexBuildConfig.OAUTH_CLIENT_SECRET,
            YandexBuildConfig.MP3_SALT, YandexBuildConfig.SIGN_KEY))
    }

    @Test fun startupMatchesTheBuiltIdentity() {
        val embedded = System.getenv("KMP_IDENTITY_PROOF") == "embedded"
        runDesktopComposeUiTest(780, 560) {
            val fixture = IdentityFixture(reject = false)
            setContent { App(fixture) }
            if (embedded) {
                onNodeWithText("Номер телефона с кодом страны").assertIsDisplayed()
                onNodeWithTag("loginField").assertIsDisplayed()
                onNodeWithTag("loginHashField").assertDoesNotExist()
                runOnIdle { assertEquals(listOf(42 to "0".repeat(32)), fixture.configurations) }
            } else {
                onNodeWithTag("loginField").assertIsDisplayed()
                onNodeWithTag("loginHashField").assertIsDisplayed()
                runOnIdle { assertEquals(emptyList(), fixture.configurations) }
            }
        }
    }

    @Test fun embeddedConfigureCompletesAfterNativePhoneStateChanges() {
        org.junit.Assume.assumeTrue(System.getenv("KMP_IDENTITY_PROOF") == "embedded")
        runDesktopComposeUiTest(780, 560) {
            val finishConfiguration = CompletableDeferred<Unit>()
            val fixture = IdentityFixture(reject = false, finishConfiguration = finishConfiguration)
            setContent { App(fixture) }
            onNodeWithText("Номер телефона с кодом страны").assertIsDisplayed()
            onNodeWithTag("loginHashField").assertDoesNotExist()
            // TDLib has already advanced but configure() still owns completion
            // of setup and storage of the accepted app identity for QR reopen.
            runOnIdle {
                assertEquals(false, fixture.configurationCompleted.value)
                assertEquals(1, fixture.configurations.size)
                finishConfiguration.complete(Unit)
            }
            waitUntil(timeoutMillis = 5_000) { fixture.configurationCompleted.value }
            onNodeWithText("Номер телефона с кодом страны").assertIsDisplayed()
            runOnIdle { assertEquals(1, fixture.configurations.size) }
        }
    }

    @Test fun aRejectedEmbeddedPairFallsBackWithoutEchoOrRetry() {
        org.junit.Assume.assumeTrue(System.getenv("KMP_IDENTITY_PROOF") == "embedded")
        runDesktopComposeUiTest(780, 560) {
            val fixture = IdentityFixture(reject = true)
            setContent { App(fixture) }
            onNodeWithTag("loginField").assertIsDisplayed()
            onNodeWithTag("loginHashField").assertIsDisplayed()
            onNodeWithText("Fixture error must not be shown", substring = true).assertDoesNotExist()
            onNodeWithText("Подготовка входа в Telegram").assertDoesNotExist()
            runOnIdle { assertEquals(1, fixture.configurations.size) }
        }
    }
}

private class IdentityFixture(
    private val reject: Boolean,
    private val finishConfiguration: CompletableDeferred<Unit>? = null,
) : Telegram {
    override val login = MutableStateFlow(LoginStep.AppKeys)
    override val changedChats = MutableSharedFlow<Long>()
    val configurations = mutableListOf<Pair<Int, String>>()
    val configurationCompleted = MutableStateFlow(false)
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) {
        configurations += apiId to apiHash
        check(!reject) { "Fixture error must not be shown: $apiHash" }
        login.value = LoginStep.Phone
        finishConfiguration?.await()
        configurationCompleted.value = true
    }
    override suspend fun authenticate(step: LoginStep, value: String) = error("No real login in this fixture")
    override suspend fun chats() = emptyList<ChatRow>()
    override suspend fun open(chat: Long) = Unit
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) = Unit
    override suspend fun send(chat: Long, text: String) = Unit
    override suspend fun shutdown() = Unit
    override fun close() = Unit
}
