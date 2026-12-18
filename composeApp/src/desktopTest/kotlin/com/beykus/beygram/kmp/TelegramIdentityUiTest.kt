package com.beykus.beygram.kmp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TelegramIdentityUiTest {
    @Test fun startupMatchesTheBuiltIdentity() {
        val embedded = System.getenv("KMP_IDENTITY_PROOF") == "embedded"
        runDesktopComposeUiTest(780, 560) {
            val fixture = IdentityFixture(reject = false)
            setContent { App(fixture) }
            if (embedded) {
                onNodeWithText("Phone number with country code").assertIsDisplayed()
                onNodeWithText("Telegram API ID").assertDoesNotExist()
                runOnIdle { assertEquals(listOf(42 to "0".repeat(32)), fixture.configurations) }
            } else {
                onNodeWithText("Telegram API ID").assertIsDisplayed()
                onNodeWithText("Telegram API hash").assertIsDisplayed()
                runOnIdle { assertEquals(emptyList(), fixture.configurations) }
            }
        }
    }

    @Test fun aRejectedEmbeddedPairFallsBackWithoutEchoOrRetry() {
        org.junit.Assume.assumeTrue(System.getenv("KMP_IDENTITY_PROOF") == "embedded")
        runDesktopComposeUiTest(780, 560) {
            val fixture = IdentityFixture(reject = true)
            setContent { App(fixture) }
            onNodeWithText("Telegram API ID").assertIsDisplayed()
            onNodeWithText("Telegram API hash").assertIsDisplayed()
            onNodeWithText("Fixture error must not be shown", substring = true).assertDoesNotExist()
            onNodeWithText("Preparing Telegram sign-in").assertDoesNotExist()
            runOnIdle { assertEquals(1, fixture.configurations.size) }
        }
    }
}

private class IdentityFixture(private val reject: Boolean) : Telegram {
    override val login = MutableStateFlow(LoginStep.AppKeys)
    override val changedChats = MutableSharedFlow<Long>()
    val configurations = mutableListOf<Pair<Int, String>>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) {
        configurations += apiId to apiHash
        check(!reject) { "Fixture error must not be shown: $apiHash" }
        login.value = LoginStep.Phone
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
