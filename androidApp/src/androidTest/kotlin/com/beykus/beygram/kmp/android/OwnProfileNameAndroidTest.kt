package com.beykus.beygram.kmp.android

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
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

/** Actual Android App/own profile dialog and typed TdGateway over offline native transport. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class OwnProfileNameAndroidTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()

    @Test fun ownAvatarNameEditAndNativeBackUseExactOfflineAccount(): Unit = with(compose) {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val context=instrument.targetContext
        val root=File(context.noBackupFilesDir,"own-profile-fixture-"+UUID.randomUUID()).apply { check(mkdir()) }.canonicalFile
        val native=AndroidAccountsNativeFixture()
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance=object: AppearanceStore {
            override fun read(): String="1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String)=onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        fun shot(name: String) {
            waitForIdle()
            val bitmap=onNodeWithTag("ownProfileDialog",useUnmergedTree=true).captureToImage().asAndroidBitmap()
            try { File(context.filesDir,name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { bitmap.recycle() }
        }
        try {
            setContent { if(mounted) App(gateway,appearanceStore=appearance,enableNotifications=false) }
            runBlocking {
                withTimeout(12_000) {
                    gateway.login.first { it==LoginStep.AppKeys }
                    gateway.configure(123,"offline-fixture-key")
                    gateway.login.first { it==LoginStep.Phone }
                    gateway.authenticate(LoginStep.Phone,"+10000000001")
                    gateway.login.first { it==LoginStep.Code }
                    gateway.authenticate(LoginStep.Code,"12345")
                    gateway.login.first { it==LoginStep.Ready }
                    gateway.verifiedDocumentOwner.first { it==900001L }
                }
            }
            waitUntil(timeoutMillis=8_000) { exists("compactOwnProfile") }
            onNodeWithTag("compactOwnProfile").assertHasClickAction().assertIsDisplayed().performClick()
            waitUntil(timeoutMillis=8_000) { exists("ownProfileEditName") }
            assertFalse(exists("ownProfileEditBio")) // Unknown full-info is not an edit capability.
            assertTrue(native.requestsOf("setName").isEmpty())
            onNodeWithText("Primary Fixture").assertIsDisplayed()
            shot("own-profile-android.png")
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileSaveName").assertIsNotEnabled()
            shot("own-profile-name-editor-android.png")
            onNodeWithTag("ownProfileFirstName").performTextReplacement("Unsaved")
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").assertIsDisplayed().performClick()
            assertTrue(native.requestsOf("setName").isEmpty())
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileFirstName").performTextReplacement("Android")
            onNodeWithTag("ownProfileLastName").performTextReplacement("Fixture")
            onNodeWithTag("ownProfileSaveName").assertIsEnabled().performClick()
            waitUntil(timeoutMillis=8_000) {
                native.requestsOf("setName").size==1 &&
                    onAllNodesWithText("Имя сохранено").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Android Fixture").assertIsDisplayed()
            val (client,request)=native.requestsOf("setName").single()
            assertEquals(native.currentClientId,client)
            assertEquals("Android",request.getString("first_name"))
            assertEquals("Fixture",request.getString("last_name"))
            // The profile view has no active editor; Back returns to the chat list.
            instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUntil(timeoutMillis=8_000) { !exists("ownProfileDialog") && exists("compactOwnProfile") }
            assertEquals(1,native.requestsOf("setName").size)
            assertTrue(native.requestsOf("setBio").isEmpty())
            assertTrue(native.requestsOf("setUsername").isEmpty())
        } finally {
            try { runOnIdle { mounted=false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }

    @Test fun ownBioEditDiscardAndExactNativeReadback(): Unit = with(compose) {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val context=instrument.targetContext
        val root=File(context.noBackupFilesDir,"own-bio-fixture-"+UUID.randomUUID()).apply { check(mkdir()) }.canonicalFile
        val native=AndroidAccountsNativeFixture().apply { ownBioFixture = true }
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        var mounted by mutableStateOf(true)
        val appearance=object: AppearanceStore {
            override fun read(): String="1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String)=onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if(mounted) App(gateway,appearanceStore=appearance,enableNotifications=false) }
            runBlocking {
                withTimeout(12_000) {
                    gateway.login.first { it==LoginStep.AppKeys }
                    gateway.configure(123,"offline-fixture-key")
                    gateway.login.first { it==LoginStep.Phone }
                    gateway.authenticate(LoginStep.Phone,"+10000000001")
                    gateway.login.first { it==LoginStep.Code }
                    gateway.authenticate(LoginStep.Code,"12345")
                    gateway.login.first { it==LoginStep.Ready }
                    gateway.verifiedDocumentOwner.first { it==900001L }
                }
            }
            waitUntil(timeoutMillis=8_000) { exists("compactOwnProfile") }
            onNodeWithTag("compactOwnProfile").performClick()
            waitUntil(timeoutMillis=8_000) { exists("ownProfileEditBio") }
            onNodeWithText("Android bio fixture").assertIsDisplayed()
            onNodeWithTag("ownProfileEditBio").performClick()
            onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
            onNodeWithTag("ownProfileBio").performTextReplacement("😀".repeat(71))
            onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
            onNodeWithText("71 / 70").assertExists()
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").assertIsDisplayed().performClick()
            assertTrue(native.requestsOf("setBio").isEmpty())
            onNodeWithTag("ownProfileEditBio").performClick()
            onNodeWithTag("ownProfileBio").performTextReplacement("Android description 😀")
            onNodeWithTag("ownProfileSaveBio").assertIsEnabled()
            // Capture the actual editor after input (the IME may be visible).
            waitForIdle()
            val bitmap=onNodeWithTag("ownProfileDialog",useUnmergedTree=true).captureToImage().asAndroidBitmap()
            try { File(context.filesDir,"own-bio-editor-android.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { bitmap.recycle() }
            onNodeWithTag("ownProfileSaveBio").performClick()
            waitUntil(timeoutMillis=8_000) {
                native.requestsOf("setBio").size==1 &&
                    onAllNodesWithText("Описание сохранено").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Android description 😀").assertIsDisplayed()
            val (client,request)=native.requestsOf("setBio").single()
            assertEquals(native.currentClientId,client)
            assertEquals("Android description 😀", request.getString("bio"))
            onNodeWithTag("ownProfileEditBio").performClick()
            onNodeWithTag("ownProfileBio").performTextReplacement("")
            onNodeWithTag("ownProfileSaveBio").assertIsEnabled().performClick()
            waitUntil(timeoutMillis=8_000) {
                native.requestsOf("setBio").size==2 &&
                    onAllNodesWithText("Описание сохранено").fetchSemanticsNodes().isNotEmpty()
            }
            // Explicit empty SetBio is an omitted default string on this pinned wire.
            val (clearClient,clearRequest)=native.requestsOf("setBio").last()
            assertEquals(native.currentClientId,clearClient)
            assertFalse(clearRequest.has("bio"))
            onNodeWithText("Android description 😀").assertDoesNotExist()
            onNodeWithTag("ownProfileEditBio").performClick()
            assertEquals("",onNodeWithTag("ownProfileBio").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
            assertEquals(2,native.requestsOf("setBio").size)
            assertTrue(native.requestsOf("setName").isEmpty())
            assertTrue(native.requestsOf("setUsername").isEmpty())
            assertTrue(native.requestsOf("downloadFile").isEmpty())
        } finally {
            try { runOnIdle { mounted=false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
