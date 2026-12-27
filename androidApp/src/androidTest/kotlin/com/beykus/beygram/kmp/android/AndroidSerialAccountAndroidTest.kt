package com.beykus.beygram.kmp.android

import android.view.KeyEvent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.*
import com.beykus.beygram.kmp.drafts.TextDraftStatus
import com.beykus.beygram.kmp.notifications.*
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Actual Android account selector and App, real TdGateway/serial retirement
 * over a scripted native JSON transport. All paths are a disposable fixture.
 */
@RunWith(AndroidJUnit4::class)
class AndroidSerialAccountAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun serialAccountSelectorKeepsDraftAndOwnerFencesAcrossSwitchAndRestore(): Unit = with(compose) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val root = File(context.noBackupFilesDir,"android-account-fixture-" + UUID.randomUUID().toString()).apply { check(mkdir()) }.canonicalFile
        val legacy = File(root,"tdlib-kmp").apply { check(mkdir()) }
        val marker = File(legacy,"fixture-primary-marker").apply { writeText("unchanged primary") }
        val legacyOutbox = File(root,"kmp-outbox").apply { check(mkdir()) }
        File(legacyOutbox,"primary-only").writeText("primary outbox")
        val fake = AndroidAccountsNativeFixture()
        var session = AndroidAccountSession.isolated(context,root,fake)
        var hosted = true
        var activityLease = session.attachActivity()
        var mounted by mutableStateOf(true)
        var presentedSession by mutableStateOf(session)
        var discarded = 0
        val chooser = DocumentChooser { LocalDocument(File(legacyOutbox,"primary-only").absolutePath,"fixture-review.txt",discardCopy = { discarded++ }) }
        val active = AtomicReference<TdGateway>()
        val home = AtomicReference<File>()
        val runtime = AndroidNotificationRuntime.get(context)
        val previousPrefs = runtime.preferences.state.value
        runtime.preferences.update(NotificationPreferences())
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Light:LiquidGlass"
            override fun write(record: String) {}
        }
        fun exists(tag: String) = onAllNodesWithTag(tag,useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun back() {
            instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitForIdle()
        }
        fun awaitGateway(previous: TdGateway? = null): TdGateway {
            waitUntil(timeoutMillis = 12_000) {
                val gateway = active.get()
                gateway != null && gateway !== previous && exists("androidAccounts")
            }
            return checkNotNull(active.get())
        }
        fun login(gateway: TdGateway, phone: String?, expected: Long) = runBlocking {
            withTimeout(12_000) {
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(123,"offline-fixture-key")
                if (phone != null) {
                    gateway.login.first { it == LoginStep.Phone }
                    gateway.authenticate(LoginStep.Phone,phone)
                    gateway.login.first { it == LoginStep.Code }
                    gateway.authenticate(LoginStep.Code,"12345")
                }
                gateway.login.first { it == LoginStep.Ready }
                gateway.verifiedDocumentOwner.first { it == expected }
            }
        }
        fun currentProof(gateway: TdGateway, slot: String): NotificationOwner {
            waitUntil(timeoutMillis = 12_000) {
                gateway.notificationOwner.value?.let { runtime.isActiveNotificationOwner(gateway,it,slot) } == true
            }
            return checkNotNull(gateway.notificationOwner.value)
        }
        fun openPicker() {
            onNodeWithTag("androidAccounts").assertIsEnabled().performClick()
            onNodeWithTag("androidAccountAdd").assertIsDisplayed()
        }
        val fixtures = mutableListOf(fake)
        var secondaryId: String? = null
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val legacyTrigger = "beygram_trigger_" + UUID.randomUUID().toString()
        val otherTrigger = "beygram_trigger_a-" + UUID.randomUUID().toString() + "_" + UUID.randomUUID().toString()
        fun postFixtureTrigger(tag: String) {
            val channel = "serial_account_fixture"
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                notificationManager.createNotificationChannel(NotificationChannel(channel,"Offline account fixture",NotificationManager.IMPORTANCE_LOW))
                Notification.Builder(context,channel)
            } else {
                @Suppress("DEPRECATION") Notification.Builder(context)
            }
            notificationManager.notify(tag,0,builder.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Offline fixture").build())
        }
        fun posted(tag: String) = notificationManager.activeNotifications.any { it.tag == tag }
        try {
            assertTrue(notificationManager.areNotificationsEnabled())
            setContent {
                if (mounted) AndroidAccountWorkspace(presentedSession,true) { gateway, accountHome, prefs, persist ->
                    SideEffect { active.set(gateway); home.set(accountHome) }
                    App(gateway,documentChooser = chooser,appearanceStore = appearance, persistedNotificationPreferences = prefs,
                        onPersistNotificationPreferences = persist)
                }
            }
            val first = awaitGateway()
            login(first,"+10000000001",900001L)
            val firstProof = currentProof(first,"legacy")
            waitUntil(timeoutMillis = 12_000) { onAllNodesWithText("Primary fixture").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(root,home.get())
            assertEquals(legacy.absolutePath,fake.requestsOf("setTdlibParameters").single().second.getString("database_directory"))

            // Real compact settings UI writes only the committed slot's store.
            onNodeWithTag("settingsNavButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("settingsNotifications") }
            onNodeWithTag("settingsNotifications").performScrollTo().performClick()
            onNodeWithTag("settingsNotificationsPreviews").assertIsOn().performClick().assertIsOff()
            waitUntil(timeoutMillis = 8_000) { !runtime.preferences.state.value.previews }
            back()
            waitUntil(timeoutMillis = 8_000) { exists("settingsCompactRoot") }
            back()
            waitUntil(timeoutMillis = 8_000) { !exists("settingsCompactSurface") }

            onNodeWithText("Primary fixture").performClick()
            waitUntil(timeoutMillis = 12_000) {
                onAllNodes(hasTestTag("composerField") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Прикрепить файл").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { exists("attachmentRemove-0") }
            val attachmentReview = onNodeWithTag("attachmentReview").fetchSemanticsNode().boundsInRoot
            val composer = onNodeWithTag("composerField").fetchSemanticsNode().boundsInRoot
            assertTrue(attachmentReview.bottom <= composer.top + 1f)
            assertTrue(attachmentReview.top > 0f)
            openPicker()
            onNodeWithTag("androidAccountAdd").performClick()
            onNodeWithTag("androidAccountsMediaBlocked").assertIsDisplayed()
            assertSame(first,active.get())
            assertTrue(fake.requestsOf("close").isEmpty())
            runOnIdle { assertEquals(0,discarded) }
            onNodeWithText("Закрыть").performClick()
            onNodeWithText("fixture-review.txt").assertIsDisplayed()
            onNodeWithTag("attachmentRemove-0").performClick()
            runOnIdle { assertEquals(1,discarded) }
            // App already owns the actual editor. Opening another session here
            // would replace that editor's token and make its edit callback stale.
            val oldClient = fake.currentClientId
            val oldDraftProbe = first.draftOwnerRevision.value
            assertTrue(first.draftIdentityVerified.value)
            fake.deferDraft = true
            onNodeWithTag("composerField").performTextReplacement("unsaved fixture draft")
            waitUntil(timeoutMillis = 8_000) { fake.pendingDraft != null }
            val pending = checkNotNull(fake.pendingDraft)
            assertEquals(oldClient,pending.client)
            assertEquals(42L,pending.request.getLong("chat_id"))
            assertEquals("unsaved fixture draft",pending.request.getJSONObject("draft_message")
                .getJSONObject("content").getJSONObject("text").getString("text"))
            openPicker()
            onNodeWithTag("androidAccountAdd").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("androidAccountsNotice") && !exists("androidAccountAdd") }
            assertSame(first,active.get())
            onNodeWithTag("composerField").assertTextContains("unsaved fixture draft")
            assertEquals(oldClient,fake.currentClientId)
            assertTrue(fake.requestsOf("close").isEmpty())
            assertTrue(runtime.isActiveNotificationOwner(first,firstProof,"legacy"))
            fake.answerDraft()
            // Leave the real chat first, disposing its only editor. A separate
            // read-only probe can now await the real acknowledged native draft
            // without replacing live composer authority.
            onNodeWithTag("chatBackButton").performClick()
            waitUntil(timeoutMillis = 8_000) { exists("chatListRow-42") && !exists("composerField") }
            val draft = runBlocking { withTimeout(12_000) {
                val probe = checkNotNull(first.openTextDraft(42L,oldDraftProbe))
                probe.state.first { it.status == TextDraftStatus.Synced && it.text == "unsaved fixture draft" }
                probe
            } }
            assertTrue(draft.isCurrent())

            // A legacy generic trigger must be withdrawn on switch; a foreign
            // slot's independent notification must not be globally cancelled.
            postFixtureTrigger(legacyTrigger)
            postFixtureTrigger(otherTrigger)
            waitUntil(timeoutMillis = 8_000) { posted(otherTrigger) }
            // Do not open a second native client until the first raw Closed arrives.
            fake.deferClose = true
            openPicker()
            onNodeWithTag("androidAccountAdd").performClick()
            waitUntil(timeoutMillis = 12_000) { fake.pendingClose != null && exists("androidAccountsSwitching") }
            assertEquals(oldClient,fake.currentClientId)
            assertEquals(1,fake.createCount)
            assertFalse(runtime.isActiveNotificationOwner(first,firstProof,"legacy"))
            assertFalse(draft.isCurrent())
            assertFalse(first.draftIdentityVerified.value)
            assertNull(runBlocking { first.openTextDraft(42L,oldDraftProbe) })
            val before = fake.requests.size
            runBlocking {
                assertEquals(OwnedNotificationResult.NotDispatched,
                    first.replyOwnedNotification(firstProof,42L,"stale fixture",0L,0L) { true })
            }
            assertEquals(before,fake.requests.size)
            fake.deferClose = false
            fake.completeClose()
            val second = awaitGateway(first)
            login(second,"+10000000002",900002L)
            val secondHome = checkNotNull(home.get())
            val slot = secondHome.name
            secondaryId = slot
            assertTrue(slot.matches(Regex("a-[0-9a-f-]{36}")))
            assertEquals(File(root,"tdlib-accounts").canonicalFile,secondHome.parentFile)
            assertEquals(File(secondHome,"tdlib").absolutePath,fake.requestsOf("setTdlibParameters").last().second.getString("database_directory"))
            val secondProof = currentProof(second,slot)
            waitUntil(timeoutMillis = 8_000) { !posted(legacyTrigger) }
            assertTrue(posted(otherTrigger))
            assertFalse(runtime.isActiveNotificationOwner(second,secondProof,"legacy"))
            assertTrue(runtime.preferencesForAccount(slot).state.value.previews)
            assertFalse(runtime.preferences.state.value.previews)
            assertEquals("unchanged primary",marker.readText())
            val secondOutbox = File(secondHome,"kmp-outbox").apply { check(mkdir()) }
            File(secondOutbox,"secondary-only").writeText("second outbox")
            assertFalse(File(secondOutbox,"primary-only").exists())
            assertFalse(File(legacyOutbox,"secondary-only").exists())
            // The one-row native list must terminate auto-pagination. A fake
            // server that kept returning OK here previously kept Compose busy.
            waitUntil(timeoutMillis = 12_000) {
                second.mainLoadState.value.let { it.loadedOnce && !it.hasMore && !it.loading }
            }
            assertEquals(2,fake.requestsOf("loadChats").count {
                it.first == fake.currentClientId &&
                    it.second.optJSONObject("chat_list")?.optString("@type") != "chatListArchive"
            })

            openPicker()
            onNodeWithTag("androidAccountSlot-0").performClick()
            val restoredPrimary = awaitGateway(second)
            login(restoredPrimary,null,900001L)
            currentProof(restoredPrimary,"legacy")
            assertEquals(root,home.get())
            assertFalse(runtime.preferences.state.value.previews)
            assertEquals("unchanged primary",marker.readText())
            // Exactly the two explicit offline logins; switching back has no phone/code request.
            assertEquals(2,fake.requestsOf("setAuthenticationPhoneNumber").size)
            assertEquals(2,fake.requestsOf("checkAuthenticationCode").size)
            // The restored native path must rehydrate the synchronized draft in
            // the actual composer, not just retain a stale test session's text.
            waitUntil(timeoutMillis = 12_000) { exists("chatListRow-42") }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(timeoutMillis = 12_000) {
                onAllNodes(hasTestTag("composerField") and hasText("unsaved fixture draft") and isEnabled(),
                    useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag("composerField").assertTextContains("unsaved fixture draft")

            openPicker()
            onNodeWithTag("androidAccountSlot-1").performClick()
            val restoredSecond = awaitGateway(restoredPrimary)
            login(restoredSecond,null,900002L)
            currentProof(restoredSecond,slot)
            assertEquals(secondHome,home.get())
            // Last finishing host with a rapid recreation: no duplicate receiver.
            val nativeCount = fake.createCount
            fake.deferClose = true
            session.detachActivity(activityLease,finishing = true); hosted = false
            waitUntil(timeoutMillis = 12_000) { fake.pendingClose != null && exists("androidAccountsSwitching") }
            activityLease = session.attachActivity(); hosted = true
            assertEquals(nativeCount,fake.createCount)
            fake.deferClose = false
            fake.completeClose()
            val resumed = awaitGateway(restoredSecond)
            login(resumed,null,900002L)
            currentProof(resumed,slot)
            assertEquals(nativeCount + 1,fake.createCount)

            // Destroy the injected runtime and reopen from committed registry.
            runOnIdle { mounted = false }
            session.detachActivity(activityLease,finishing = true); hosted = false
            runBlocking { withTimeout(15_000) { session.closeIsolated() } }
            val record = File(root,"tdlib-accounts/.registry-v1").readText()
            assertEquals("beygram-kmp-accounts-v1\nactive=$slot\nslots=legacy,$slot\n",record)
            val next = AndroidAccountsNativeFixture(fake.ownersByPath)
            fixtures += next
            session = AndroidAccountSession.isolated(context,root,next)
            activityLease = session.attachActivity(); hosted = true
            runOnIdle { presentedSession = session; mounted = true }
            val rebooted = awaitGateway(resumed)
            login(rebooted,null,900002L)
            currentProof(rebooted,slot)
            assertEquals(secondHome,home.get())
            assertEquals(1,next.createCount)
            assertTrue(next.requestsOf("setAuthenticationPhoneNumber").isEmpty())
            assertEquals("primary outbox",File(legacyOutbox,"primary-only").readText())
            assertEquals("second outbox",File(secondOutbox,"secondary-only").readText())
            assertEquals("unchanged primary",marker.readText())
        } finally {
            runOnIdle { mounted = false }
            if (hosted) session.detachActivity(activityLease,finishing = false)
            runBlocking { runCatching { withTimeout(15_000) { session.closeIsolated() } } }
            fixtures.forEach { it.finish() }
            notificationManager.cancel(legacyTrigger,0)
            notificationManager.cancel(otherTrigger,0)
            runtime.preferences.update(previousPrefs)
            // This is the disposable sandbox package; remove only test-created
            // account runtime authorization/notification artifacts.
            runtime.preferences.authorized = false
            secondaryId?.let { runtime.preferencesForAccount(it).authorized = false }
            root.deleteRecursively()
        }
    }

    @Test fun overlappingRealHostsCannotTakeTheCurrentEditorOrCancelItsOwner(): Unit = with(compose) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val root = File(context.noBackupFilesDir,"android-account-overlap-" + UUID.randomUUID().toString()).apply { check(mkdir()) }.canonicalFile
        val fake = AndroidAccountsNativeFixture()
        val session = AndroidAccountSession.isolated(context,root,fake)
        val firstLease = session.attachActivity()
        var secondLease: AndroidActivityLease? = null
        var showFirst by mutableStateOf(true)
        var showSecond by mutableStateOf(false)
        val firstGateway = AtomicReference<TdGateway>()
        val secondGateway = AtomicReference<TdGateway>()
        val runtime = AndroidNotificationRuntime.get(context)
        var discarded = 0
        val chooser = DocumentChooser { LocalDocument(File(root,"only-review").absolutePath,"overlap-review.txt",discardCopy = { discarded++ }) }
        val appearance = object : AppearanceStore {
            override fun read(): String = "1:Light:LiquidGlass"
            override fun write(record: String) {}
        }
        try {
            setContent {
                if (showFirst) key("first-host") {
                    AndroidAccountWorkspace(session,true) { gateway, _, prefs, persist ->
                        SideEffect { firstGateway.set(gateway) }
                        App(gateway, documentChooser = chooser,appearanceStore = appearance,
                            persistedNotificationPreferences = prefs,onPersistNotificationPreferences = persist)
                    }
                }
                if (showSecond) key("second-host") {
                    AndroidAccountWorkspace(session,true) { gateway, _, prefs, persist ->
                        SideEffect { secondGateway.set(gateway) }
                        App(gateway,appearanceStore = appearance,persistedNotificationPreferences = prefs,onPersistNotificationPreferences = persist)
                    }
                }
            }
            waitUntil(timeoutMillis = 12_000) { firstGateway.get() != null }
            val first = checkNotNull(firstGateway.get())
            runBlocking { withTimeout(12_000) {
                first.login.first { it == LoginStep.AppKeys }
                first.configure(123,"offline-fixture-key")
                first.login.first { it == LoginStep.Phone }
                first.authenticate(LoginStep.Phone,"+10000000001")
                first.login.first { it == LoginStep.Code }
                first.authenticate(LoginStep.Code,"12345")
                first.verifiedDocumentOwner.first { it == 900001L }
            } }
            waitUntil(timeoutMillis = 12_000) {
                first.notificationOwner.value?.let { runtime.isActiveNotificationOwner(first,it,"legacy") } == true &&
                    onAllNodesWithText("Primary fixture").fetchSemanticsNodes().isNotEmpty()
            }
            val proof = checkNotNull(first.notificationOwner.value)
            onNodeWithText("Primary fixture").performClick()
            waitUntil(timeoutMillis = 12_000) {
                onAllNodes(hasTestTag("composerField") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Прикрепить файл").assertIsEnabled().performClick()
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("attachmentRemove-0").fetchSemanticsNodes().isNotEmpty() }

            // Actual overlapping composition (a second Activity-equivalent host
            // of the exact same process session, gateway, epoch and account).
            secondLease = session.attachActivity()
            runOnIdle { showSecond = true }
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("androidAccountsHostWaiting").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1,onAllNodesWithTag("androidAccounts").fetchSemanticsNodes().size)
            assertNull(secondGateway.get())
            assertEquals(1,fake.createCount)
            assertTrue(fake.requestsOf("close").isEmpty())
            assertTrue(runtime.isActiveNotificationOwner(first,proof,"legacy"))
            runOnIdle { assertEquals(0,discarded) }

            // Removing the waiting composition/Activity lease cannot detach the
            // designated first Account binding or discard the first's review.
            runOnIdle { showSecond = false }
            session.detachActivity(checkNotNull(secondLease),finishing = true)
            secondLease = null
            waitForIdle()
            onNodeWithText("overlap-review.txt").assertIsDisplayed()
            onNodeWithTag("androidAccounts").performClick()
            onNodeWithTag("androidAccountAdd").performClick()
            onNodeWithTag("androidAccountsMediaBlocked").assertIsDisplayed()
            runOnIdle { assertEquals(0,discarded) }
            assertTrue(fake.requestsOf("close").isEmpty())
            onNodeWithText("Закрыть").performClick()
            onNodeWithTag("attachmentRemove-0").performClick()
            runOnIdle { assertEquals(1,discarded) }

            // Transfer only after the actual first host is removed, with its
            // media explicitly cleared. Same native controller/owner survives.
            secondLease = session.attachActivity()
            runOnIdle { showSecond = true }
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithTag("androidAccountsHostWaiting").fetchSemanticsNodes().isNotEmpty() }
            runOnIdle { showFirst = false }
            session.detachActivity(firstLease,finishing = false)
            waitUntil(timeoutMillis = 12_000) {
                secondGateway.get() === first &&
                    runtime.isActiveNotificationOwner(first,proof,"legacy") &&
                    onAllNodesWithTag("androidAccounts").fetchSemanticsNodes().size == 1
            }
            // Stale destruction of the first Activity lease is idempotent.
            session.detachActivity(firstLease,finishing = true)
            waitForIdle()
            assertTrue(runtime.isActiveNotificationOwner(first,proof,"legacy"))
            assertEquals(1,fake.createCount)
            assertTrue(fake.requestsOf("close").isEmpty())
            assertEquals(1,fake.requestsOf("setAuthenticationPhoneNumber").size)
        } finally {
            runOnIdle { showFirst = false; showSecond = false }
            session.detachActivity(firstLease,finishing = false)
            secondLease?.let { session.detachActivity(it,finishing = false) }
            runBlocking { runCatching { withTimeout(15_000) { session.closeIsolated() } } }
            fake.finish()
            runtime.preferences.authorized = false
            root.deleteRecursively()
        }
    }

    @Test fun registeredMissingDatabaseAndInterruptedUnregisteredAddAreNeverRecreated() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val root = File(context.noBackupFilesDir,"android-account-registered-" + UUID.randomUUID().toString()).apply { check(mkdir()) }.canonicalFile
        val primary = File(root,"tdlib-kmp").apply { check(mkdir()) }
        val marker = File(primary,"primary-marker").apply { writeText("unchanged") }
        val firstNative = AndroidAccountsNativeFixture()
        val natives = mutableListOf(firstNative)
        try {
            // Complete first initialization; the durable marker distinguishes
            // this installation from a previously unregistered legacy primary.
            val initial = AndroidAccountSession.isolated(context,root,firstNative)
            runBlocking { withTimeout(12_000) { initial.closeIsolated() } }
            val accounts = File(root,"tdlib-accounts")
            val record = File(accounts,".registry-v1")
            val original = record.readText()
            assertEquals("beygram-kmp-accounts-v1\nactive=legacy\nslots=legacy\n",original)
            assertTrue(File(root,".account-registry-established-v1").isFile)
            val orphan = File(accounts,"a-" + UUID.randomUUID().toString()).apply { check(mkdir()) }
            val orphanDb = File(orphan,"tdlib").apply { check(mkdir()) }
            val orphanMarker = File(orphanDb,"interrupted-add").apply { writeText("preserve orphan") }
            // Model a crash after a new DB directory was created but before
            // registry commit. Reopening retains the actual primary, not orphan.
            val restoredNative = AndroidAccountsNativeFixture().also(natives::add)
            val restored = AndroidAccountSession.isolated(context,root,restoredNative)
            assertEquals(1,restoredNative.createCount)
            assertEquals(original,record.readText())
            assertEquals("preserve orphan",orphanMarker.readText())
            runBlocking { withTimeout(12_000) { restored.closeIsolated() } }

            val missing = "a-" + UUID.randomUUID().toString()
            record.writeText("beygram-kmp-accounts-v1\nactive=$missing\nslots=legacy,$missing\n")
            val missingNative = AndroidAccountsNativeFixture().also(natives::add)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,missingNative) }.isFailure)
            assertEquals(0,missingNative.createCount)
            assertFalse(File(accounts,missing).exists())
            val slot = File(accounts,missing).apply { check(mkdir()) }
            val emptyNative = AndroidAccountsNativeFixture().also(natives::add)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,emptyNative) }.isFailure)
            assertEquals(0,emptyNative.createCount)
            assertFalse(File(slot,"tdlib").exists())
            val retained = File(slot,"other-data").apply { writeText("preserve") }
            val incompleteNative = AndroidAccountsNativeFixture().also(natives::add)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,incompleteNative) }.isFailure)
            assertEquals(0,incompleteNative.createCount)
            assertFalse(File(slot,"tdlib").exists())
            assertEquals("preserve",retained.readText())
            // Even complete removal of the metadata record may not initialize
            // a new registry after the established marker was durably written.
            assertTrue(record.delete())
            val lostNative = AndroidAccountsNativeFixture().also(natives::add)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,lostNative) }.isFailure)
            assertEquals(0,lostNative.createCount)
            assertFalse(record.exists())
            assertEquals("unchanged",marker.readText())
            assertEquals("preserve orphan",orphanMarker.readText())
            // The marker is outside the root: even an entirely missing root
            // cannot be mistaken for a prior single-account installation.
            val savedRoot = File(root,"synthetic-registry-root-preserved")
            assertTrue(accounts.renameTo(savedRoot))
            val lostRootNative = AndroidAccountsNativeFixture().also(natives::add)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,lostRootNative) }.isFailure)
            assertEquals(0,lostRootNative.createCount)
            assertFalse(accounts.exists())
            assertEquals("preserve orphan",File(savedRoot,"${orphan.name}/tdlib/interrupted-add").readText())
        } finally { natives.forEach { it.finish() }; root.deleteRecursively() }
    }

    @Test fun missingRegistryAndAliasedDirectoryFailClosedBeforeNativeCreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val root = File(context.noBackupFilesDir,"android-account-corrupt-" + UUID.randomUUID().toString()).apply { check(mkdir()) }.canonicalFile
        val fake = AndroidAccountsNativeFixture()
        try {
            val legacy = File(root,"tdlib-kmp").apply { check(mkdir()) }
            File(legacy,"primary-marker").writeText("preserve")
            val accounts = File(root,"tdlib-accounts").apply { check(mkdir()) }
            val secondary = File(accounts,"a-" + UUID.randomUUID().toString()).apply { check(mkdir()) }
            val marker = File(secondary,"existing-secondary").apply { writeText("preserve secondary") }
            // Never silently initialize a single slot beside preexisting native data.
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,fake) }.isFailure)
            assertEquals(0,fake.createCount)
            assertEquals("preserve secondary",marker.readText())
            assertEquals("preserve",File(legacy,"primary-marker").readText())
            // A valid record must not cause the native owner to open a symlink.
            val slot = secondary.name
            File(accounts,".registry-v1").writeText("beygram-kmp-accounts-v1\nactive=$slot\nslots=legacy,$slot\n")
            android.system.Os.symlink(legacy.absolutePath,File(secondary,"tdlib").absolutePath)
            assertTrue(runCatching { AndroidAccountSession.isolated(context,root,fake) }.isFailure)
            assertEquals(0,fake.createCount)
            assertEquals("preserve",File(legacy,"primary-marker").readText())
            // Unlink only this synthetic alias before recursive cleanup.
            android.system.Os.remove(File(secondary,"tdlib").absolutePath)
        } finally { fake.finish(); root.deleteRecursively() }
    }

}
