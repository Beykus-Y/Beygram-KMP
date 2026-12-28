package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

private const val PRIVATE = "notificationSettingsScopePrivateChats"
private const val GROUP = "notificationSettingsScopeGroupChats"
private const val CHANNEL = "notificationSettingsScopeChannelChats"

internal fun muteFixtureSettings(inherited: Boolean, duration: Int) = buildJsonObject {
    put("@type", "chatNotificationSettings")
    put("use_default_mute_for", inherited)
    put("mute_for", duration)
    // Non-default fields exercise exact preservation across the native setter.
    put("sound_id", 721L)
    put("show_preview", true)
    put("mute_stories", true)
    put("story_sound_id", 192L)
    put("show_story_poster", true)
    put("disable_pinned_message_notifications", true)
    put("disable_mention_notifications", true)
}

/**
 * The pinned typed TL serializer emits the concrete nested
 * ChatNotificationSettings fields without an @type discriminator. The native
 * command itself must still carry the exact @type and chat_id. Compare every
 * non-mute payload field, not just a subset of required values.
 */
internal fun assertNativeMutePayload(
    request: JsonObject, chatId: Long, desired: Boolean, prior: JsonObject,
) {
    assertEquals("setChatNotificationSettings", request.getValue("@type").jsonPrimitive.content)
    assertEquals(chatId, request.getValue("chat_id").jsonPrimitive.long)
    val payload = request.getValue("notification_settings").jsonObject
    payload["@type"]?.let { assertEquals("chatNotificationSettings", it.jsonPrimitive.content) }
    assertFalse(payload["use_default_mute_for"]?.jsonPrimitive?.boolean ?: false)
    assertEquals(if (desired) Int.MAX_VALUE else 0, payload["mute_for"]?.jsonPrimitive?.int ?: 0)
    val excluded = setOf("@type", "use_default_mute_for", "mute_for")
    assertEquals(prior.filterKeys { it !in excluded }, payload.filterKeys { it !in excluded })
}

class ChatMuteNativeTest {
    private suspend fun awaitMute(condition: () -> Boolean) = withTimeout(6_000) {
        while (!condition()) delay(10)
    }

