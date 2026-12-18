package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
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
        val gateway = AndroidMediaWorkspaceFixture()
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
        onNodeWithText("View photo").assertIsDisplayed()
        onNodeWithContentDescription("Photo preview").assertIsDisplayed()
        onNodeWithText("Not available here").assertIsDisplayed()
        runOnIdle { check(gateway.requests.containsAll(setOf(1,3))); check(2 !in gateway.requests && 4 !in gateway.requests && 5 !in gateway.requests) }
        onNodeWithText("View photo").performClick()
        onNodeWithContentDescription("Full photo").assertIsDisplayed()
        runOnIdle { check(2 in gateway.requests) }
        capture("chat-media-viewer")
        onNodeWithText("Close photo").performClick()
        onNodeWithText("Download").performClick()
        onNodeWithText("Downloading: 35%").assertIsDisplayed()
        capture("chat-media-progress")
        runOnIdle { gateway.completeVoice() }
        onNodeWithText("Downloaded to the app cache").assertIsDisplayed()
        runOnIdle { check(4 in gateway.requests && 5 !in gateway.requests) }
    }
}
private class AndroidMediaWorkspaceFixture : Telegram, ChatMediaGateway {
    private val picture:ByteArray = ByteArrayOutputStream().also { out ->
        val bitmap=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888)
        try { bitmap.eraseColor(android.graphics.Color.rgb(40,72,155)); bitmap.compress(Bitmap.CompressFormat.PNG,100,out) }
        finally { bitmap.recycle() }
    }.toByteArray()
    private fun ref(id:Int,kind:ChatMediaKind,allowed:Boolean=true) = ChatMediaRef(42,id,kind,100,80,60,allowed)
    private val avatar = ref(1,ChatMediaKind.Avatar)
    private val full = ref(2,ChatMediaKind.Photo)
    private val thumbnail = ref(3,ChatMediaKind.Thumbnail)
    private val voice = ref(4,ChatMediaKind.Voice)
    private val protected = ref(5,ChatMediaKind.Document,false)
    val requests = mutableSetOf<Int>()
    private val voiceState = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(35,100))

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
    fun completeVoice() { voiceState.value = ChatMediaTransfer.Cached(null) }
}
