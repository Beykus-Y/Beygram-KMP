package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.profiles.*
import com.beykus.beygram.kmp.ui.AppearanceStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class OwnProfileNameDesktopTest {
    @Test fun exactSelfNameNativeMutationRejectsStaleBaselineOwnerAndRoute() = runBlocking {
        val root=Files.createTempDirectory("self-name-native").toFile()
        val native=EngineTdFixture()
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        try {
            withTimeout(20_000) {
                loginEngineGatewayToReady(gateway)
                val owner=gateway.verifiedDocumentOwner.first { it==99L }!!
                val identity=SelfProfileEditIdentity(owner,gateway.authEpoch.value,gateway.replyProbe.value)
                assertNull(gateway.openSelfProfileName(identity.copy(owner=100L)))
                val session=assertNotNull(gateway.openSelfProfileName(identity))
                val original=assertNotNull(session.load())
                assertEquals("Self",original.firstName)
                assertEquals("User",original.lastName)
                assertNull(original.bio) // fixture full-info unavailable: never invent an editable value
                assertTrue(native.requestsOf("setName").isEmpty())
                assertEquals(SelfProfileNameResult.Invalid,session.saveName(original," ","User"){true})
                assertEquals(SelfProfileNameResult.Invalid,session.saveName(original,"x".repeat(65),""){true})
                assertEquals(SelfProfileNameResult.Unchanged,session.saveName(original," Self "," User "){true})
                native.selfFirstName="Changed elsewhere"
                assertEquals(SelfProfileNameResult.ChangedExternally,session.saveName(original,"New","Name"){true})
                assertTrue(native.requestsOf("setName").isEmpty())
                val updated=assertNotNull(session.load())
                native.selfUserId=100L
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveName(updated,"New","Name"){true})
                assertTrue(native.requestsOf("setName").isEmpty())
                native.selfUserId=99L

                // Explicit route disappears while fresh GetMe is in flight.
                var routeOpen=true
                native.deferNextGetMe=true
                val staleRoute=async { session.saveName(updated,"New","Name"){routeOpen} }
                while(native.deferredGetMe==null) delay(5)
                routeOpen=false
                native.answerDeferredGetMe()
                assertEquals(SelfProfileNameResult.Retired,staleRoute.await())
                assertTrue(native.requestsOf("setName").isEmpty())

                native.rejectNextSetName=true
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveName(updated,"New","Name"){true})
                assertEquals("Changed elsewhere",native.selfFirstName)
                assertEquals(1,native.requestsOf("setName").size)
                assertEquals(SelfProfileNameResult.Accepted,session.saveName(updated," New "," Name "){true})
                assertEquals(2,native.requestsOf("setName").size)
                val request=native.requestsOf("setName").last()
                assertEquals("New",request["first_name"]?.jsonPrimitive?.content)
                assertEquals("Name",request["last_name"]?.jsonPrimitive?.content)
                val actual=assertNotNull(session.load())
                assertEquals("New Name",actual.title)

                // Same-client duplicate Ready clears the old positive owner/probe.
                native.deferNextGetMe=true
                val oldProbe=async { session.saveName(actual,"Late","Name"){true} }
                while(native.deferredGetMe==null) delay(5)
                native.emitAuth("authorizationStateReady")
                gateway.replyProbe.first { it!=identity.probe }
                native.answerDeferredGetMe()
                assertEquals(SelfProfileNameResult.Retired,oldProbe.await())
                assertFalse(session.isCurrent())
                assertNull(session.load())
                assertEquals(2,native.requestsOf("setName").size)
                assertTrue(native.requestsOf("setBio").isEmpty())
                assertTrue(native.requestsOf("setUsername").isEmpty())
            }
        } finally {
            try { withTimeout(5_000) { gateway.shutdown() } }
            finally { native.finish(); root.deleteRecursively() }
        }
    }

    @Test fun compactActualAppOwnAvatarOpensNativeProfileAndExplicitNameEditor() = runDesktopComposeUiTest(390,844) {
        val root=Files.createTempDirectory("self-profile-app").toFile()
        val native=EngineTdFixture(autoReadyOnStart=true).apply {
            chatIds += 42L
            chatTitles[42]="Profile fixture"
        }
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        val mounted=mutableStateOf(true)
        val appearance=object: AppearanceStore {
            override fun read(): String="1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String)=onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        fun capture(name: String) {
            val file=File("build/reports/chat-media-frames/$name.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onNodeWithTag("ownProfileDialog",useUnmergedTree=true).captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { file.writeBytes(it.bytes) }
            }
        }
        try {
            setContent { if(mounted.value) App(gateway,appearanceStore=appearance,enableNotifications=false) }
            waitUntil(timeoutMillis=8_000) { gateway.verifiedDocumentOwner.value==99L && exists("compactOwnProfile") }
            val avatar=onNodeWithTag("compactOwnProfile").assertHasClickAction().assertIsDisplayed()
            assertTrue(avatar.fetchSemanticsNode().boundsInRoot.height>=48f)
            waitUntil(timeoutMillis=8_000) { native.requestsOf("getUserFullInfo").isNotEmpty() }
            waitForIdle()
            // EngineTdFixture supplies a real native self-photo id (300).
            // Merely mounting the compact profile entry must never schedule
            // this (or any other) file transfer. The entry uses honest initials.
            assertTrue(native.requestsOf("downloadFile").isEmpty())
            avatar.performClick()
            waitUntil(timeoutMillis=8_000) { exists("ownProfileEditName") }
            assertTrue(native.requestsOf("setName").isEmpty())
            capture("own-profile-native")
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileSaveName").assertIsNotEnabled()
            capture("own-profile-name-editor")
            onNodeWithTag("ownProfileFirstName").performTextReplacement("Unsaved")
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").assertIsDisplayed().performClick()
            onNodeWithTag("ownProfileEditName").assertIsDisplayed().performClick()
            assertTrue(native.requestsOf("setName").isEmpty())
            onNodeWithTag("ownProfileFirstName").performTextReplacement("New")
            onNodeWithTag("ownProfileLastName").performTextReplacement("Name")
            val beforeMe=native.requestsOf("getMe").size
            val beforeFull=native.requestsOf("getUserFullInfo").size
            onNodeWithTag("ownProfileSaveName").assertIsEnabled().performClick()
            waitUntil(timeoutMillis=8_000) {
                native.requestsOf("setName").size==1 &&
                    native.requestsOf("getMe").size>=beforeMe+3 &&
                    native.requestsOf("getUserFullInfo").size>=beforeFull+2 &&
                    onAllNodesWithText("Имя сохранено").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("New Name").assertIsDisplayed()
            assertTrue(native.requestsOf("downloadFile").isEmpty())
            assertEquals("New",native.requestsOf("setName").single()["first_name"]?.jsonPrimitive?.content)
            assertEquals("Name",native.requestsOf("setName").single()["last_name"]?.jsonPrimitive?.content)
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileFirstName").performTextReplacement("Stale")
            native.deferNextGetMe=true
            native.emitAuth("authorizationStateReady")
            waitUntil(timeoutMillis=8_000) { native.deferredGetMe!=null && !exists("ownProfileDialog") && !exists("compactOwnProfile") }
            native.answerDeferredGetMe()
            waitUntil(timeoutMillis=8_000) { exists("compactOwnProfile") }
            assertFalse(exists("ownProfileDialog"))
            // The same real capability is reachable from the existing Desktop-style drawer.
            onNodeWithTag("drawerTrigger").performClick()
            waitUntil(timeoutMillis=8_000) { exists("drawerOwnProfile") }
            onNodeWithTag("drawerOwnProfile").assertHasClickAction().performClick()
            waitUntil(timeoutMillis=8_000) { exists("ownProfileEditName") }
            onNodeWithText("New Name").assertIsDisplayed()
            assertEquals(1,native.requestsOf("setName").size)
        } finally {
            try { runOnIdle { mounted.value=false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
