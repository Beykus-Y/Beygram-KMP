package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.profiles.*
import com.beykus.beygram.kmp.ui.AppearanceStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import io.xbot.tdlib.api.GetMe
import io.xbot.tdlib.api.GetUserFullInfo
import io.xbot.tdlib.api.GetOption
import io.xbot.tdlib.api.parseTdObject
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
            assertFalse(exists("ownProfileEditBio")) // Unknown full-info is not an edit capability.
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

    @Test fun ownBioNativeWriteRequiresKnownFreshBaselineAndExactOwnerRoute() = runBlocking {
        val root=Files.createTempDirectory("self-bio-native").toFile()
        val native=EngineTdFixture()
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        try {
            withTimeout(25_000) {
                loginEngineGatewayToReady(gateway)
                val owner=gateway.verifiedDocumentOwner.first { it==99L }!!
                val identity=SelfProfileEditIdentity(owner,gateway.authEpoch.value,gateway.replyProbe.value)
                val session=assertNotNull(gateway.openSelfProfileName(identity))
                val unknown=assertNotNull(session.load())
                assertNull(unknown.bio)
                assertEquals(SelfProfileNameResult.Invalid,session.saveBio(unknown,"Never blind"){true})
                native.selfBio="Original"
                native.bioLengthMax=140
                val original=assertNotNull(session.load())
                assertEquals("Original",original.bio)
                assertEquals(140,original.bioLimit)
                assertEquals(70,selfProfileBioCount("😀".repeat(70)))
                assertTrue(validSelfProfileBio("😀".repeat(140),140))
                assertFalse(validSelfProfileBio("😀".repeat(141),140))
                assertFalse(validSelfProfileBio("\uD800",140))
                assertEquals(SelfProfileNameResult.Unchanged,session.saveBio(original,"Original"){true})
                assertEquals(SelfProfileNameResult.Invalid,session.saveBio(original,"x".repeat(141)){true})
                native.bioLengthMax=70
                assertEquals(SelfProfileNameResult.Invalid,session.saveBio(original,"x".repeat(71)){true})
                native.bioLengthMax=140
                native.selfBio="Externally changed"
                assertEquals(SelfProfileNameResult.ChangedExternally,session.saveBio(original,"New"){true})
                assertTrue(native.requestsOf("setBio").isEmpty())
                val updated=assertNotNull(session.load())
                native.selfUserId=100L
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveBio(updated,"Other"){true})
                native.selfUserId=99L
                assertTrue(native.requestsOf("setBio").isEmpty())

                // Losing the explicit edit route while the fresh full-info receipt
                // is pending must prevent dispatch even though identity remains Ready.
                var routeOpen=true
                native.deferNextSelfBio=true
                val staleRoute=async { session.saveBio(updated,"Late"){routeOpen} }
                while(native.deferredSelfBio==null) delay(5)
                routeOpen=false
                native.answerDeferredSelfBio()
                assertEquals(SelfProfileNameResult.Retired,staleRoute.await())
                assertTrue(native.requestsOf("setBio").isEmpty())

                native.rejectNextSetBio=true
                val exact="  New 😀\nLine  "
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveBio(updated,exact){true})
                assertEquals("Externally changed",native.selfBio)
                assertEquals(1,native.requestsOf("setBio").size)
                val retryBaseline=assertNotNull(session.load())
                assertEquals(SelfProfileNameResult.Accepted,session.saveBio(retryBaseline,exact){true})
                assertEquals(2,native.requestsOf("setBio").size)
                assertEquals(exact,native.requestsOf("setBio").last()["bio"]?.jsonPrimitive?.content)
                val fresh=assertNotNull(session.load())
                assertEquals(exact,fresh.bio)
                assertEquals(SelfProfileNameResult.Accepted,session.saveBio(fresh,""){true})
                assertEquals(3,native.requestsOf("setBio").size)
                // The actual pinned serializer omits a default empty string; the native
                // decoder interprets this as a deliberate clear, not a missing receipt.
                assertFalse(native.requestsOf("setBio").last().containsKey("bio"))
                assertEquals("",native.selfBio)
                assertEquals("",assertNotNull(session.load()).bio)

                // A failed full-info request is not an authoritative empty value.
                val empty=assertNotNull(session.load())
                native.selfBio=null
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveBio(empty,"Must not write"){true})
                assertEquals(3,native.requestsOf("setBio").size)
                native.selfBio=""
                native.omitSelfBioField=true
                assertNull(assertNotNull(session.load()).bio)
                assertEquals(SelfProfileNameResult.Unconfirmed,session.saveBio(empty,"Must not write"){true})
                assertEquals(3,native.requestsOf("setBio").size)
                native.omitSelfBioField=false
                native.bioLengthMax=null
                assertEquals(70,assertNotNull(session.load()).bioLimit)
                native.deferNextSelfBio=true
                val oldProbe=async { session.saveBio(empty,"Late"){true} }
                while(native.deferredSelfBio==null) delay(5)
                native.emitAuth("authorizationStateReady")
                gateway.replyProbe.first { it!=identity.probe }
                native.answerDeferredSelfBio()
                assertEquals(SelfProfileNameResult.Retired,oldProbe.await())
                assertFalse(session.isCurrent())
                assertNull(session.load())
                assertEquals(3,native.requestsOf("setBio").size)
                assertTrue(native.requestsOf("setName").isEmpty())
                assertTrue(native.requestsOf("setUsername").isEmpty())
                assertTrue(native.requestsOf("downloadFile").isEmpty())
            }
        } finally {
            try { withTimeout(5_000) { gateway.shutdown() } }
            finally { native.finish(); root.deleteRecursively() }
        }
    }


    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun delayedOptionalBioLimitDoesNotEraseVerifiedProfile() = runTest {
        val user=parseTdObject("""{"@type":"user","id":99,"first_name":"Self","last_name":"User",
            "status":{"@type":"userStatusEmpty"},"type":{"@type":"userTypeRegular"}}""")
        val full=parseTdObject("""{"@type":"userFullInfo","bio":{"@type":"formattedText","text":"Current bio"},
            "gift_settings":{"@type":"giftSettings","accepted_gift_types":{"@type":"acceptedGiftTypes"}}}""")
        val calls=mutableListOf<String>()
        val session=SelfProfileNameSession(SelfProfileEditIdentity(99L,1L,1L),{true},Mutex()) { request, guard ->
            check(guard())
            when (request) {
                GetMe -> { calls += "me"; delay(7_000); user }
                is GetUserFullInfo -> { calls += "full"; assertEquals(99L,request.userId); delay(4_000); full }
                is GetOption -> { calls += "option"; assertEquals("bio_length_max",request.name)
                    delay(30_000); error("The optional lookup must time out first") }
                else -> error("Unexpected native mutation")
            }
        }
        // On the old combined timeout, 7+4+5s erased the verified name/bio.
        val profile=assertNotNull(session.load())
        assertEquals(16_000L,testScheduler.currentTime)
        assertEquals("Self User",profile.title)
        assertEquals("Current bio",profile.bio)
        assertEquals(70,profile.bioLimit)
        assertEquals(listOf("me","full","option"),calls)
    }

    @Test fun compactActualAppOwnBio() = ownBioUi(430,800,true)
    @Test fun wideActualAppOwnBio() = ownBioUi(1280,800,false)

    private fun ownBioUi(width: Int,height: Int,compact: Boolean) = runDesktopComposeUiTest(width,height) {
        val root=Files.createTempDirectory("self-bio-app").toFile()
        val native=EngineTdFixture(autoReadyOnStart=true).apply {
            chatIds += 42L
            chatTitles[42]="Profile fixture"
            selfBio="Existing description"
            bioLengthMax=70
        }
        val gateway=TdGateway(root.absolutePath,native,GhostModeController())
        val mounted=mutableStateOf(true)
        val appearance=object: AppearanceStore {
            override fun read(): String="1:Dark:Material"
            override fun write(record: String) {}
        }
        fun exists(tag: String)=onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        fun capture() {
            val file=File("build/reports/chat-media-frames/own-bio-${if(compact) "compact" else "wide"}.png")
            file.parentFile.mkdirs()
            org.jetbrains.skia.Image.makeFromBitmap(onNodeWithTag("ownProfileDialog",useUnmergedTree=true).captureToImage().asSkiaBitmap()).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { file.writeBytes(it.bytes) }
            }
        }
        try {
            setContent { if(mounted.value) App(gateway,appearanceStore=appearance,enableNotifications=false) }
            waitUntil(timeoutMillis=8_000) { gateway.verifiedDocumentOwner.value==99L && exists(if(compact) "compactOwnProfile" else "drawerTrigger") }
            if(compact) onNodeWithTag("compactOwnProfile").performClick()
            else {
                onNodeWithTag("drawerTrigger").performClick()
                waitUntil(timeoutMillis=8_000) { exists("drawerOwnProfile") }
                onNodeWithTag("drawerOwnProfile").performClick()
            }
            waitUntil(timeoutMillis=8_000) { exists("ownProfileEditBio") }
            onNodeWithText("Existing description").assertIsDisplayed()
            val oldBioAction=checkNotNull(onNodeWithTag("ownProfileEditBio").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileFirstName").performTextReplacement("Unsaved name")
            // An accessibility service retaining the prior profile action must not
            // switch editors or discard the current name draft.
            runOnIdle { oldBioAction() }
            onNodeWithTag("ownProfileFirstName").assertTextContains("Unsaved name")
            assertFalse(exists("ownProfileBio"))
            val oldNameSave=checkNotNull(onNodeWithTag("ownProfileSaveName").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").performClick()
            onNodeWithTag("ownProfileEditName").performClick()
            onNodeWithTag("ownProfileFirstName").performTextReplacement("New name draft")
            onNodeWithTag("ownProfileSaveName").assertIsEnabled()
            // Same profile, session and field; only entry revision differs.
            runOnIdle { assertFalse(oldNameSave()) }
            onNodeWithTag("ownProfileFirstName").assertTextContains("New name draft")
            assertTrue(native.requestsOf("setName").isEmpty())
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").performClick()
            assertTrue(native.requestsOf("setName").isEmpty())
            onNodeWithTag("ownProfileEditBio").performClick()
            onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
            onNodeWithTag("ownProfileBio").performTextReplacement("😀".repeat(71))
            onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
            onNodeWithText("71 / 70").assertIsDisplayed()
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").assertIsDisplayed().performClick()
            assertTrue(native.requestsOf("setBio").isEmpty())
            onNodeWithTag("ownProfileEditBio").performClick()
            onNodeWithTag("ownProfileBio").performTextReplacement("First valid draft")
            val oldBioSave=checkNotNull(onNodeWithTag("ownProfileSaveBio").assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            onNodeWithTag("ownProfileEditBack").performClick()
            onNodeWithTag("ownProfileDiscard").performClick()
            onNodeWithTag("ownProfileEditBio").performClick()
            val rejected="Rejected multiline\nDraft"
            onNodeWithTag("ownProfileBio").performTextReplacement(rejected)
            onNodeWithTag("ownProfileSaveBio").assertIsEnabled()
            runOnIdle { assertFalse(oldBioSave()) }
            onNodeWithTag("ownProfileBio").assertTextContains(rejected)
            assertTrue(native.requestsOf("setBio").isEmpty())
            native.rejectNextSetBio=true
            onNodeWithTag("ownProfileSaveBio").performClick()
            waitUntil(timeoutMillis=8_000) { exists("ownProfileBioError") && native.requestsOf("setBio").size==1 }
            onNodeWithTag("ownProfileBio").assertTextContains(rejected).assertIsEnabled()
            onNodeWithTag("ownProfileSaveBio").assertIsEnabled()
            assertEquals(rejected,native.requestsOf("setBio").single()["bio"]?.jsonPrimitive?.content)
            assertEquals("Existing description",native.selfBio)
            waitForIdle()
            assertEquals(1,native.requestsOf("setBio").size) // no automatic resend
            if (compact) {
                // An unavailable readback keeps the draft read-only until explicit refresh.
                native.selfBio=null
                onNodeWithTag("ownProfileSaveBio").performClick()
                waitUntil(timeoutMillis=8_000) { exists("ownProfileBioRefresh") }
                onNodeWithTag("ownProfileBio").assertTextContains(rejected).assertIsNotEnabled()
                onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
                assertEquals(1,native.requestsOf("setBio").size)
                native.selfBio="Externally changed"
                onNodeWithTag("ownProfileBioRefresh").performClick()
                waitUntil(timeoutMillis=8_000) { exists("ownProfileBioConflict") }
                onNodeWithTag("ownProfileBioConflict").assertTextContains("Externally changed",substring=true)
                onNodeWithTag("ownProfileSaveBio").assertIsNotEnabled()
                onNodeWithTag("ownProfileBioKeepDraft").performClick()
                onNodeWithTag("ownProfileBio").assertTextContains(rejected).assertIsEnabled()
                assertEquals(1,native.requestsOf("setBio").size)
            }
            onNodeWithTag("ownProfileBio").performTextReplacement("New description 😀")
            onNodeWithTag("ownProfileSaveBio").assertIsEnabled()
            capture()
            onNodeWithTag("ownProfileSaveBio").performClick()
            waitUntil(timeoutMillis=8_000) {
                native.requestsOf("setBio").size==2 &&
                    onAllNodesWithText("Описание сохранено").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("New description 😀").assertIsDisplayed()
            assertEquals("New description 😀",native.requestsOf("setBio").last()["bio"]?.jsonPrimitive?.content)
            runOnIdle { oldBioAction() }
            assertFalse(exists("ownProfileBio"))
            onNodeWithText("New description 😀").assertIsDisplayed()
            val disposedAction=checkNotNull(onNodeWithTag("ownProfileEditBio").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            onNodeWithContentDescription("Закрыть профиль").performClick()
            waitUntil(timeoutMillis=8_000) { !exists("ownProfileDialog") }
            runOnIdle { disposedAction() }
            assertFalse(exists("ownProfileDialog"))
            assertEquals(2,native.requestsOf("setBio").size)
            assertTrue(native.requestsOf("setName").isEmpty())
            assertTrue(native.requestsOf("setUsername").isEmpty())
            assertTrue(native.requestsOf("downloadFile").isEmpty())
        } finally {
            try { runOnIdle { mounted.value=false }; waitForIdle() }
            finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish(); root.deleteRecursively() }
            }
        }
    }
}
