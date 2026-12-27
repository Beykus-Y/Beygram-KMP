package com.beykus.beygram.kmp.android

import android.view.KeyEvent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Actual Android App and typed TdGateway, synthetic native JSON transport. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class GlobalMessageNavigationAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun exactGlobalMessageAndNativeBackReturnLatestThenSearch(): Unit = with(compose) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = File(instrumentation.targetContext.noBackupFilesDir, "global-search-" + UUID.randomUUID())
            .apply { check(mkdir()) }.canonicalFile
        val native = AndroidAccountsNativeFixture().apply { globalHistoryFixture = true }
        val gateway = TdGateway(root.absolutePath, native, GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            runBlocking {
                withTimeout(12_000) {
                    gateway.login.first { it == LoginStep.AppKeys }
                    gateway.configure(123, "offline-fixture-key")
                    gateway.login.first { it == LoginStep.Phone }
                    gateway.authenticate(LoginStep.Phone, "+10000000001")
                    gateway.login.first { it == LoginStep.Code }
                    gateway.authenticate(LoginStep.Code, "12345")
                    gateway.login.first { it == LoginStep.Ready }
                    gateway.verifiedDocumentOwner.first { it == 900001L }
                }
            }
            waitUntil(timeoutMillis = 8_000) { exists("compactChatListSearch") }
            onNodeWithTag("compactChatListSearch").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
            onNodeWithTag("globalSearchField").performTextInput("global needle")
            waitUntil(timeoutMillis = 8_000) { exists("globalMessageResult-43-20") }
            onNodeWithTag("globalMessageResult-43-20").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchLatest") && hasText("Android global target") }
            onNodeWithText("Android global target").assertIsDisplayed()
            onNodeWithText("Android global neighbor").assertIsDisplayed()
            onNodeWithText("Android latest target").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            waitForIdle()
            File(instrumentation.targetContext.filesDir, "global-message-android.png").outputStream().use { out ->
                check(onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            assertTrue(native.requestsOf("getChatHistory").any { (_, r) ->
                r.optLong("chat_id") == 43L && r.optLong("from_message_id") == 20L && r.optInt("offset") == -15
            })
            assertTrue(native.requestsOf("getMessage").any { (_, r) ->
                r.optLong("chat_id") == 43L && r.optLong("message_id") == 20L
            })
            assertTrue(native.requestsOf("getChatHistory").none { (_, r) ->
                r.optLong("chat_id") == 43L && r.optLong("from_message_id") == 0L
            })
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUntil(timeoutMillis = 8_000) { !exists("chatSearchLatest") && hasText("Android latest target") }
            onNodeWithText("Android latest target").assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUntil(timeoutMillis = 8_000) { exists("globalSearchField") }
            onNodeWithTag("globalSearchField").assertTextContains("global needle")
            for (rpc in listOf("viewMessages", "openMessageContent", "downloadFile", "sendMessage", "setChatDraftMessage"))
                assertTrue("Unexpected read-only RPC: $rpc", native.requestsOf(rpc).isEmpty())
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
