package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.DesktopSystemTrayController
import com.beykus.beygram.kmp.notifications.NotificationNoticeItem
import com.beykus.beygram.kmp.notifications.NotificationPayload
import com.beykus.beygram.kmp.notifications.NotificationsState
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationPreviewPolicy
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

private class NotificationsTdFixture : TdLib {
    val requests = mutableListOf<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    var chatMuted = false
    val userAnswers = mutableMapOf(
        7L to ("Bob" to "Builder"),
        9L to ("Alice" to "Adams"),
        10L to ("Secret" to "Person"),
    )
    val holdUsers = mutableSetOf<Long>()
    private val heldUserLock = Any()
    private val heldUserAnswers = MutableStateFlow<Map<Long, String>>(emptyMap())

    suspend fun awaitHeldUser(userId: Long) {
        withTimeout(5_000) { heldUserAnswers.first { userId in it } }
    }

    suspend fun releaseUser(userId: Long) {
        // Observing another sender is not proof this exact request arrived.
        awaitHeldUser(userId)
        val answer = synchronized(heldUserLock) {
            val pending = heldUserAnswers.value
            val held = checkNotNull(pending[userId]) { "Held user response was already released" }
            check(holdUsers.remove(userId))
            heldUserAnswers.value = pending - userId
            held
        }
        check(events.trySend(answer).isSuccess) { "Held user response was not delivered" }
    }

    fun emitAuth(type: String) {
        events.trySend(
            """{"@type":"updateAuthorizationState","@client_id":1,"authorization_state":{"@type":"$type"}}"""
        )
    }

