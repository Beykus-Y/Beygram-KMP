package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import java.nio.file.Files

@OptIn(ExperimentalTestApi::class)
class DesktopAppearanceTest {
    @Test fun desktopPersistsOnlyTheAppearanceRecordAcrossFreshStoreObjects() {
        val dir=Files.createTempDirectory("appearance-fixture-")
        try {
            val path=dir.resolve("appearance.txt")
            assertNull(DesktopAppearance(path).read())
            DesktopAppearance(path).write("1:Dark:Material")
            assertEquals("1:Dark:Material",DesktopAppearance(path).read())
            DesktopAppearance(path).write("1:Amoled:LiquidGlass")
            assertEquals("1:Amoled:LiquidGlass",DesktopAppearance(path).read())
            Files.writeString(path,"x".repeat(65))
            assertNull(DesktopAppearance(path).read())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun localSettingsSurviveRemountWithoutRecreatingTheWorkspaceWhileEditing() = runDesktopComposeUiTest(1160,760) {
        val store = AppearanceFixture()
        val gateway = AppearanceGateway()
        var mount by mutableStateOf(0)
        setContent { key(mount) { App(gateway,appearanceStore=store) } }

        onNodeWithText("Settings test chat").performClick()
        onNode(hasSetTextAction()).performTextInput("unsent settings fixture")
        onNodeWithContentDescription("Оформление").performClick()
        onNodeWithText("AMOLED").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Material 3").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Готово").performClick()
        onNodeWithText("unsent settings fixture").assertExists()
        runOnIdle { assertEquals("1:Amoled:Material",store.record); mount++ }
        onNodeWithContentDescription("Оформление").performClick()
        onNodeWithText("AMOLED").assertIsSelected()
        onNodeWithText("Material 3").assertIsSelected()
        onNodeWithText("Готово").performClick()
    }

    @Test fun compactAmoledAppearanceIsOpaqueWithReachableFooterAndLastChoice() = runDesktopComposeUiTest(320,640) {
        val store = AppearanceFixture().apply { record = "1:Amoled:LiquidGlass" }
        val gateway = AppearanceGateway()
        setContent { App(gateway,appearanceStore=store) }
        onNodeWithContentDescription("Оформление").performClick()
        onNodeWithTag("appearanceDone").assertIsDisplayed()
        val surface = onNodeWithTag("appearanceDialogSurface")
        surface.assertIsDisplayed()
        val frame = surface.captureToImage()
        // The narrow side gutter is inside the panel, away from text/row fill/rim.
        // On this fixture at density 1 the opaque AMOLED surface is #0A0A0D.
        val pixel = IntArray(1)
        frame.readPixels(pixel,startX=5,startY=frame.height/2,width=1,height=1)
        val rgb = pixel[0] and 0x00ffffff
        assertEquals(0x000A0A0D,rgb,"Modal surface must mask the underlying workspace")
        onNodeWithTag("appearanceStyleClassic").performScrollTo().performClick().assertIsSelected()
        onNodeWithTag("appearanceStyleLiquidGlass").performScrollTo().performClick().assertIsSelected()
        onNodeWithTag("appearanceDone").assertIsDisplayed()
        val path = java.io.File("build/reports/chat-media-frames","appearance-compact-amoled.png")
        path.parentFile.mkdirs()
        org.jetbrains.skia.Image.makeFromBitmap(surface.captureToImage().asSkiaBitmap()).use { image ->
            checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { path.writeBytes(it.bytes) }
        }
        onNodeWithTag("appearanceDone").performClick()
        runOnIdle { assertEquals("1:Amoled:LiquidGlass",store.record) }
    }

    @Test fun appearanceRemainsReachableInNarrowRtlAtTwoHundredPercentFontScale() = runDesktopComposeUiTest(320,800) {
        val store = AppearanceFixture()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
                val gateway = remember { AppearanceGateway() }
                App(gateway,appearanceStore=store)
            }
        }
        onNodeWithContentDescription("Оформление").performClick()
        onNodeWithText("AMOLED").performScrollTo().performClick()
        onNodeWithText("Classic").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Готово").assertIsDisplayed().performClick()
        runOnIdle { assertEquals("1:Amoled:MaterialClassic",store.record) }
        onNodeWithContentDescription("Оформление").assertIsDisplayed()
    }
}
private class AppearanceFixture : AppearanceStore {
    var record: String? = "bad-version:Dark:BadStyle"
    override fun read(): String? = record
    override fun write(record: String) { this.record = record }
}

private class AppearanceGateway : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity=1)
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId:Int,apiHash:String) = error("No live account")
    override suspend fun authenticate(step:LoginStep,value:String) = error("No live account")
    override suspend fun chats() = listOf(ChatRow(17,"Settings test chat"))
    override suspend fun open(chat:Long) {}
    override suspend fun history(chat:Long) = listOf(TextRow(1,"Appearance fixture",false))
    override suspend fun leave(chat:Long) {}
    override suspend fun send(chat:Long,text:String) = error("Unexpected send")
    override suspend fun shutdown() {}
    override fun close() {}
}
