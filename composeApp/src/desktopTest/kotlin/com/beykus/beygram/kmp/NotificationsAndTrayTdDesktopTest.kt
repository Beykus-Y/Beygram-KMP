package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.DesktopSystemTrayController
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationPreviewPolicy
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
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

    fun emitNotificationGroup(groupId: Int, chatId: Long, noticeId: Int, text: String, soundId: Long = 1L) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateNotificationGroup")
                put("notification_group_id", groupId)
                put("type", buildJsonObject { put("@type", "notificationGroupTypeMessages") })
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
                                                put("id", 901L)
                                                put("chat_id", chatId)
                                                put("can_be_saved", true)
                                                put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 7L) })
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
                    put("title", "Design Chat")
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
                    put("@type", "user")
                    put("id", 7L)
                    put("first_name", "Bob")
                    put("last_name", "Builder")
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
        }
        events.trySend(answer.toString())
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