    fun emitUnreadCount(count: Int) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateUnreadChatCount")
                put("chat_list", buildJsonObject { put("@type", "chatListMain") })
                put("total_count", 10)
                put("unread_count", count)
                put("unread_unmuted_count", count)
                put("marked_as_unread_count", 0)
                put("marked_as_unread_unmuted_count", 0)
            }.toString()
        )
    }

    fun emitNotificationGroup(
        groupId: Int,
        chatId: Long,
        noticeId: Int,
        text: String,
        soundId: Long = 1L,
        senderUserId: Long = 7L,
        groupType: String = "notificationGroupTypeMessages",
    ) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateNotificationGroup")
                put("notification_group_id", groupId)
                put("type", buildJsonObject { put("@type", groupType) })
                put("chat_id", chatId)
                put("notification_settings_chat_id", chatId)
                put("notification_sound_id", soundId)
                put("total_count", 1)
                put(
                    "added_notifications",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("@type", "notification")
                                put("id", noticeId)
                                put("date", 1_700_000_000)
                                put("is_silent", false)
                                put(
                                    "type",
                                    buildJsonObject {
                                        put("@type", "notificationTypeNewMessage")
                                        put("show_preview", true)
                                        put(
                                            "message",
                                            buildJsonObject {
                                                put("@type", "message")
                                                put("id", 900L + noticeId)
                                                put("chat_id", chatId)
                                                put("can_be_saved", true)
                                                put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", senderUserId) })
                                                put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 8L) })
                                                put(
                                                    "content",
                                                    buildJsonObject {
                                                        put("@type", "messageText")
                                                        put("text", buildJsonObject { put("@type", "formattedText"); put("text", text) })
                                                    }
                                                )
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                )
                put("removed_notification_ids", buildJsonArray {})
            }.toString()
        )
    }

    fun emitChatMute(chatId: Long, muteFor: Int) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateChatNotificationSettings")
                put("chat_id", chatId)
                put(
                    "notification_settings",
                    buildJsonObject {
                        put("@type", "chatNotificationSettings")
                        put("use_default_mute_for", false)
                        put("mute_for", muteFor)
                    }
                )
            }.toString()
        )
    }

    override fun createClientId() = 1

    override fun send(clientId: Int, request: String) {
        val json = Json.parseToJsonElement(request).jsonObject
        requests += json
        val kind = json.getValue("@type").jsonPrimitive.content
        val requestedUserId = if (kind == "getUser") json.getValue("user_id").jsonPrimitive.content.toLong() else null
        val answer = buildJsonObject {
            put("@client_id", clientId)
            json["@extra"]?.let { put("@extra", it) }
            when (kind) {
                "getOption" -> {
                    put("@type", "optionValueString")
                    put("value", "1.8.71")
                }
                "getScopeNotificationSettings" -> {
                    put("@type", "scopeNotificationSettings")
                    put("mute_for", 0)
                    put("show_preview", true)
                }
                "getChat" -> {
                    val id = json.getValue("chat_id").jsonPrimitive.content.toLong()
                    put("@type", "chat")
                    put("id", id)
                    put("title", if (id == 44L) "Secret Chat" else "Design Chat")
                    put("has_protected_content", false)
                    put("type", buildJsonObject { put("@type", "chatTypePrivate"); put("user_id", 7L) })
                    put(
                        "permissions",
                        buildJsonObject {
                            put("@type", "chatPermissions")
                            put("can_send_basic_messages", true)
                        }
                    )
                    put(
                        "notification_settings",
                        buildJsonObject {
                            put("@type", "chatNotificationSettings")
                            put("use_default_mute_for", false)
                            put("mute_for", if (chatMuted) 3600 else 0)
                        }
                    )
                    for ((k, t) in listOf(
                        "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat",
                    )) put(k, buildJsonObject { put("@type", t) })
                }
                "getUser" -> {
                    val uid = requestedUserId ?: 0L
                    val (first, last) = userAnswers[uid] ?: ("User$uid" to "")
                    put("@type", "user")
                    put("id", uid)
                    put("first_name", first)
                    put("last_name", last)
                    put("status", buildJsonObject { put("@type", "userStatusEmpty") })
                    put("type", buildJsonObject { put("@type", "userTypeRegular") })
                }
                "sendMessage" -> {
                    put("@type", "message")
                    put("id", 999L)
                    put("chat_id", json.getValue("chat_id"))
                    put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 1L) })
                    put("receiver_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 7L) })
                    put(
                        "content",
                        buildJsonObject {
                            put("@type", "messageText")
                            put("text", buildJsonObject { put("@type", "formattedText"); put("text", "Got it") })
                        }
                    )
                }
                else -> put("@type", "ok")
            }
        }.toString()
        if (requestedUserId != null && synchronized(heldUserLock) {
                if (requestedUserId in holdUsers) {
                    val pending = heldUserAnswers.value
                    check(requestedUserId !in pending) { "Duplicate held GetUser request" }
                    heldUserAnswers.value = pending + (requestedUserId to answer)
                    true
                } else false
            }) return
        events.trySend(answer)
        if (kind == "getOption") emitAuth("authorizationStateReady")
        if (kind == "close") {
            emitAuth("authorizationStateClosed")
            events.close()
        }
    }

    override suspend fun receive(timeout: Duration): String =
        events.receiveCatching().getOrNull() ?: throw TdLibUnavailableException("Fixture closed")

    override suspend fun execute(request: String) = """{"@type":"ok"}"""
    override fun setLogMessageHandler(maxVerbosityLevel: Int, handler: TdLogMessageHandler?) {}
}

class NotificationsAndTrayTdDesktopTest {

    @Test
    fun notificationPreviewPolicyHidesSecretAndProtectedContent() {
        assertTrue(NotificationPreviewPolicy.hideTitle(isSecret = true, metadataReady = true))
        assertTrue(NotificationPreviewPolicy.hideTitle(isSecret = false, metadataReady = false))
        assertFalse(NotificationPreviewPolicy.hideTitle(isSecret = false, metadataReady = true))
        assertTrue(
            NotificationPreviewPolicy.hideText(
                previews = true,
                previewAllowed = true,
                isSecret = false,
                metadataReady = true,
                hasProtectedContent = true,
            )
        )
    }

