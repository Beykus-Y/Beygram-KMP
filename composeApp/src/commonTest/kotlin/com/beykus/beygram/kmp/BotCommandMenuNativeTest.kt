package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun botCommandFullInfo(vararg commands: Triple<String, String, Boolean>): JsonObject = buildJsonObject {
    put("@type", "userFullInfo")
    put("gift_settings", buildJsonObject {
        put("@type", "giftSettings")
        put("accepted_gift_types", buildJsonObject { put("@type", "acceptedGiftTypes") })
    })
    put("bot_info", buildJsonObject {
        put("@type", "botInfo")
        put("commands", buildJsonArray {
            commands.forEach { (name, description, ephemeral) ->
                add(buildJsonObject {
                    put("@type", "botCommand"); put("command", name)
                    put("description", description); put("is_ephemeral", ephemeral)
                })
            }
        })
    })
}

class BotCommandMenuNativeTest {
    private suspend fun awaitState(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test fun exactPrivateBotMetadataNeverSendsOrReadsAndFiltersEphemeralAndMalformed() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 43L, 44L, 45L, 46L)
                botUsers.value = setOf(42L, 44L, 45L, 46L)
                contactUsers[43L] = Triple("Ordinary", "", "")
                chatSecret += 44L
                chatProtected += 45L
                chatAutoDelete[46L] = 60
                botFullInfo.value = mapOf(42L to botCommandFullInfo(
                    Triple("help", "  Help  ", false), Triple("/start", "Start", false),
                    Triple("temp", "Ephemeral", true), Triple("again", "", true),
                    Triple("again", "Conflicting duplicate", false), Triple("help", "Duplicate", false),
                    Triple("bad command", "", false), Triple("long", "a".repeat(257), false)))
            }
            val gateway = TdGateway("fixture-bot-commands", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitState { gateway.draftIdentityVerified.value }
                val probe = gateway.draftOwnerRevision.value
                val menu = assertNotNull(gateway.openBotCommandMenu(42L, probe) { true })
                assertEquals(42L, menu.botUserId)
                assertEquals(listOf("help", "start", "long"), menu.commands.map { it.command })
                assertEquals(listOf("Help", "Start", ""), menu.commands.map { it.description })
                assertTrue(menu.isCurrent())
                val fullRequests = native.requestsOf("getUserFullInfo")
                assertEquals(listOf(42L), fullRequests.map { it.getValue("user_id").jsonPrimitive.long })
                menu.close()
                assertFalse(menu.isCurrent())
                for (id in listOf(43L, 44L, 45L, 46L)) assertNull(gateway.openBotCommandMenu(id, probe) { true })
                assertEquals(fullRequests, native.requestsOf("getUserFullInfo"))
                assertNull(gateway.openBotCommandMenu(42L, probe) { false })
                assertNull(gateway.openBotCommandMenu(42L, probe - 1) { true })
                assertEquals(fullRequests, native.requestsOf("getUserFullInfo"))
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("downloadFile").isEmpty())
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun explicitEphemeralEvidenceWinsAcrossBothExactCommandSources() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                botUsers.value = setOf(42L)
                botFullInfo.value = mapOf(42L to botCommandFullInfo(Triple("old", "Old", false)))
            }
            val gateway = TdGateway("fixture-bot-ephemeral-denials", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitState { gateway.draftIdentityVerified.value }
                val probe = gateway.draftOwnerRevision.value
                val first = assertNotNull(gateway.openBotCommandMenu(42L, probe) { true })
                assertEquals(listOf("old"), first.commands.map { it.command })

                // A native update introduces ordinary /fresh; the exact
                // successor RPC contradicts it with an ephemeral duplicate.
                native.emitBotFullInfo(42L, botCommandFullInfo(
                    Triple("fresh", "Ordinary update", false), Triple("safe", "Unrelated safe", false)))
                awaitState { first.refreshRequested.value }
                assertFalse(first.isCurrent(), "Refresh intent immediately revokes the old action")
                native.botFullInfo.value = mapOf(42L to botCommandFullInfo(
                    Triple("/FRESH", "Ephemeral RPC", true), Triple("fresh", "Conflicting RPC duplicate", false)))
                val second = assertNotNull(gateway.openBotCommandMenu(42L, probe, refreshing = first) { true })
                assertEquals(listOf("safe"), second.commands.map { it.command })

                // Reverse: the native update explicitly makes /safe
                // ephemeral, while a later stale positive RPC still offers it.
                native.emitBotFullInfo(42L, botCommandFullInfo(
                    Triple("/SAFE", "Ephemeral update", true), Triple("safe", "Conflicting update duplicate", false),
                    Triple("other", "Other ordinary", false)))
                awaitState { second.refreshRequested.value }
                assertFalse(second.isCurrent())
                native.botFullInfo.value = mapOf(42L to botCommandFullInfo(
                    Triple("safe", "Ordinary RPC", false), Triple("other", "Other ordinary", false)))
                val third = assertNotNull(gateway.openBotCommandMenu(42L, probe, refreshing = second) { true })
                assertEquals(listOf("other"), third.commands.map { it.command })
                third.close()
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("downloadFile").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun delayedMetadataCannotResurrectOldCommandsOrRetiredRouteOwner() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val old = botCommandFullInfo(Triple("old", "Old", false))
            val fresh = botCommandFullInfo(Triple("fresh", "Fresh", false))
            val native = EngineTdFixture().apply {
                chatIds += 42L
                botUsers.value = setOf(42L)
                botFullInfo.value = mapOf(42L to old)
            }
            val gateway = TdGateway("fixture-bot-command-scope", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitState { gateway.draftIdentityVerified.value }
                val probe = gateway.draftOwnerRevision.value
                val menu = assertNotNull(gateway.openBotCommandMenu(42L, probe) { true })
                assertEquals(listOf("old"), menu.commands.map { it.command })
                native.emitBotFullInfo(42L, fresh)
                awaitState { !menu.isCurrent() && menu.retired.value && menu.refreshRequested.value }
                // The fixture's GetUserFullInfo intentionally still returns
                // the previous list. A fresh exact read may not revive it.
                val renewed = assertNotNull(gateway.openBotCommandMenu(42L, probe, refreshing = menu) { true })
                assertEquals(listOf("fresh"), renewed.commands.map { it.command })
                assertFalse(menu.isCurrent())
                native.emitBotFullInfo(42L, botCommandFullInfo())
                awaitState { renewed.retired.value && renewed.refreshRequested.value }
                val empty = assertNotNull(gateway.openBotCommandMenu(42L, probe, refreshing = renewed) { true })
                assertTrue(empty.commands.isEmpty())
                native.emitBotFullInfo(42L, fresh)
                awaitState { empty.retired.value && empty.refreshRequested.value }
                val populated = assertNotNull(gateway.openBotCommandMenu(42L, probe, refreshing = empty) { true })
                assertEquals(listOf("fresh"), populated.commands.map { it.command })
                populated.close()
                val calls = native.requestsOf("getUserFullInfo").size
                native.failNextBotFullInfoCode = 503
                val retry = assertNotNull(gateway.openBotCommandMenu(42L, probe) { true })
                assertEquals(calls + 2, native.requestsOf("getUserFullInfo").size)
                retry.close()
                native.failNextBotFullInfoCode = 429
                assertNull(gateway.openBotCommandMenu(42L, probe) { true })
                assertEquals(calls + 3, native.requestsOf("getUserFullInfo").size, "No retry of rate limit")

                val route = MutableStateFlow(true)
                native.deferBotFullInfoId = 42L
                val stale = async { gateway.openBotCommandMenu(42L, probe) { route.value } }
                awaitState { native.pendingBotFullInfo != null }
                route.value = false
                native.completeBotFullInfo()
                assertNull(stale.await())

                native.deferBotFullInfoId = 42L
                val held = async { gateway.openBotCommandMenu(42L, probe) { true } }
                awaitState { native.pendingBotFullInfo != null }
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitState { native.deferredGetMe != null && !gateway.draftIdentityVerified.value }
                native.completeBotFullInfo()
                assertNull(held.await())
                native.answerDeferredGetMe()
                awaitState { gateway.draftIdentityVerified.value }
                assertNull(gateway.openBotCommandMenu(42L, probe) { true })
                val newProbe = gateway.draftOwnerRevision.value
                assertNotEquals(probe, newProbe)
                assertNotNull(gateway.openBotCommandMenu(42L, newProbe) { true }).close()
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
                assertTrue(native.requestsOf("downloadFile").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
