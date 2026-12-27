package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.calls.*
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CallHistoryAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactCallsReadOnlyRouteAndNativeBack(): Unit = with(compose) {
        val fixture = MobileCallHistoryFixture()
        val appearance = object : AppearanceStore {
            override fun read() = "1:Light:LiquidGlass"
            override fun write(record: String) {}
        }
        setContent { App(fixture, appearanceStore = appearance, enableNotifications = false) }
        fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        waitUntil(timeoutMillis = 8_000) { exists("callsNavButton") && exists("chatListRow-42") }
        runOnIdle { assertEquals(0, fixture.loads) }
        onNodeWithTag("callsNavButton").performClick()
        waitUntil(timeoutMillis = 8_000) { exists("callHistoryMore") }
        onNodeWithTag("callsNavButton").assertIsSelected()
        onNodeWithTag("compactChatsTab").assertIsNotSelected()
        onNodeWithText("Анна Смирнова").assertIsDisplayed()
        onNodeWithText("Исходящий · видеозвонок · 1:05").assertIsDisplayed()
        onNodeWithTag("callHistoryRow").assertHasNoClickAction()
        val tab = onNodeWithTag("callsNavButton", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val minHitPx = 48f * activity.resources.displayMetrics.density
        assertTrue("Calls tab must be at least 48dp", tab.width >= minHitPx - .5f && tab.height >= minHitPx - .5f)
        waitForIdle()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bitmap = onRoot(useUnmergedTree = true).captureToImage().asAndroidBitmap()
        try {
            File(instrument.targetContext.filesDir, "compact-call-history.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }

        onNodeWithTag("callHistoryMore").performClick()
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText("Пропущенный", substring = true).fetchSemanticsNodes().isNotEmpty() }
        runOnIdle { assertEquals(2, fixture.loads) }
        // Old rows must disappear before a new identity is verified.
        runOnIdle { fixture.callHistoryOwner.value = null; fixture.callHistoryProbe.value++ }
        waitUntil(timeoutMillis = 8_000) { !exists("callHistoryRow") }
        onNodeWithText("Анна Смирнова").assertDoesNotExist()
        instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") && !exists("callHistoryPane") }
    }
}

/** Synthetic UI-only transport. Native SearchCallMessages is exercised by common and desktop tests. */
private class MobileCallHistoryFixture : Telegram, CallHistoryGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val callHistoryOwner = MutableStateFlow<Long?>(99L)
    override val callHistoryProbe = MutableStateFlow(1L)
    override val callHistoryRevision = MutableStateFlow(1L)
    var loads = 0

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(42, "Тестовый чат"))
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long) = emptyList<TextRow>()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("No real send")
    override suspend fun shutdown() {}
    override fun close() {}

    override suspend fun openCallHistory(ownerProbe: Long): CallHistorySession? {
        if (callHistoryOwner.value != 99L || callHistoryProbe.value != ownerProbe) return null
        return object : CallHistorySession {
            override val state = MutableStateFlow(CallHistoryState())
            private var closed = false
            override fun isCurrent() = !closed && callHistoryOwner.value == 99L && callHistoryProbe.value == ownerProbe
            override suspend fun loadMore() {
                if (!isCurrent()) return
                loads++
                val first = CallHistoryRow(42, 8, "Анна Смирнова", true, true, CallHistoryStatus.Answered, 65, 1_700_000_000)
                val second = CallHistoryRow(43, 7, "Иван", false, false, CallHistoryStatus.Missed, 0, 1_700_000_001)
                state.value = if (!state.value.loadedOnce) CallHistoryState(listOf(first), loadedOnce = true, canLoadMore = true)
                    else CallHistoryState(listOf(first, second), loadedOnce = true)
            }
            override fun close() { closed = true; state.value = CallHistoryState() }
        }
    }
}
