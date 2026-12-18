package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.*
import io.xbot.tdlib.TdLib
import io.xbot.tdlib.TdLibUnavailableException
import io.xbot.tdlib.TdLogMessageHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

private class NotificationsTdFixture : TdLib {
    val requests = CopyOnWriteArrayList<JsonObject>()
    private val events = Channel<String>(Channel.UNLIMITED)
    val deferred = Channel<String>(Channel.UNLIMITED)
    @Volatile var account = 99L
    @Volatile var holdUser: Long? = null
    @Volatile var holdChat: Long? = null
    @Volatile var rejectIdentity = false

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
        sender: Long = 7L,
        ephemeral: Boolean = false,
        secret: Boolean = false,
    ) {
        events.trySend(
            buildJsonObject {
                put("@client_id", 1)
                put("@type", "updateNotificationGroup")
                put("notification_group_id", groupId)
                put("type", buildJsonObject { put("@type", if (secret) "notificationGroupTypeSecretChat" else "notificationGroupTypeMessages") })
                put("chat_id", chatId)
                put("notification_settings_chat_id", chatId)
                put("notification_sound_id", 1L)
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
                                                put("id", noticeId.toLong() + 801L)
                                                put("chat_id", chatId)
                                                put("can_be_saved", true)
                                                if (ephemeral) put("ephemeral_message_id", 5)
                                                put("sender_id", buildJsonObject { put("@type", "messageSenderUser"); put("user_id", sender) })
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

    fun emitProtection(chatId: Long) {
        events.trySend("""{"@type":"updateChatHasProtectedContent","@client_id":1,"chat_id":$chatId,"has_protected_content":true}""")
    }

    fun resume(result: String) {
        events.trySend(result)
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
                            put("mute_for", 0)
                        }
                    )
                    for ((k, t) in listOf(
                        "available_reactions" to "chatAvailableReactionsAll",
                        "video_chat" to "videoChat",
                    )) put(k, buildJsonObject { put("@type", t) })
                }
                "getUser", "getMe" -> {
                    if (kind == "getMe" && rejectIdentity) {
                        put("@type", "error"); put("code", 403); put("message", "Fixture identity unavailable")
                    } else {
                        val id = if (kind == "getMe") account else json.getValue("user_id").jsonPrimitive.content.toLong()
                        put("@type", "user")
                        put("id", id)
                        put("first_name", when (id) { 7L -> "Bob"; 8L -> "Alice"; else -> "Fixture" })
                        put("last_name", when (id) { 7L -> "Builder"; 8L -> "Designer"; else -> "Account" })
                        put("status", buildJsonObject { put("@type", "userStatusEmpty") })
                        put("type", buildJsonObject { put("@type", "userTypeRegular") })
                    }
                }
                else -> put("@type", "ok")
            }
        }
        val requestedUser = json["user_id"]?.jsonPrimitive?.content?.toLongOrNull()
        val requestedChat = json["chat_id"]?.jsonPrimitive?.content?.toLongOrNull()
        if (kind == "getUser" && requestedUser != null && requestedUser == holdUser) {
            holdUser = null
            deferred.trySend(answer.toString())
        } else if (kind == "getChat" && requestedChat != null && requestedChat == holdChat) {
            holdChat = null
            deferred.trySend(answer.toString())
        } else events.trySend(answer.toString())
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
    fun senderLookupCompletionOrderCannotRenameAnotherNotice(): Unit = runBlocking {
        withFixture { f, gateway ->
            f.holdUser = 7
            f.emitNotificationGroup(1, 42, 100, "Bob text")
            val old = f.deferred.receive()
            f.emitNotificationGroup(1, 42, 101, "Alice text", sender = 8)
            val state = gateway.notificationsState.first { st ->
                st.groups.singleOrNull()?.notices?.lastOrNull()?.sender == "Alice Designer"
            }
            assertEquals(listOf("", "Alice Designer"), state.groups.single().notices.map { it.sender })
            f.resume(old)
            val messages = gateway.notificationsState.first { st ->
                st.groups.singleOrNull()?.notices?.firstOrNull()?.sender == "Bob Builder"
            }.groups.single().notices
            assertEquals(listOf("Bob Builder", "Alice Designer"), messages.map { it.sender })
            assertEquals(listOf("Bob text", "Alice text"), messages.map { it.text })
            assertTrue(messages.all { it.senderUserId == null })
            f.emitChatMute(42L, 3_600)
            assertTrue(gateway.notificationsState.first { it.groups.singleOrNull()?.isMuted == true }.groups.single().isMuted)
            assertTrue(gateway.replyFromNotification(42, "Draft", 901).isFailure)
            assertTrue(gateway.dismissNotificationGroup(1, 101).isFailure)
            assertTrue(f.requests.none { it["@type"]?.jsonPrimitive?.content in setOf("sendMessage", "removeNotificationGroup") })
        }
    }

    @Test
    fun metadataNotReadyProtectedAndEphemeralNoticesStayNeutral(): Unit = runBlocking {
        withFixture { f, gateway ->
            f.holdChat = 42
            f.emitNotificationGroup(1, 42, 100, "Private fixture")
            val staleMetadata = f.deferred.receive()
            val unknown = gateway.notificationsState.first { it.groups.size == 1 }.groups.single()
            assertFalse(unknown.metadataReady)
            assertEquals("BeyGram", unknown.title)
            assertEquals("New message", unknown.notices.single().text)
            assertEquals("", unknown.notices.single().sender)
            f.emitProtection(42)
            gateway.notificationsState.first { it.groups.single().hasProtectedContent }
            f.resume(staleMetadata)
            f.emitNotificationGroup(2, 43, 101, "Safe fixture")
            gateway.notificationsState.first { it.groups.any { g -> g.groupId == 2 && g.metadataReady } }
            f.emitNotificationGroup(2, 43, 102, "Disappearing fixture", ephemeral = true)
            f.emitNotificationGroup(3, 44, 103, "Secret fixture", secret = true)
            val groups = gateway.notificationsState.first { it.groups.size == 3 }.groups
            assertFalse(groups[0].metadataReady)
            assertEquals("New message", groups[0].notices.single().text)
            assertEquals("BeyGram", groups[1].title)
            assertEquals("New message", groups[1].notices.last().text)
            assertEquals("", groups[1].notices.last().sender)
            assertFalse(groups[1].notices.last().previewAllowed)
            assertTrue(groups[2].isSecret)
            assertEquals("New message", groups[2].notices.single().text)
        }
    }

    @Test
    fun oldLookupAndRoutesCannotCrossAuthResetEvenWithReusedIds(): Unit = runBlocking {
        withFixture { f, gateway ->
            val initial = assertNotNull(gateway.notificationsState.value.session)
            f.holdChat = 42
            f.emitNotificationGroup(1, 42, 100, "Old session")
            val oldChat = f.deferred.receive()
            f.emitAuth("authorizationStateLoggingOut")
            gateway.notificationsState.first { it.session == null }
            f.account = 199
            f.emitAuth("authorizationStateReady")
            val next = gateway.notificationsState.first { it.session?.userId == 199L }
            assertNotEquals(initial, next.session)
            f.emitNotificationGroup(1, 42, 100, "New session", sender = 8)
            val ready = gateway.notificationsState.first { it.groups.singleOrNull()?.metadataReady == true }
            val session = assertNotNull(ready.session)
            assertNull(ready.openTarget(initial, 1, 100, 42, 0))
            assertNull(ready.openTarget(session, 1, 100, 41, 0))
            assertNull(ready.openTarget(session, 1, 99, 42, 0))
            assertNull(ready.openTarget(session, 1, 100, 42, Int.MAX_VALUE.toLong() + 1))
            assertEquals(42L, assertNotNull(ready.openTarget(session, 1, 100, 42, 0)).chatId)
            f.resume(oldChat)
            f.emitUnreadCount(4)
            val afterward = gateway.notificationsState.first { it.totalUnreadChats == 4 }
            assertEquals(session, afterward.session)
            assertEquals("New session", afterward.groups.single().notices.single().text)
        }
    }

    @Test
    fun notificationsAreOptInAndDesktopUsesAPlainBoundedArgumentList() {
        val defaults = NotificationPreferences()
        assertFalse(defaults.enabled)
        assertFalse(defaults.background)
        assertFalse(defaults.previews)
        val command = notificationCommand("BeyGram", "Room & title", "A <b> tag")
        assertEquals(listOf("notify-send", "-a", "BeyGram", "--", "Room &amp; title", "A &lt;b&gt; tag"), command)
        assertTrue(notificationCommand("BeyGram", "x".repeat(200), "y".repeat(1500)).last().length <= 1024)
    }

    private suspend fun withFixture(block: suspend (NotificationsTdFixture, TdGateway) -> Unit) {
        val root = Files.createTempDirectory("td-notification-fixture")
        val fixture = NotificationsTdFixture()
        val gateway = TdGateway(root.toString(), fixture)
        try {
            withContext(Dispatchers.Default) {
                withTimeout(12_000) {
                    gateway.start()
                    gateway.login.first { it == LoginStep.Ready }
                    gateway.notificationsState.first { it.session?.userId == 99L }
                    block(fixture, gateway)
                }
            }
        } finally {
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }
}
