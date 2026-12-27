package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.OwnedNotificationResult
import io.xbot.tdlib.TdLib
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class OwnedNotificationTdDesktopTest {
    @Test fun exactVerifiedNativeOwnerFencesReplyAndDismissBeforeDispatch() = runBlocking {
        val root = Files.createTempDirectory("owned-notification")
        val fixture = EngineTdFixture(autoReadyOnStart=true)
        val actions = CopyOnWriteArrayList<Pair<Int,JsonObject>>()
        val native = object : TdLib by fixture {
            override fun send(clientId: Int,request: String) {
                val json = Json.parseToJsonElement(request).jsonObject
                when (json["@type"]?.jsonPrimitive?.content) {
                    "sendMessage" -> {
                        actions += clientId to json
                        fixture.emitUpdate(JsonObject(tdMessageBase(999L,json.getValue("chat_id").jsonPrimitive.long,
                            tdTextContent("fixture"),true).toMutableMap().apply {
                                json["@extra"]?.let { put("@extra",it) }
                            }),clientId)
                    }
                    "removeNotificationGroup" -> {
                        actions += clientId to json
                        fixture.send(clientId,request)
                    }
                    else -> fixture.send(clientId,request)
                }
            }
        }
        val gateway = TdGateway(root.resolve("tdlib").toString(),native)
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val first = gateway.notificationOwner.first { it != null }!!
                assertTrue(gateway.notificationOwnerCurrent(first))
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.replyOwnedNotification(first,42L,"fixture",0,0) { false })
                assertTrue(actions.isEmpty())
                assertEquals(OwnedNotificationResult.Accepted,gateway.replyOwnedNotification(first,42L,"fixture",0,0) { true })
                assertEquals(OwnedNotificationResult.Accepted,gateway.dismissOwnedNotification(first,8,9) { true })
                assertEquals(listOf("sendMessage","removeNotificationGroup"),actions.map { it.second["@type"]?.jsonPrimitive?.content })
                assertTrue(actions.all { it.first == fixture.currentClientId })

                // Same current client with an unresolved duplicate Ready/GetMe
                // is not a verified owner. Even valid old logical account IDs
                // cannot route either native operation.
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                gateway.notificationOwner.first { it == null }
                assertFalse(gateway.notificationOwnerCurrent(first))
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.replyOwnedNotification(first,42L,"stale",0,0) { true })
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.dismissOwnedNotification(first,8,9) { true })
                assertEquals(2,actions.size)
                withTimeout(3_000) { while (fixture.deferredGetMe == null) delay(10) }
                fixture.answerDeferredGetMe()
                val same = gateway.notificationOwner.first { it != null && it.generation != first.generation }!!
                assertEquals(first.userId,same.userId)
                assertFalse(gateway.notificationOwnerCurrent(first))
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.replyOwnedNotification(first,42L,"stale",0,0) { true })
                assertEquals(OwnedNotificationResult.Accepted,gateway.replyOwnedNotification(same,42L,"verified",0,0) { true })
                assertEquals(3,actions.size)

                fixture.selfUserId = first.userId+1
                fixture.emitAuth("authorizationStateReady")
                val next = gateway.notificationOwner.first { it?.userId == fixture.selfUserId }!!
                assertNotEquals(first.authEpoch,next.authEpoch)
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.dismissOwnedNotification(same,8,9) { true })
                assertEquals(OwnedNotificationResult.NotDispatched,gateway.replyOwnedNotification(same,42L,"old owner",0,0) { true })
                assertEquals(3,actions.size)
                assertEquals(OwnedNotificationResult.Accepted,gateway.dismissOwnedNotification(next,8,9) { true })
                assertEquals(4,actions.size)
            }
        } finally {
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }
}
