package com.beykus.beygram.kmp.android

import android.view.KeyEvent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
import java.util.concurrent.atomic.AtomicReference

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
        val routeFailure = AtomicReference<String?>(null)
        // Do not report messages/serialized native data, only exception type,
        // known native error code and class/file/line from the synthetic stack.
        fun failureTrace(error: Throwable): String =
            generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(4)
                .joinToString("\ncaused by ") { cause ->
                    val code = (cause as? io.xbot.tdlib.client.TdException)?.code
                    cause.javaClass.name + (code?.let { " code=$it" } ?: "") + "\n" +
                        cause.stackTrace.take(24).joinToString("\n") { frame ->
                            "  ${frame.className}.${frame.methodName}(${frame.fileName}:${frame.lineNumber})"
                        }
                }
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun hasText(value: String) = onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted) App(gateway, appearanceStore = appearance, enableNotifications = false,
                onGlobalNavigationFailure = { stage, error -> routeFailure.set("stage=$stage\n" + failureTrace(error)) }) }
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
            // Keep the actual compact keyboard/search route, All category and
            // its normal scroll surface. Scroll the lazy list to the published
            // key even when the row has not yet been composed (not a hidden
            // semantic click). Search results must reclaim the bottom chrome.
            onNodeWithTag("workspaceCompactNavigation").assertDoesNotExist()
            waitUntil(timeoutMillis = 8_000) {
                runCatching {
                    onNodeWithTag("globalSearchResultsList").performScrollToKey("msg:43:20")
                    true
                }.getOrDefault(false)
            }
            onNodeWithTag("globalMessageResult-43-20", useUnmergedTree = true)
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
            waitUntil(timeoutMillis = 8_000) { native.requestsOf("getMessage").any { (_, r) ->
                r.optLong("chat_id") == 43L && r.optLong("message_id") == 20L
            } || exists("globalMessageNavigationError") }
            onNodeWithTag("globalMessageNavigationError").assertDoesNotExist()
            waitUntil(timeoutMillis = 8_000) { exists("chatSearchLatest") && hasText("Android global target") }
            onNodeWithText("Android global target").assertIsDisplayed()
            onNodeWithText("Android global neighbor").assertIsDisplayed()
            onNodeWithText("Android latest target").assertDoesNotExist()
            onNodeWithTag("composerField").assertIsNotEnabled()
            waitForIdle()
            // Actual compact viewport and Android font layout: the banner must
            // not sacrifice its text width to the Latest action (the old
            // horizontal row wrapped even individual words into several lines).
            val banner = onNodeWithTag("chatSearchHistoricalBanner", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val historicalText = onNodeWithTag("chatSearchHistoricalText", useUnmergedTree = true).assertIsDisplayed()
            val textBounds = historicalText.fetchSemanticsNode().boundsInRoot
            val latest = onNodeWithTag("chatSearchLatest", useUnmergedTree = true)
                .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
            val layouts = mutableListOf<TextLayoutResult>()
            historicalText.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            assertTrue("Historical explanation receives the available banner width", textBounds.width >= banner.width * 0.85f)
            assertTrue("Latest action is below the explanation", latest.top >= textBounds.bottom - 1f)
            assertTrue("Historical explanation has no clipped or fragmented text",
                !layout.hasVisualOverflow && layout.lineCount <= 4)
            assertTrue("Latest action maintains a 48dp touch target",
                latest.height >= 48f * activity.resources.displayMetrics.density - 0.5f)
            assertTrue("Timeline retains room beneath the banner",
                onNodeWithText("Android global target").fetchSemanticsNode().boundsInRoot.top >= latest.bottom - 1f)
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
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUntil(timeoutMillis = 8_000) { !exists("globalSearchField") && exists("workspaceCompactNavigation") }
            for (rpc in listOf("viewMessages", "openMessageContent", "downloadFile", "sendMessage", "setChatDraftMessage"))
                assertTrue("Unexpected read-only RPC: $rpc", native.requestsOf(rpc).isEmpty())
        } catch (failure: Throwable) {
            // Capture the real route before teardown. Fixture-only RPC IDs,
            // no API keys, phone inputs, native JSON bodies or real accounts.
            val trace = native.requests.filter { (_, r) ->
                r.optString("@type") in listOf("searchMessages", "getChat", "getMessage", "getChatHistory", "openChat")
            }.takeLast(50).joinToString("\n") { (_, r) ->
                listOf(r.optString("@type"), "chat=" + r.optLong("chat_id"),
                    "message=" + r.optLong("message_id"), "from=" + r.optLong("from_message_id"),
                    "offset=" + r.optInt("offset")).joinToString(" ")
            }
            val tags = listOf("globalSearchField", "globalMessageResult-43-20", "globalMessageOpening",
                "globalMessageNavigationError", "chatSearchLatest", "composerField").joinToString(", ") {
                it + "=" + runCatching { exists(it) }.getOrDefault(false)
            }
            val responses = native.globalHistoryResponses.toList().joinToString("\n")
            val originalError = routeFailure.get()
            // If the actual UI failed in its native read, independently probe
            // that same read for diagnosis only. Never retry UI or turn this
            // original failing test into a pass. No mutation or new account.
            val nativeProbe = if (originalError?.startsWith("stage=read-window") == true) {
                try {
                    runBlocking { withTimeout(8_000) {
                        val session = gateway.openGlobalMessageSearch(43L, gateway.chatSearchOwnerRevision.value)
                        try {
                            val window = session?.window(20L)
                            "windowRows=" + window?.page?.rows?.map { it.id } + " current=" +
                                (window != null && session?.isWindowCurrent(window) == true)
                        } finally { session?.closeGlobalContext() }
                    } }
                } catch (probeError: Throwable) { failureTrace(probeError) }
            } else "not needed"
            val report = "Global navigation route: " + tags + "\n" + trace +
                "\nFixture responses before diagnostic probe:\n" + responses +
                "\nOriginal route failure:\n" + (originalError ?: "no exception observed") +
                "\nDiagnostic-only native probe:\n" + nativeProbe
            runCatching { File(instrumentation.targetContext.filesDir, "global-message-android-diagnostic.txt").writeText(report) }
            runCatching {
                waitForIdle()
                File(instrumentation.targetContext.filesDir, "global-message-android-failure.png").outputStream().use { out ->
                    check(onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            }
            throw AssertionError(report, failure)
        } finally {
            try { runOnIdle { mounted = false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