    @Test fun effectiveNativeScopesAndExplicitMutationPreserveAllOtherFields() = runTest {
        withContext(Dispatchers.Default) { withTimeout(35_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 43L, 44L, 45L, 99L)
                fixtureMuteChatTypes.value = mapOf(
                    43L to buildJsonObject { put("@type", "chatTypeBasicGroup"); put("basic_group_id", 9L) },
                    44L to buildJsonObject {
                        put("@type", "chatTypeSupergroup"); put("supergroup_id", 10L); put("is_channel", true)
                    },
                )
                setFixtureMuteSettings(42L, muteFixtureSettings(true, 0), emit = false)
                setFixtureMuteSettings(43L, muteFixtureSettings(true, 0), emit = false)
                setFixtureMuteSettings(44L, muteFixtureSettings(true, 0), emit = false)
                setFixtureMuteSettings(45L, muteFixtureSettings(false, 0), emit = false)
                setFixtureMuteScope(PRIVATE, 3600, emit = false)
                setFixtureMuteScope(GROUP, 0, emit = false)
                setFixtureMuteScope(CHANNEL, 3600, emit = false)
                applyMuteOnRequest = true
                contactUsers[42L] = Triple("Ordinary", "Fixture", "")
            }
            val gateway = TdGateway("fixture-chat-mute", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitMute { gateway.chatMuteSnapshot.value.owner != null }
                gateway.loadMoreMainChats(50).getOrThrow()
                awaitMute { gateway.chatMuteSnapshot.value.chats.keys.containsAll(listOf(42L, 43L, 44L, 45L, 99L)) }
                val owner = requireNotNull(gateway.chatMuteSnapshot.value.owner)
                fun muted(id: Long) = requireNotNull(gateway.chatMuteSnapshot.value.chats[id]).muted
                suspend fun toggle(id: Long, profile: Boolean = false) =
                    gateway.changeChatMute(owner, id, gateway.chatMuteSnapshot.value.chats.getValue(id), profile) { true }
                fun writes() = native.requestsOf("setChatNotificationSettings")
                assertTrue(muted(42L))
                assertFalse(muted(43L))
                assertTrue(muted(44L))
                assertFalse(muted(45L))
                assertTrue(writes().isEmpty())

                // Scope changes affect only the inherited setting in that scope.
                native.setFixtureMuteScope(PRIVATE, 0)
                awaitMute { !muted(42L) }
                assertTrue(muted(44L))
                native.setFixtureMuteScope(GROUP, 7200)
                awaitMute { muted(43L) }
                assertFalse(muted(45L))

                val pre = muteFixtureSettings(true, 0)
                toggle(42L).getOrThrow()
                assertTrue(muted(42L))
                assertNativeMutePayload(writes().single(), 42L, desired = true, prior = pre)
                native.setFixtureMuteScope(PRIVATE, 7200)
                // Explicit choice wins the default; unmute is also an explicit 0.
                toggle(42L, profile = true).getOrThrow()
                assertFalse(muted(42L))
                assertEquals(2, writes().size)
                assertNativeMutePayload(writes().last(), 42L, desired = false, prior = pre)

                // Ok without native mutation is not confirmation.
                native.applyMuteOnRequest = false
                assertTrue(toggle(42L).isFailure)
                assertFalse(muted(42L))
                assertEquals(3, writes().size)
                native.rejectMuteRequest = true
                assertTrue(toggle(42L).isFailure)
                assertEquals(4, writes().size)
                native.rejectMuteRequest = false
                native.applyMuteOnRequest = true

                // Original profile excludes Saved/self. List preference remains separate.
                assertTrue(toggle(99L, profile = true).isFailure)
                assertEquals(4, writes().size)

                // A positive exact post-dispatch native setting can confirm even
                // if the one bounded GetChat readback fails. No retry.
                native.emitMuteOnRequest = true
                native.deferNextMuteReadback = true
                val confirmed = async { toggle(42L) }
                native.awaitDeferredGetChat(42L)
                awaitMute { muted(42L) }
                native.answerDeferredGetChat(42L, buildJsonObject {
                    put("@type", "error"); put("code", 500); put("message", "Fixture readback unavailable")
                })
                confirmed.await().getOrThrow()
                assertEquals(5, writes().size)
                assertTrue(gateway.chatMuteSnapshot.value.pending.isEmpty())

                // The verified profile role cannot be resurrected by an
                // older delayed GetUser after a newer denied user update.
                native.deferGlobalSearchUserId = 42L
                val retiredRole = async { toggle(42L, profile = true) }
                awaitMute { native.deferredGlobalSearchUser != null }
                native.emitReactionUserDenied(42L, "Denied")
                awaitMute { gateway.chatMuteSnapshot.value.chats[42L]?.profileAllowed == false }
                native.answerDeferredGlobalSearchUser()
                assertTrue(retiredRole.await().isFailure)
                assertEquals(5, writes().size)
                assertTrue(native.requestsOf("setScopeNotificationSettings").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("openChat").isEmpty())
                assertTrue(native.requestsOf("sendMessage").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun cancelledMissingReadAndFailedScopeCanRecoverOnExplicitCachedListReentry() = runTest {
        withContext(Dispatchers.Default) { withTimeout(35_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 43L)
                setFixtureMuteSettings(42L, muteFixtureSettings(false, 600), emit = false)
                setFixtureMuteSettings(43L, muteFixtureSettings(true, 0), emit = false)
                // No Private scope receipt at startup: the fixture responds Ok,
                // not ScopeNotificationSettings, and unknown must stay unknown.
            }
            val gateway = TdGateway("fixture-mute-reentry", native, GhostModeController())
            fun chatReads(id: Long) = native.requestsOf("getChat").count {
                it.getValue("chat_id").jsonPrimitive.long == id
            }
            fun privateReads() = native.requestsOf("getScopeNotificationSettings").count {
                it.getValue("scope").jsonObject.getValue("@type").jsonPrimitive.content == PRIVATE
            }
            try {
                loginEngineGatewayToReady(gateway)
                awaitMute { gateway.chatMuteSnapshot.value.owner != null }
                gateway.loadMoreMainChats(50).getOrThrow()
                awaitMute { gateway.mainLoadState.value.loadedOnce &&
                    gateway.activeChats.value.map { it.id }.containsAll(listOf(42L, 43L)) &&
                    gateway.chatMuteSnapshot.value.chats[42L]?.muted == true && privateReads() >= 2 }
                val firstOwner = requireNotNull(gateway.chatMuteSnapshot.value.owner)
                // Join any startup scope request or make one bounded failed
                // explicit attempt. It must not turn missing scope into false.
                gateway.refreshMissingChatMutes(firstOwner, listOf(43L)) { true }
                assertNull(gateway.chatMuteSnapshot.value.chats[43L])
                val failedCount = privateReads()
                delay(120)
                assertEquals(failedCount, privateReads(), "No automatic scope retry")

                // Explicit re-entry obtains missing inherited scope. Two
                // overlapping re-entries share a single native call.
                native.setFixtureMuteScope(PRIVATE, 7200, emit = false)
                native.deferMuteScope = PRIVATE
                val scopeFirst = async { gateway.refreshMissingChatMutes(firstOwner, listOf(43L)) { true } }
                awaitMute { native.deferredMuteScope != null }
                val scopeDuplicate = async { gateway.refreshMissingChatMutes(firstOwner, listOf(43L)) { true } }
                delay(100)
                assertEquals(failedCount + 1, privateReads())
                native.answerDeferredMuteScope()
                scopeFirst.await()
                scopeDuplicate.await()
                assertEquals(failedCount + 1, privateReads())
                assertEquals(true, gateway.chatMuteSnapshot.value.chats[43L]?.muted)

                // Same-account Ready hold clears only mute authority; Main
                // was already loaded and its actual row remains cached.
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitMute { native.deferredGetMe != null && gateway.chatMuteSnapshot.value.owner == null }
                native.answerDeferredGetMe()
                awaitMute { gateway.chatMuteSnapshot.value.owner != null }
                val owner = requireNotNull(gateway.chatMuteSnapshot.value.owner)
                assertNotEquals(firstOwner, owner)
                assertTrue(gateway.mainLoadState.value.loadedOnce)
                assertTrue(gateway.activeChats.value.any { it.id == 42L })
                assertNull(gateway.chatMuteSnapshot.value.chats[42L])

                val before = chatReads(42L)
                native.deferredGetChatIds += 42L
                val oldMount = async { gateway.refreshMissingChatMutes(owner, listOf(42L)) { true } }
                native.awaitDeferredGetChat(42L)
                oldMount.cancelAndJoin()
                // Complete the abandoned native transport late. The canceled
                // caller can neither install its receipt nor consume forever.
                native.answerDeferredGetChat(42L)
                assertEquals(before + 1, chatReads(42L))
                assertNull(gateway.chatMuteSnapshot.value.chats[42L])

                native.deferredGetChatIds += 42L
                val reentry = async { gateway.refreshMissingChatMutes(owner, listOf(42L)) { true } }
                native.awaitDeferredGetChat(42L)
                val concurrent = async { gateway.refreshMissingChatMutes(owner, listOf(42L)) { true } }
                delay(100)
                assertEquals(before + 2, chatReads(42L), "Concurrent missing read deduplicated")
                native.answerDeferredGetChat(42L)
                reentry.await()
                concurrent.await()
                assertEquals(before + 2, chatReads(42L))
                assertEquals(true, gateway.chatMuteSnapshot.value.chats[42L]?.muted)
                assertTrue(native.requestsOf("setChatNotificationSettings").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun staleRouteOwnerAndNewerChatOrScopeReceiptRejectTheOnlyWrite() = runTest {
        withContext(Dispatchers.Default) { withTimeout(35_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 43L)
                setFixtureMuteSettings(42L, muteFixtureSettings(true, 0), emit = false)
                setFixtureMuteSettings(43L, muteFixtureSettings(false, 0), emit = false)
                setFixtureMuteScope(PRIVATE, 0, emit = false)
                applyMuteOnRequest = true
            }
            val gateway = TdGateway("fixture-stale-chat-mute", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitMute { gateway.chatMuteSnapshot.value.owner != null }
                gateway.loadMoreMainChats(50).getOrThrow()
                awaitMute { gateway.chatMuteSnapshot.value.chats.keys.containsAll(listOf(42L, 43L)) }
                val owner = requireNotNull(gateway.chatMuteSnapshot.value.owner)
                fun view(id: Long) = gateway.chatMuteSnapshot.value.chats.getValue(id)
                fun writes() = native.requestsOf("setChatNotificationSettings")
                val route = kotlinx.coroutines.flow.MutableStateFlow(true)

                native.deferredGetChatIds += 43L
                val staleRoute = async { gateway.changeChatMute(owner, 43L, view(43L), false) { route.value } }
                native.awaitDeferredGetChat(43L)
                assertTrue(43L in gateway.chatMuteSnapshot.value.pending)
                route.value = false
                native.answerDeferredGetChat(43L)
                assertTrue(staleRoute.await().isFailure)
                assertTrue(writes().isEmpty())
                route.value = true

                // A newer explicit native mute defeats an older captured full response.
                val old = native.chatJson(43L)
                native.deferredGetChatIds += 43L
                val stale = async { gateway.changeChatMute(owner, 43L, view(43L), false) { true } }
                native.awaitDeferredGetChat(43L)
                native.setFixtureMuteSettings(43L, muteFixtureSettings(false, 3600))
                awaitMute { view(43L).muted }
                native.answerDeferredGetChat(43L, old)
                assertTrue(stale.await().isFailure)
                assertTrue(writes().isEmpty())
                assertTrue(view(43L).muted)

                // Likewise a delayed inherited-scope response cannot defeat a
                // newer scope observation. The menu's old baseline is revoked.
                awaitMute { native.requestsOf("getScopeNotificationSettings").count {
                    it.getValue("scope").jsonObject.getValue("@type").jsonPrimitive.content == PRIVATE
                } >= 2 }
                native.deferMuteScope = PRIVATE
                val staleScope = async { gateway.changeChatMute(owner, 42L, view(42L), false) { true } }
                awaitMute { native.deferredMuteScope != null }
                native.setFixtureMuteScope(PRIVATE, 3600)
                awaitMute { view(42L).muted }
                native.answerDeferredMuteScope()
                assertTrue(staleScope.await().isFailure)
                assertTrue(writes().isEmpty())

                // A Ready hold immediately removes both the old marker and
                // all mutation authority; delayed old GetChat cannot retarget.
                native.deferredGetChatIds += 43L
                val held = async { gateway.changeChatMute(owner, 43L, view(43L), false) { true } }
                native.awaitDeferredGetChat(43L)
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitMute { native.deferredGetMe != null && gateway.chatMuteSnapshot.value.owner == null }
                assertTrue(gateway.chatMuteSnapshot.value.chats.isEmpty())
                native.answerDeferredGetChat(43L)
                assertTrue(held.await().isFailure)
                native.answerDeferredGetMe()
                awaitMute { gateway.chatMuteSnapshot.value.owner != null }
                assertTrue(gateway.changeChatMute(owner, 43L,
                    com.beykus.beygram.kmp.notifications.ChatMuteView(true, 1, true), false) { true }.isFailure)
                assertTrue(writes().isEmpty())
                assertTrue(gateway.chatMuteSnapshot.value.pending.isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
