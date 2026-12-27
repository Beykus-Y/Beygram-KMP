package com.beykus.beygram.kmp.android

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.notifications.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationAccountIsolationAndroidTest {
    private class Controller(user: Long,epoch: Long): NotificationsController {
        val owner = MutableStateFlow<NotificationOwner?>(NotificationOwner(user,epoch,1L))
        val verified = MutableStateFlow(true)
        val replies = CopyOnWriteArrayList<Pair<Long,String>>()
        val dismissals = CopyOnWriteArrayList<Pair<Int,Int>>()
        @Volatile var holdReply: CompletableDeferred<Unit>? = null
        val entered = CompletableDeferred<Unit>()
        override val notificationOwner = owner
        override val notificationIdentityVerified = verified
        override fun notificationOwnerCurrent(owner: NotificationOwner) = verified.value && this.owner.value == owner
        override suspend fun replyOwnedNotification(owner: NotificationOwner,chatId: Long,text: String,
            replyToMessageId: Long,topicId: Long,current: () -> Boolean): OwnedNotificationResult {
            holdReply?.let { gate -> entered.complete(Unit); gate.await(); holdReply = null }
            if (!notificationOwnerCurrent(owner) || !current()) return OwnedNotificationResult.NotDispatched
            replies += chatId to text
            return OwnedNotificationResult.Accepted
        }
        override suspend fun dismissOwnedNotification(owner: NotificationOwner,groupId: Int,maxId: Int,
            current: () -> Boolean): OwnedNotificationResult {
            if (!notificationOwnerCurrent(owner) || !current()) return OwnedNotificationResult.NotDispatched
            dismissals += groupId to maxId
            return OwnedNotificationResult.Accepted
        }
    }

    private fun await(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            Thread.sleep(25)
        }
        error("Synthetic notification action did not reach expected state")
    }

    @Test fun inactiveOutboxesAndIntentsStayBoundToExactAccountOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val runtime = AndroidNotificationRuntime.get(context)
        val a = "qa_"+UUID.randomUUID().toString().take(12)
        val b = a+"_child"
        val first = Controller(501L,5L)
        val second = Controller(502L,6L)
        fun storage(account: String) = context.getSharedPreferences("notifications_$account",Context.MODE_PRIVATE)
        fun token(account: String,key: String) = requireNotNull(storage(account).getString(key,null))
        fun queue(account: String,session: String,text: String) {
            val done = CountDownLatch(1)
            runtime.reply(account,42L,19,21,0L,0L,text,session) { done.countDown() }
            assertTrue(done.await(3,TimeUnit.SECONDS))
        }
        fun openIntent(account: String,token: String): Intent {
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            return Intent(AndroidNotificationIntents.OPEN_CHAT,Uri.parse("beygram://${context.packageName}/account/$account/chat/42/19/21/0/session/$digest"))
                .putExtra(AndroidNotificationIntents.ACCOUNT_ID,account)
                .putExtra(AndroidNotificationIntents.CHAT_ID,42L)
                .putExtra(AndroidNotificationIntents.GROUP_ID,19)
                .putExtra(AndroidNotificationIntents.MAX_ID,21)
                .putExtra(AndroidNotificationIntents.TOPIC,0L)
                .putExtra("notification_intent_token",token)
                .putExtra("notification_route_session",digest)
        }
        // Old-format ownerless queue/handled state is left on disk, but never
        // attributed to a freshly verified user or sent on their account.
        val unknown = """[{"id":"unknown","chatId":42,"groupId":19,"maxId":21,"replyToMessageId":0,"topicId":0,"text":"fixture-old","session":"unknown"}]"""
        assertTrue(storage(a).edit().putBoolean("authorized",true).putString("queued_replies",unknown)
            .putInt("handled_19",100).putString("reply_token","old").putString("intent_token","old").commit())
        try {
            val beforeBinding = runtime.ownerBindingRevision.value
            runtime.attachController(first,5,a)
            val aProof = requireNotNull(first.owner.value)
            assertTrue(runtime.ownerBindingRevision.value > beforeBinding)
            assertTrue(runtime.isActiveNotificationOwner(first,aProof,a))
            assertFalse(runtime.isActiveNotificationOwner(first,aProof,b))
            val aReply = token(a,"reply_token")
            val aIntent = token(a,"intent_token")
            assertEquals(unknown,storage(a).getString("queued_replies",null))
            assertEquals(100,storage(a).getInt("handled_19",0))
            assertEquals(0,runtime.preferencesForAccount(a).handled(19))
            assertTrue(first.replies.isEmpty())
            assertEquals(501L,AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(a,aIntent))?.owner?.userId)
            first.holdReply = CompletableDeferred()
            queue(a,aReply,"fixture-pending")
            await { first.entered.isCompleted }
            val hold = requireNotNull(first.holdReply)
            runtime.attachController(second,6,b)
            val bProof = requireNotNull(second.owner.value)
            assertFalse(runtime.isActiveNotificationOwner(first,aProof,a))
            assertTrue(runtime.isActiveNotificationOwner(second,bProof,b))
            assertFalse(runtime.isActiveNotificationOwner(second,bProof,a))
            assertFalse("A different controller with identical numeric proof cannot post",
                runtime.isActiveNotificationOwner(Controller(502L,6L),bProof,b))
            hold.complete(Unit)
            // The old binding's gate rejects before dispatch and its claimed
            // queue entry is restored, not sent to either controller.
            await { storage(a).getString("v2_queued_replies",null)?.contains("fixture-pending") == true }
            val bReply = token(b,"reply_token")
            val bIntent = token(b,"intent_token")
            assertNotEquals(aReply,bReply)
            assertNotEquals(aIntent,bIntent)
            assertNull(AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(a,aIntent)))
            assertNull(AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(b,aIntent)))
            assertNotNull(AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(b,bIntent)))

            queue(a,aReply,"fixture-a")
            runtime.dismiss(a,19,21,aIntent)
            queue(b,aReply,"wrong-token")
            queue(b,bReply,"fixture-b")
            await { second.replies == listOf(42L to "fixture-b") && second.dismissals.isNotEmpty() }
            assertTrue(first.replies.isEmpty())
            assertTrue(first.dismissals.isEmpty())
            assertEquals(21,runtime.preferencesForAccount(a).dismissed(19))
            assertNotNull(storage(a).getString("v2_queued_replies",null))

            runtime.attachController(first,5,a)
            await { first.replies == listOf(42L to "fixture-pending",42L to "fixture-a") && first.dismissals.isNotEmpty() }
            await { storage(a).getString("v2_queued_replies",null) == null }
            assertEquals(listOf(42L to "fixture-b"),second.replies)
            assertEquals(unknown,storage(a).getString("queued_replies",null))

            // A same numeric local account slot switched to another actual
            // GetMe identity invalidates both intent/reply bearer tokens.
            val previousBindingRevision = runtime.ownerBindingRevision.value
            first.owner.value = NotificationOwner(503L,5,2)
            assertFalse(runtime.isActiveNotificationOwner(first,aProof,a))
            runtime.render(NotificationsState(),NotificationPreferences(),NotificationPresentation(),true,
                authEpoch=5,controller=first,accountId=a,expectedOwner=first.owner.value)
            assertTrue(runtime.ownerBindingRevision.value > previousBindingRevision)
            assertTrue(runtime.isActiveNotificationOwner(first,requireNotNull(first.owner.value),a))
            assertNotEquals(aReply,token(a,"reply_token"))
            assertNull(AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(a,aIntent)))
            queue(a,aReply,"stale")
            val fresh = token(a,"reply_token")
            queue(a,fresh,"fixture-new")
            await { first.replies.size == 3 }
            assertEquals(listOf(42L to "fixture-pending",42L to "fixture-a",42L to "fixture-new"),first.replies)

            first.verified.value = false
            assertFalse(runtime.isActiveNotificationOwner(first,requireNotNull(first.owner.value),a))
            queue(a,fresh,"held-must-not-send")
            assertNull(AndroidNotificationIntents.parseChatOpenTarget(context,openIntent(a,token(a,"intent_token"))))
            first.verified.value = true
            queue(a,fresh,"fixture-resumed")
            await { first.replies.size == 4 }
            assertEquals(42L to "fixture-resumed",first.replies.last())
        } finally {
            first.holdReply?.complete(Unit)
            runtime.detachController(first,5,a)
            runtime.detachController(second,6,b)
            runtime.preferencesForAccount(a).authorized = false
            runtime.preferencesForAccount(b).authorized = false
            storage(a).edit().clear().commit()
            storage(b).edit().clear().commit()
        }
    }

    @Test fun exactAccountTagCancellationDoesNotCaptureAnotherPrefix() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val runtime = AndroidNotificationRuntime.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue("Offline sandbox notification permission is required",manager.areNotificationsEnabled())
        val a = "tag_"+UUID.randomUUID().toString().take(12)
        val b = a+"_child"
        val first = Controller(601L,18L)
        val own = "beygram_account_message_${a.length}_${a}_9"
        val foreign = "beygram_account_message_${b.length}_${b}_9"
        val oldOwn = "beygram_message_${a}_9"
        val oldForeign = "beygram_message_${b}_9"
        val tags = listOf(own,foreign,oldOwn,oldForeign)
        runtime.attachController(first,18,a)
        try {
            val notification = Notification.Builder(context,"messages_v1").setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Synthetic QA").setContentText("fixture").build()
            tags.forEach { manager.notify(it,0,notification) }
            await { manager.activeNotifications.count { it.tag in tags } == 4 }
            runtime.cancelAll()
            await { manager.activeNotifications.none { it.tag == own || it.tag == oldOwn } }
            assertTrue(manager.activeNotifications.any { it.tag == foreign })
            assertTrue(manager.activeNotifications.any { it.tag == oldForeign })
        } finally {
            tags.forEach { manager.cancel(it,0) }
            runtime.detachController(first,18,a)
            runtime.preferencesForAccount(a).authorized = false
        }
    }

    @Test fun staleHostCannotDetachRenderOrRebindSameControllerEpochAndSlot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.beykus.beygram.kmp.sandbox",context.packageName)
        val runtime = AndroidNotificationRuntime.get(context)
        val account = "host_" + UUID.randomUUID().toString().take(12)
        val controller = Controller(601L,9L)
        val owner = requireNotNull(controller.owner.value)
        val old = Any()
        val fresh = Any()
        val designated = java.util.concurrent.atomic.AtomicReference(old)
        try {
            runtime.attachController(controller,9L,account,old) { designated.get() === old }
            assertTrue(runtime.isActiveNotificationOwner(controller,owner,account,old))
            designated.set(fresh)
            assertFalse(runtime.isActiveNotificationOwner(controller,owner,account,old))
            runtime.attachController(controller,9L,account,fresh) { designated.get() === fresh }
            val revision = runtime.ownerBindingRevision.value
            assertTrue(runtime.isActiveNotificationOwner(controller,owner,account,fresh))
            val manager = context.getSystemService(NotificationManager::class.java)
            assertTrue(manager.areNotificationsEnabled())
            val groupId = 91_001
            val tag = "beygram_account_message_${account.length}_${account}_$groupId"
            val group = NotificationPayload(groupId=groupId,chatId=42L,title="Host fixture",totalCount=1,
                notices=listOf(NotificationNoticeItem(9,1_700_000_000L,"Fixture","Fresh host",true)),
                alertId=9,metadataReady=true,replyable=true)
            runtime.render(NotificationsState(listOf(group),initialized=true,snapshot=true),NotificationPreferences(),NotificationPresentation(),true,
                authEpoch=9L,controller=controller,accountId=account,expectedOwner=owner,hostToken=fresh)
            await { manager.activeNotifications.any { it.tag == tag } }
            assertFalse(runtime.isActiveNotificationOwner(controller,owner,account,old))
            // A late old render/attach/detach uses the exact same controller,
            // auth epoch and slot, but no longer owns the host lease.
            runtime.render(NotificationsState(),NotificationPreferences(),NotificationPresentation(),false,
                authEpoch = 9L,controller = controller,accountId = account,expectedOwner = owner,hostToken = old)
            runtime.attachController(controller,9L,account,old) { designated.get() === old }
            runtime.detachController(controller,9L,account,old)
            runtime.attachController(controller,9L,account)
            runtime.detachController(controller,9L,account)
            assertEquals(revision,runtime.ownerBindingRevision.value)
            assertTrue(manager.activeNotifications.any { it.tag == tag })
            assertTrue(runtime.isActiveNotificationOwner(controller,owner,account,fresh))
            assertTrue(runtime.preferencesForAccount(account).authorized)
        } finally {
            runtime.detachController(controller,9L,account,fresh)
            runtime.detachController(controller,9L,account,old)
            runtime.preferencesForAccount(account).authorized = false
        }
    }

}