    @Test
    fun desktopTrayRendersUnreadBadgeSafely() {
        val noBadge = DesktopSystemTrayController.renderTrayBadgeImage(0)
        val withBadge = DesktopSystemTrayController.renderTrayBadgeImage(7)
        assertNotEquals(noBadge.getRGB(26, 4), withBadge.getRGB(26, 4))
        val controller = DesktopSystemTrayController()
        controller.updateUnreadCount(5)
        controller.dispose()
    }

    @Test
    fun identityHoldClearsDesktopBadgeWithoutConsumingOrRealertingNoticeIds() {
        val posts = mutableListOf<Pair<String, String>>()
        val tray = DesktopSystemTrayController(notificationSink = { title, body ->
            posts += title to body
            true
        })
        fun state(id: Int) = NotificationsState(
            groups = listOf(NotificationPayload(
                groupId = 1, chatId = 42, title = "Fixture", totalCount = 1,
                notices = listOf(NotificationNoticeItem(id, 1L, "Fixture", "message-$id", true)),
                alertId = id, metadataReady = true,
            )), totalUnreadChats = 3, initialized = true,
        )
        var verified = true
        fun render(id: Int) = tray.render(
            state(id), NotificationPreferences(), NotificationPresentation(), authorized = true,
            identityVerified = true, identityStillVerified = { verified },
        )
        try {
            render(1)
            assertEquals(3, tray.displayedUnreadChats)
            assertEquals(listOf("Fixture" to "message-1"), posts)
            verified = false
            // A stale captured Ready value must not publish fresh old metadata.
            render(2)
            assertEquals(0, tray.displayedUnreadChats)
            assertEquals(1, posts.size)
            verified = true
            render(1)
            assertEquals(3, tray.displayedUnreadChats)
            assertEquals(1, posts.size) // No replay of the handled notification.
            render(2)
            assertEquals(listOf("Fixture" to "message-1", "Fixture" to "message-2"), posts)

            // Deterministically close the gate after preparing the metadata but
            // before the fake native sink. No actual OS toast is sent by this test.
            var reads = 0
            tray.render(state(3), NotificationPreferences(), NotificationPresentation(),
                authorized = true, identityVerified = true, identityStillVerified = { ++reads < 3 })
            assertEquals(0, tray.displayedUnreadChats)
            assertEquals(2, posts.size)
            render(3)
            assertEquals("Fixture" to "message-3", posts.last())
            assertEquals(3, posts.size)
        } finally {
            tray.dispose()
        }
        // The workspace creates a new tray owner on a changed auth epoch;
        // it must not inherit another identity's handled numeric ids.
        val next = DesktopSystemTrayController(notificationSink = { title, body -> posts += title to body; true })
        try {
            next.render(state(1), NotificationPreferences(), NotificationPresentation(), authorized = true)
            assertEquals(4, posts.size)
            assertEquals("Fixture" to "message-1", posts.last())
        } finally {
            next.dispose()
        }
    }

