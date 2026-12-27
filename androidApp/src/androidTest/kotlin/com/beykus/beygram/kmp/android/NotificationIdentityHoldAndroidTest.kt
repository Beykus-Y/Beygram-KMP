package com.beykus.beygram.kmp.android

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beykus.beygram.kmp.notifications.AndroidNotificationRuntime
import com.beykus.beygram.kmp.notifications.NotificationNoticeItem
import com.beykus.beygram.kmp.notifications.NotificationPayload
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationsController
import com.beykus.beygram.kmp.notifications.NotificationsState
import com.beykus.beygram.kmp.notifications.NotificationOwner
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationIdentityHoldAndroidTest {
    @Test fun withdrawsNativeNotificationWithoutResettingSameIdentityAlertHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Never manipulate an installed user's release notification preferences.
        assertEquals("com.beykus.beygram.kmp.sandbox", context.packageName)
        val runtime = AndroidNotificationRuntime.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue("Offline sandbox notification permission is required", manager.areNotificationsEnabled())
        val verified = MutableStateFlow(true)
        val epoch = 90_001L
        val owner = MutableStateFlow<NotificationOwner?>(NotificationOwner(90_010L,epoch,1L))
        val controller = object : NotificationsController {
            override val notificationIdentityVerified = verified
            override val notificationOwner = owner
            override fun notificationOwnerCurrent(candidate: NotificationOwner) = verified.value && owner.value == candidate
        }
        val groupId = 90_002
        val tag = "beygram_message_$groupId"
        val group = NotificationPayload(
            groupId = groupId, chatId = 42, title = "Synthetic QA chat", totalCount = 1,
            notices = listOf(NotificationNoticeItem(9, 1_700_000_000L, "Fixture", "Synthetic message", true)),
            alertId = 9, metadataReady = true, replyable = true,
        )
        val state = NotificationsState(listOf(group), initialized = true, snapshot = true)
        val prefs = runtime.preferences
        fun render(atEpoch: Long = epoch) = runtime.render(
            state, NotificationPreferences(), NotificationPresentation(), authorized = true,
            // Deliberately pass a stale composable value; runtime must consult the live gate.
            identityVerified = true, authEpoch = atEpoch, controller = controller, expectedOwner = owner.value,
        )
        fun awaitPosted(present: Boolean): Notification? {
            repeat(60) {
                val posted = manager.activeNotifications.firstOrNull { it.tag == tag }?.notification
                if ((posted != null) == present) return posted
                Thread.sleep(50)
            }
            error("Expected notification present=$present")
        }
        prefs.authorized = false
        runtime.attachController(controller, epoch)
        try {
            prefs.dismiss(groupId + 1, 2)
            render()
            assertNotNull(awaitPosted(true))
            assertEquals(9, prefs.handled(groupId))
            val storage = context.getSharedPreferences("notifications", android.content.Context.MODE_PRIVATE)
            val intentToken = requireNotNull(storage.getString("intent_token", null))
            val replyToken = requireNotNull(storage.getString("reply_token", null))

            verified.value = false
            render()
            awaitPosted(false)
            assertTrue(prefs.authorized) // Temporary hold isn't a logout.
            assertEquals(9, prefs.handled(groupId))
            assertEquals(2, prefs.dismissed(groupId + 1))
            assertTrue(intentToken == storage.getString("intent_token", null))
            assertTrue(replyToken == storage.getString("reply_token", null))
            runtime.dismiss("legacy", groupId, 9,intentToken)
            assertEquals(0, prefs.dismissed(groupId))

            verified.value = true
            render()
            val restored = requireNotNull(awaitPosted(true))
            assertTrue(restored.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

            // Slot-bound background preference must suppress ordinary delivery,
            // not retire the account or rotate its durable session proof.
            runtime.render(state,NotificationPreferences(background = false),NotificationPresentation(foreground = false),true,
                authEpoch = epoch,controller = controller,expectedOwner = owner.value)
            awaitPosted(false)
            assertTrue(prefs.authorized)
            assertEquals(intentToken,storage.getString("intent_token",null))
            runtime.render(state,NotificationPreferences(background = false),NotificationPresentation(foreground = true),true,
                authEpoch = epoch,controller = controller,expectedOwner = owner.value)
            assertNotNull(awaitPosted(true))

            verified.value = false
            render()
            runtime.attachController(controller, epoch + 1)
            assertFalse(prefs.authorized)
            assertEquals(0, prefs.handled(groupId))
            assertEquals(0, prefs.dismissed(groupId + 1))
            assertTrue(intentToken != storage.getString("intent_token", null))
            assertTrue(replyToken != storage.getString("reply_token", null))
            verified.value = true
            render(atEpoch = epoch) // An old Compose render from a changed identity must not post.
            awaitPosted(false)
            assertFalse(prefs.authorized)
        } finally {
            runtime.cancelAll()
            prefs.authorized = false
            runtime.detachController(controller)
        }
    }
}
