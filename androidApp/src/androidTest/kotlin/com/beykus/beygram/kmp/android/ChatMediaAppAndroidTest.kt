package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMediaAppAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun opensPhotoAndRequestsVoiceOnlyAfterExplicitDownload(): Unit = with(compose) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val tone = File(target.filesDir, "original-voice.ogg").readBytes()
        check(tone.size > 100 && tone.copyOfRange(0, 4).contentEquals("OggS".encodeToByteArray()))
        val gateway = AndroidMediaWorkspaceFixture(tone)
        setContent { App(gateway) }
        fun capture(name:String) {
            val instrument = InstrumentationRegistry.getInstrumentation()
            val screenshot = checkNotNull(instrument.uiAutomation.takeScreenshot())
            try {
                File(instrument.targetContext.filesDir, "$name.png").outputStream().use {
                    check(screenshot.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            } finally { screenshot.recycle() }
        }
        onNodeWithText("Fixture Media").performClick()
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("chatTimeline").fetchSemanticsNodes().isNotEmpty()
        }
        // The real reverse-layout timeline can clip the earliest photo on a small
        // display. Scroll using the stable message key, not guessed screen coordinates.
        onNodeWithTag("chatTimeline").performScrollToKey(100L)
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("photoPreviewImage", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("photoPreviewImage", useUnmergedTree = true)
            .assertIsDisplayed().assert(hasContentDescription("Фото"))
        onNodeWithTag("chatTimeline").performScrollToKey(102L)
        onNodeWithText("Недоступно здесь").assertIsDisplayed()
        runOnIdle { check(gateway.requests.containsAll(setOf(1,3))); check(2 !in gateway.requests && 4 !in gateway.requests && 5 !in gateway.requests) }
        onNodeWithTag("chatTimeline").performScrollToKey(100L)
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("photoPreviewImage", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("photoPreviewImage", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithTag("photoViewerImage", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("photoViewerImage", useUnmergedTree = true)
            .assertIsDisplayed().assert(hasContentDescription("Фото"))
        runOnIdle { check(2 in gateway.requests) }
        onNodeWithText("100%").assertIsDisplayed()
        onNodeWithTag("photoZoomOut").assertIsNotEnabled()
        onNodeWithTag("photoZoomViewport").performTouchInput { doubleClick() }
        onNodeWithText("250%").assertIsDisplayed()
        onNodeWithTag("photoZoomViewport").performTouchInput { doubleClick() }
        onNodeWithText("100%").assertIsDisplayed()
        onNodeWithTag("photoZoomIn").assertIsEnabled().performClick()
        onNodeWithText("150%").assertIsDisplayed()
        onNodeWithTag("photoZoomOut").assertIsEnabled().performClick()
        onNodeWithText("100%").assertIsDisplayed()
        onNodeWithTag("photoZoomViewport").performTouchInput {
            pinch(start0 = center - Offset(width * 0.10f, 0f), end0 = center - Offset(width * 0.32f, 0f),
                start1 = center + Offset(width * 0.10f, 0f), end1 = center + Offset(width * 0.32f, 0f))
        }
        // Unlike a button tap, the gesture crosses touch slop before reporting deltas.
        // Assert a real increase, not a brittle exact factor.
        onNodeWithTag("photoZoomOut").assertIsEnabled()
        onNodeWithTag("photoZoomViewport").performTouchInput { doubleClick() }
        onNodeWithText("100%").assertIsDisplayed()
        capture("chat-media-viewer")
        onNodeWithText("Закрыть фото").performClick()
        onNodeWithTag("chatTimeline").performScrollToKey(101L)
        onNodeWithText("Скачать").performClick()
        onNodeWithText("Загрузка: 35%").assertIsDisplayed()
        capture("chat-media-progress")
        runOnIdle {
            gateway.completeVoice()
            check(gateway.cachedVoiceBytes()?.contentEquals(tone) == true)
        }
        waitUntil(timeoutMillis = 8_000) {
            onAllNodesWithText("Загружено в кэш приложения").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("chatTimeline").performScrollToKey(101L)
        onNodeWithText("Загружено в кэш приложения").assertIsDisplayed()
        onNodeWithText("Не удалось загрузить медиа.").assertDoesNotExist()
        runOnIdle { check(4 in gateway.requests && 5 !in gateway.requests) }
        capture("chat-media-cached")
    }
}
private class AndroidMediaWorkspaceFixture(private val tone: ByteArray) : Telegram, ChatMediaGateway {
    private val picture:ByteArray = ByteArrayOutputStream().also { out ->
        val bitmap=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888)
        try { bitmap.eraseColor(android.graphics.Color.rgb(40,72,155)); bitmap.compress(Bitmap.CompressFormat.PNG,100,out) }
        finally { bitmap.recycle() }
    }.toByteArray()
    private fun ref(id:Int,kind:ChatMediaKind,allowed:Boolean=true) = ChatMediaRef(42,id,kind,100,80,60,allowed)
    private val avatar = ref(1,ChatMediaKind.Avatar)
    private val full = ref(2,ChatMediaKind.Photo)
    private val thumbnail = ref(3,ChatMediaKind.Thumbnail)
    private val voice = ChatMediaRef(42,4,ChatMediaKind.Voice,tone.size.toLong(),canDownload=true)
    private val protected = ref(5,ChatMediaKind.Document,false)
    val requests = mutableSetOf<Int>()
    private val voiceState = MutableStateFlow<ChatMediaTransfer>(
        ChatMediaTransfer.Downloading((tone.size.toLong() * 35 + 99) / 100, tone.size.toLong())
    )

    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = emptyFlow<Long>()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId:Int,apiHash:String) = error("Offline fixture")
    override suspend fun authenticate(step:LoginStep,value:String) = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(42,"Fixture Media",avatar),ChatRow(43,"Placeholder Person"))
    override suspend fun open(chat:Long) {}
    override suspend fun history(chat:Long) = listOf(
        TextRow(100,"Image caption",false,media=ChatMediaSummary(ChatMediaKind.Photo,full,thumbnail)),
        TextRow(101,"",false,media=ChatMediaSummary(ChatMediaKind.Voice,voice,durationSeconds=12)),
        TextRow(102,"",false,media=ChatMediaSummary(ChatMediaKind.Document,protected,name="Protected fixture")),
    )
    override suspend fun leave(chat:Long) {}
    override suspend fun send(chat:Long,text:String) = error("No send in media test")
    override suspend fun shutdown() {}
    override fun close() {}

    override fun transferMedia(ref:ChatMediaRef):Flow<ChatMediaTransfer> {
        check(ref.fileId != 5) { "Protected content must stay local" }
        requests += ref.fileId
        return when (ref.fileId) {
            4 -> voiceState
            else -> flowOf(ChatMediaTransfer.Cached(picture))
        }
    }
    fun completeVoice() { voiceState.value = ChatMediaTransfer.Cached(null, tone.copyOf()) }
    fun cachedVoiceBytes(): ByteArray? = (voiceState.value as? ChatMediaTransfer.Cached)?.voiceBytes
}
