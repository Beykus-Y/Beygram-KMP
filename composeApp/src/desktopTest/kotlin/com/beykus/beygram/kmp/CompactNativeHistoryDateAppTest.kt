package com.beykus.beygram.kmp

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*
import kotlin.time.Clock

/** Real App -> TdGateway -> native history fixture -> projected compact thread.
 * Source-matched 360dp x 780dp @2x, same seven authored Russian texts as the
 * original ChatEditorialPreviewHarnessActivity; no invented unread boundary. */
@OptIn(ExperimentalTestApi::class)
class CompactNativeHistoryDateAppTest {
    @Test fun nativeDatesAppearOnceAndShowOldestOnlyAfterAnEmptyPage() = runDesktopComposeUiTest(720,1560) {
        val zone = TimeZone.currentSystemDefault()
        val today = Clock.System.now().toLocalDateTime(zone).date
        val yesterday = LocalDate.fromEpochDays(today.toEpochDays() - 1L)
        val dayA = yesterday.atStartOfDayIn(zone).epochSeconds + 10L*3600L
        val dayB = today.atStartOfDayIn(zone).epochSeconds + 10L*3600L
        fun row(id: Long, chat: Long, body: String, outgoing: Boolean, date: Long) =
            JsonObject(tdMessageBase(id,chat,tdTextContent(body),outgoing).toMutableMap().apply {
                put("date",JsonPrimitive(date))
            })
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += listOf(42L,99L)
            chatTitles[42L] = "Лена"
            chatTitles[99L] = "Другая переписка"
            chatHistories[42L] = mutableListOf(
                row(1,42,"Снимем бухту?",false,dayA),
                row(2,42,"И лес у воды.",false,dayA+26),
                row(3,42,"Договорились.",true,dayA+69),
                row(4,42,"Встречаемся у маяка.",true,dayB+10),
                row(5,42,"Камеру беру.",true,dayB+52),
                row(6,42,"Я уже на берегу.",false,dayB+110),
                row(7,42,"Свет отличный 🌊",false,dayB+147),
            )
            chatHistories[99L] = mutableListOf(row(1,99,"Только эта переписка",false,dayB))
        }
        val gateway = TdGateway("fixture-compact-native-history-dates", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = object : AppearanceStore {
            private var record = "1:Light:LiquidGlass"
            override fun read(): String = record
            override fun write(record: String) { this.record = record }
        }
        fun exists(tag: String) = onAllNodesWithTag(tag,useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun olderRequests() = native.requestsOf("getChatHistory").count {
            it["chat_id"]?.jsonPrimitive?.long == 42L && it["from_message_id"]?.jsonPrimitive?.long == 1L
        }
        try {
            setContent {
                if (mounted.value) CompositionLocalProvider(LocalDensity provides Density(2f,1f)) {
                    App(gateway,appearanceStore = appearance,enableNotifications = false)
                }
            }
            waitUntil(conditionDescription = "native chat rows",timeoutMillis = 12_000) {
                exists("chatListRow-42") && exists("chatListRow-99")
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(conditionDescription = "real native date chapter",timeoutMillis = 12_000) { exists("historyDateLabel-4") }
            onNodeWithTag("historyDateLabel-4",useUnmergedTree = true).assertTextEquals("Сегодня").assertIsDisplayed()
            onNodeWithTag("historyDateLabel-1",useUnmergedTree = true).assertDoesNotExist()
            val before = olderRequests()
            onNodeWithTag("chatTimeline").performScrollToNode(hasText("Загрузить старые сообщения"))
            onNodeWithText("Загрузить старые сообщения").performClick()
            waitUntil(conditionDescription = "actual empty older page",timeoutMillis = 12_000) {
                olderRequests() > before && exists("historyDateLabel-1")
            }
            onNodeWithTag("chatTimeline").performScrollToIndex(0)
            onNodeWithTag("historyDateLabel-1",useUnmergedTree = true).assertTextEquals("Вчера").assertIsDisplayed()
            onNodeWithTag("historyDateLabel-2",useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("historyDateLabel-5",useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Снимем бухту?",useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Свет отличный 🌊",useUnmergedTree = true).assertIsDisplayed()
            waitForIdle()
            val frame = onRoot().captureToImage()
            assertEquals(720,frame.width)
            assertEquals(1560,frame.height)
            writeFrame(frame)
            // Dates and their keys are only part of the current thread snapshot.
            onNodeWithTag("chatBackButton").performClick()
            waitUntil(conditionDescription = "compact list restored",timeoutMillis = 12_000) { exists("chatListRow-99") }
            onNodeWithTag("chatListRow-99").performClick()
            waitUntil(conditionDescription = "second native chat",timeoutMillis = 12_000) {
                onAllNodesWithText("Только эта переписка",useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("historyDateLabel-4",useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("historyDateLabel-1",useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Снимем бухту?",useUnmergedTree = true).assertDoesNotExist()
            assertTrue(native.requestsOf("sendMessage").isEmpty())
        } finally {
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally { try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } } finally { native.finish() } }
        }
    }

    private fun writeFrame(frame: ImageBitmap) {
        val directory = File("build/reports/workspace-frames").apply { mkdirs() }
        val pixels = IntArray(frame.width*frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width,frame.height,BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0,0,frame.width,frame.height,pixels,0,frame.width)
        check(ImageIO.write(rgb,"png",File(directory,"compact-native-history-dates-light.png")))
    }
}