    @Test
    fun notificationSenderNamesAreScopedToMatchingUserAndSkipSecretChats(): Unit = runBlocking {
        val fixture = NotificationsTdFixture().apply {
            holdUsers += listOf(7L, 10L)
        }
        val gateway = TdGateway("fixture-notifications-sender", fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    fixture.emitNotificationGroup(groupId = 1, chatId = 42L, noticeId = 100, text = "From Bob", senderUserId = 7L)
                    fixture.emitNotificationGroup(groupId = 2, chatId = 43L, noticeId = 200, text = "From Alice", senderUserId = 9L)
                    fixture.emitNotificationGroup(
                        groupId = 3,
                        chatId = 44L,
                        noticeId = 300,
                        text = "Secret message",
                        senderUserId = 10L,
                        groupType = "notificationGroupTypeSecretChat",
                    )
                    fixture.emitNotificationGroup(groupId = 4, chatId = 45L, noticeId = 400, text = "Normal message", senderUserId = 10L)

                    // GetUser runs on independent resolver coroutines. Wait for
                    // both exact held native replies, not the unrelated Alice
                    // publication, before releasing either of them.
                    fixture.awaitHeldUser(7L)
                    fixture.awaitHeldUser(10L)
                    val aliceResolved = gateway.notificationsState.first { state ->
                        state.groups.map { it.groupId }.containsAll(listOf(1, 2, 3, 4)) &&
                            state.groups.firstOrNull { it.groupId == 2 }?.notices?.firstOrNull()?.sender == "Alice Adams"
                    }
                    val bobNoticeBeforeRelease = aliceResolved.groups.first { it.groupId == 1 }.notices.single()
                    assertEquals("", bobNoticeBeforeRelease.sender, "Another user's name must not leak into Bob's notice")
                    assertEquals(7L, bobNoticeBeforeRelease.senderUserId)
                    assertTrue(aliceResolved.groups.first { it.groupId == 3 }.isSecret)

                    fixture.releaseUser(7L)
                    val bobResolved = gateway.notificationsState.first { state ->
                        state.groups.firstOrNull { it.groupId == 1 }?.notices?.firstOrNull()?.sender == "Bob Builder"
                    }
                    assertEquals("Alice Adams", bobResolved.groups.first { it.groupId == 2 }.notices.single().sender)

                    fixture.releaseUser(10L)
                    val secretSenderResolved = gateway.notificationsState.first { state ->
                        state.groups.firstOrNull { it.groupId == 4 }?.notices?.firstOrNull()?.sender == "Secret Person"
                    }
                    val secretGroup = secretSenderResolved.groups.first { it.groupId == 3 }
                    assertEquals("", secretGroup.notices.single().sender, "Secret chat notice must not receive a sender name")
                    assertEquals(10L, secretGroup.notices.single().senderUserId)
                }
            }
        } finally {
            gateway.shutdown()
        }
    }

    @Test
    fun tdGatewayConsumesNotificationsRespectsMuteDismissesAndReplies(): Unit = runBlocking {
        val fixture = NotificationsTdFixture()
        val gateway = TdGateway("fixture-notifications", fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }

                    fixture.emitUnreadCount(3)
                    val unreadState = gateway.notificationsState.first { it.totalUnreadChats == 3 }
                    assertEquals(3, unreadState.totalUnreadChats)

                    fixture.emitNotificationGroup(groupId = 1, chatId = 42L, noticeId = 100, text = "Ping from Bob")
                    val populated = gateway.notificationsState.first { state ->
                        val g = state.groups.firstOrNull()
                        g != null && g.metadataReady && g.notices.firstOrNull()?.sender == "Bob Builder"
                    }
                    val group = populated.groups.single()
                    assertEquals("Design Chat", group.title)
                    assertEquals("Ping from Bob", group.notices.single().text)
                    assertFalse(group.isMuted)
                    assertTrue(group.replyable)

                    // Muting updates isMuted on the notification group
                    fixture.emitChatMute(42L, 3600)
                    val mutedState = gateway.notificationsState.first { it.groups.firstOrNull()?.isMuted == true }
                    assertTrue(mutedState.groups.single().isMuted)

                    // Reply sends SendMessage
                    gateway.replyFromNotification(42L, "Got it", replyToMessageId = 901L).getOrThrow()
                    val sendReq = fixture.requests.last { it["@type"]?.jsonPrimitive?.content == "sendMessage" }
                    assertEquals(42, sendReq.getValue("chat_id").jsonPrimitive.int)

                    // Dismiss sends RemoveNotificationGroup and removes local notice
                    gateway.dismissNotificationGroup(1, 100).getOrThrow()
                    val dismissedState = gateway.notificationsState.first { it.groups.isEmpty() }
                    assertTrue(dismissedState.groups.isEmpty())
                    val removeReq = fixture.requests.last { it["@type"]?.jsonPrimitive?.content == "removeNotificationGroup" }
                    assertEquals(1, removeReq.getValue("notification_group_id").jsonPrimitive.int)

                    // Tray controller renders cleanly without throwing even in headless test environment
                    val tray = DesktopSystemTrayController()
                    tray.render(mutedState, NotificationPreferences(), NotificationPresentation(foreground = false), authorized = true)
                    tray.dispose()
                }
            }
        } finally {
            gateway.shutdown()
        }
    }
}
