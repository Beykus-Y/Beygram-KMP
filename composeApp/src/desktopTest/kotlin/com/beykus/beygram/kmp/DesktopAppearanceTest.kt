package com.beykus.beygram.kmp

import androidx.compose.runtime.*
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
        onNodeWithContentDescription("Appearance").performClick()
        onNodeWithText("AMOLED black").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Material 3").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Done").performClick()
        onNodeWithText("unsent settings fixture").assertExists()
        runOnIdle { assertEquals("1:Amoled:Material",store.record); mount++ }
        onNodeWithContentDescription("Appearance").performClick()
        onNodeWithText("AMOLED black").assertIsSelected()
        onNodeWithText("Material 3").assertIsSelected()
        onNodeWithText("Done").performClick()
    }

    @Test fun appearanceRemainsReachableInNarrowRtlAtTwoHundredPercentFontScale() = runDesktopComposeUiTest(320,800) {
        val store = AppearanceFixture()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
                val gateway = remember { AppearanceGateway() }
                App(gateway,appearanceStore=store)
            }
        }
        onNodeWithContentDescription("Appearance").performClick()
        onNodeWithText("AMOLED black").performScrollTo().performClick()
        onNodeWithText("Classic (M2-inspired)").performScrollTo().performClick().assertIsSelected()
        onNodeWithText("Done").assertIsDisplayed().performClick()
        runOnIdle { assertEquals("1:Amoled:MaterialClassic",store.record) }
        onNodeWithContentDescription("Appearance").assertIsDisplayed()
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
