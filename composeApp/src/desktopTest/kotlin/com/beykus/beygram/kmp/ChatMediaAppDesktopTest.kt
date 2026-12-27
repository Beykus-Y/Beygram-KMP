package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.*
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ChatMediaAppDesktopTest {
    @Test fun actualAppShowsAvatarsPhotoViewerAndExplicitVoiceDownload() = runDesktopComposeUiTest(1120,760) {
        val gateway = DesktopMediaWorkspaceFixture()
        setContent { App(gateway) }
        fun capture(name:String) {
            val path = File("build/reports/chat-media-frames", "$name.png")
            path.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { path.writeBytes(it.bytes) }
            }
        }
        onNodeWithText("Fixture Media").performClick()
        onNodeWithContentDescription("Фото").assertIsDisplayed()
        onNodeWithText("Недоступно здесь").assertIsDisplayed()
        // The only download action belongs to the available voice; the protected
        // document is a neutral status card, not a clickable download.
        onAllNodesWithText("Скачать").assertCountEquals(1)
        runOnIdle { check(gateway.requests.containsAll(setOf(1,3))); check(2 !in gateway.requests && 4 !in gateway.requests && 5 !in gateway.requests) }
        onNodeWithContentDescription("Фото").performClick()
        onNodeWithTag("photoViewerImage").assertIsDisplayed()
        runOnIdle { check(2 in gateway.requests) }
        capture("chat-media-viewer")
        onNodeWithText("Закрыть фото").performClick()
        onNodeWithText("Скачать").performClick()
        onNodeWithText("Загрузка: 35%").assertIsDisplayed()
        capture("chat-media-progress")
        runOnIdle { gateway.completeVoice() }
        onNodeWithText("Загружено в кэш приложения").assertIsDisplayed()
        onAllNodesWithText("Скачать").assertCountEquals(0)
        capture("chat-media-cached")
        runOnIdle { check(4 in gateway.requests && 5 !in gateway.requests) }
    }
}
private class DesktopMediaWorkspaceFixture : Telegram, ChatMediaGateway {
    private val picture:ByteArray = ByteArrayOutputStream().also { out ->
        val bitmap=BufferedImage(80,60,BufferedImage.TYPE_INT_RGB)
        val canvas=bitmap.createGraphics()
        try { canvas.color=Color(40,72,155); canvas.fillRect(0,0,80,60);canvas.color=Color.ORANGE; canvas.fillOval(20,10,40,40) }
        finally { canvas.dispose() }
        ImageIO.write(bitmap,"png",out)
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
    fun completeVoice() { voiceState.value = ChatMediaTransfer.Cached(null, byteArrayOf(1, 2, 3)) }
}
