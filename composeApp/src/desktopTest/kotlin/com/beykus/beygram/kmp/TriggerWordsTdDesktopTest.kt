package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.*
import io.xbot.tdlib.TdLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*

class TriggerWordsTdDesktopTest {
    @Test fun literalRulesUseOriginalUnicodeFoldingAndWordEdges() {
        val whole = TriggerRule("Кафе",TriggerLiteralMode.WholeWord)
        assertTrue(matchesTrigger(whole,"(КАФЕ!)"))
        assertFalse(matchesTrigger(whole,"кафетерий"))
        assertTrue(matchesTrigger(whole.copy(mode=TriggerLiteralMode.Contains),"кафетерий"))
        assertFalse(matchesTrigger(whole.copy(ignoreCase=false),"КАФЕ"))
        assertTrue(matchesTrigger(TriggerRule("ＡＢ",TriggerLiteralMode.WholeWord),"ab"))
        assertTrue(matchesTrigger(TriggerRule("a b",TriggerLiteralMode.WholeWord),"a\u200B\t\u00A0b"))
        assertFalse(triggerRuleValid(TriggerRule("\u200B",TriggerLiteralMode.Contains)))
        assertFalse(matchesTrigger(whole.copy(enabled=false),"кафе"))
    }

    @Test fun persistedDedupAndSettingsNeverCrossVerifiedAccounts() = runBlocking {
        val values = mutableMapOf<Long,String>()
        val disk = object : TriggerDisk {
            override fun read(account: Long) = values[account]
            override fun write(account: Long,value: String) { values[account] = value }
        }
        val a = TriggerIdentity(7,1,1)
        val b = TriggerIdentity(8,2,2)
        var live: TriggerIdentity? = a
        val session = TriggerWordsSession(disk,{ live },{ 10L })
        session.refreshIdentity()
        val rules = listOf(TriggerRule("fixture",TriggerLiteralMode.WholeWord))
        assertTrue(session.replaceRules(a,session.state.value.revision,rules))
        val revision = assertNotNull(session.matchRevision(a,"Fixture words"))
        val alert = TriggerAlert(a,TriggerMessageKey(99,123),10,0,0,revision,100L,Long.MAX_VALUE,0L)
        assertTrue(session.offer(alert,revision) { true })
        assertFalse(session.offer(alert,revision) { true })
        assertEquals(listOf(alert),session.takePending(a))
        assertTrue(session.takePending(a).isEmpty())
        assertFalse(values.getValue(a.account).contains("\"title\""))
        assertFalse(values.getValue(a.account).contains("Fixture words"))
        live = null
        assertTrue(session.takePending(a).isEmpty())
        session.refreshIdentity()
        live = b
        session.refreshIdentity()
        assertTrue(session.state.value.rules.isEmpty())
        assertFalse(session.replaceRules(a,revision,rules))
        assertNull(session.matchRevision(b,"fixture"))
        live = a.copy(epoch=3,probe=3)
        val restarted = TriggerWordsSession(disk,{ live },{ 10L })
        restarted.refreshIdentity()
        val newOwner = assertNotNull(live)
        assertEquals(rules,restarted.state.value.rules)
        val newRevision = assertNotNull(restarted.matchRevision(newOwner,"fixture"))
        val same = alert.copy(identity=newOwner,ruleRevision=newRevision)
        assertFalse(restarted.offer(same,newRevision) { true })
    }

    @Test fun pendingClaimRechecksBindingAfterWaitingForSessionLock() = runBlocking {
        var raw: String? = null
        val owner = TriggerIdentity(7,1,1)
        val disk = object : TriggerDisk {
            override fun read(account: Long) = raw
            override fun write(account: Long,value: String) { raw = value }
        }
        val session = TriggerWordsSession(disk,{ owner },{ 10L })
        session.refreshIdentity()
        assertTrue(session.replaceRules(owner,session.state.value.revision,
            listOf(TriggerRule("fixture",TriggerLiteralMode.Contains))))
        val revision = assertNotNull(session.matchRevision(owner,"fixture"))
        val first = TriggerAlert(owner,TriggerMessageKey(1,1),10,0,0,revision,100L,Long.MAX_VALUE,0L)
        val second = first.copy(key=TriggerMessageKey(1,2))
        assertTrue(session.offer(first,revision) { true })

        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val bound = MutableStateFlow(true)
        val heldOffer = async(Dispatchers.Default) {
            session.offer(second,revision) {
                entered.complete(Unit)
                check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                true
            }
        }
        try {
            withTimeout(5_000) { entered.await() }
            // The real offer holds the session lock. Start the claim while its
            // preflight would pass, then withdraw that host (same native owner).
            assertTrue(bound.value)
            var checks = 0
            val waitingClaim = async(start=CoroutineStart.UNDISPATCHED) {
                val job = currentCoroutineContext()[Job]
                session.takePending(owner) {
                    checks++
                    job?.isActive == true && bound.value
                }
            }
            assertFalse(waitingClaim.isCompleted)
            assertEquals(0,checks)
            bound.value = false
            release.countDown()
            assertTrue(withTimeout(5_000) { heldOffer.await() })
            assertTrue(withTimeout(5_000) { waitingClaim.await() }.isEmpty())
            assertEquals(1,checks)
            assertEquals(listOf(first,second),session.state.value.pending)
            bound.value = true
            assertEquals(listOf(first,second),session.takePending(owner) { bound.value })
            assertTrue(session.takePending(owner).isEmpty())
            assertFalse(session.offer(first,revision) { true })
        } finally {
            release.countDown()
        }
    }

    @Test fun agePrunedDedupSaturatesWithoutEvictingAndFailedReadbackCannotRing() = runBlocking {
        var now = 1_000L
        val owner = TriggerIdentity(7,1,1)
        var raw: String? = null
        var silentlyDropWrite = false
        var failWrite = false
        val disk = object : TriggerDisk {
            override fun read(account: Long) = raw
            override fun write(account: Long,value: String) {
                if (failWrite) error("synthetic write failure")
                if (!silentlyDropWrite) raw = value
            }
        }
        fun session() = TriggerWordsSession(disk,{ owner },{ now })
        val original = session()
        original.refreshIdentity()
        assertTrue(original.replaceRules(owner,original.state.value.revision,
            listOf(TriggerRule("fixture",TriggerLiteralMode.Contains))))
        fun alert(id: Long,rev: Long) = TriggerAlert(owner,TriggerMessageKey(1,id),now,0,0,rev,now+600,Long.MAX_VALUE,0L)
        val rev = assertNotNull(original.matchRevision(owner,"fixture"))
        for (i in 1L..TRIGGER_MAX_SEEN.toLong()) {
            assertTrue(original.offer(alert(i,rev),rev) { true })
            original.takePending(owner)
        }
        assertFalse(original.offer(alert(201,rev),rev) { true },"Saturation must not evict a live id")
        val restarted = session()
        restarted.refreshIdentity()
        val rev2 = assertNotNull(restarted.matchRevision(owner,"fixture"))
        assertFalse(restarted.offer(alert(1,rev2),rev2) { true },"Oldest still-live ID survives restart")
        assertFalse(restarted.offer(alert(201,rev2),rev2) { true })
        now = 999L
        assertFalse(restarted.offer(alert(201,rev2),rev2) { true },"Clock rollback fails closed")
        now = 1_601L
        silentlyDropWrite = true
        assertFalse(restarted.offer(alert(201,rev2),rev2) { true },"Readback must match before publishing")
        assertTrue(restarted.takePending(owner).isEmpty())
        silentlyDropWrite = false
        failWrite = true
        assertFalse(restarted.offer(alert(201,rev2),rev2) { true })
        assertTrue(restarted.takePending(owner).isEmpty())
        failWrite = false
        assertTrue(restarted.offer(alert(201,rev2),rev2) { true },"Expired ids can be pruned")
        assertEquals(201L,restarted.takePending(owner).single().key.message)
        assertFalse(restarted.offer(alert(201,rev2),rev2) { true })
    }

    @Test fun nativeMutedIncomingUsesActualMetadataAndCannotDeliverAcrossIdentityProbe() = runBlocking {
        val root = Files.createTempDirectory("trigger-native")
        val fixture = EngineTdFixture(autoReadyOnStart = true)
        val gateway = TdGateway(root.resolve("tdlib").toString(),fixture)
        val posts = mutableListOf<Pair<String,String>>()
        val tray = DesktopSystemTrayController(notificationSink = { title,body -> posts += title to body; true })
        try {
            withTimeout(12_000) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val session = gateway.triggerWords
                val initial = session.state.first { it.identity?.account == fixture.selfUserId && it.storageReady }
                val owner = assertNotNull(initial.identity)
                val notificationProof = assertNotNull(gateway.notificationOwner.value)
                assertEquals(owner.account,notificationProof.userId)
                assertEquals(owner.epoch,notificationProof.authEpoch)
                assertEquals(owner.probe,notificationProof.generation)
                assertTrue(gateway.notificationOwnerCurrent(notificationProof))
                assertTrue(session.replaceRules(owner,initial.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.WholeWord))))
                // Real UpdateNewMessage, not a notification group: muted chats have no native alert.
                fun message(id: Long,chat: Long,outgoing: Boolean = false,date: Long = System.currentTimeMillis()/1000L) =
                    JsonObject(tdMessageBase(id,chat,tdTextContent("Synthetic fixture matching text"),outgoing).toMutableMap().apply {
                        put("date",JsonPrimitive(date))
                    })
                fun mutedChat(chat: Long,protected: Boolean = false) = JsonObject(
                    fixture.chatJson(chat).toMutableMap().apply {
                        put("has_protected_content",JsonPrimitive(protected))
                        put("notification_settings",buildJsonObject {
                            put("@type","chatNotificationSettings")
                            put("use_default_mute_for",false)
                            put("mute_for",3600)
                        })
                    }
                )
                fixture.emitNewMessage(message(81L,81L,outgoing=true))
                fixture.emitNewMessage(message(82L,82L,date=System.currentTimeMillis()/1000L-601L))
                fixture.emitNewMessage(JsonObject(message(83L,83L).toMutableMap().apply { put("can_be_saved",JsonPrimitive(false)) }))
                fixture.emitNewMessage(JsonObject(message(84L,84L).toMutableMap().apply { put("auto_delete_in",JsonPrimitive(2.0)) }))
                fixture.emitNewMessage(JsonObject(message(85L,85L).toMutableMap().apply { put("self_destruct_in",JsonPrimitive(2.0)) }))
                fixture.deferredGetChatIds += 42L
                fixture.emitNewMessage(message(100L,42L))
                fixture.awaitDeferredGetChat(42L)
                fixture.answerDeferredGetChat(42L,mutedChat(42L))
                val alert = session.state.first { it.pending.isNotEmpty() }.pending.single()
                assertEquals(TriggerMessageKey(42L,100L),alert.key)
                assertEquals(owner,alert.identity)
                assertFalse(fixture.requests.any { request ->
                    val id = request["chat_id"]?.jsonPrimitive?.longOrNull
                    request["@type"]?.jsonPrimitive?.content == "getChat" && id != null && id in setOf(81L,82L,83L,84L,85L)
                },"Outgoing, expired, non-saveable and timer-bearing messages must not request trigger metadata")
                assertTrue(gateway.triggerAlertStillAllowed(alert))
                val pending = session.takePending(owner)
                assertEquals(listOf(alert),pending)
                assertTrue(session.takePending(owner).isEmpty())
                assertFalse(tray.postTriggerAlert(alert,NotificationPreferences(enabled=false),NotificationPresentation(),true) { true })
                assertFalse(tray.postTriggerAlert(alert,NotificationPreferences(background=false),NotificationPresentation(),true) { true })
                assertFalse(tray.postTriggerAlert(alert,NotificationPreferences(),NotificationPresentation(true,setOf(42L)),true) { true })
                assertTrue(tray.postTriggerAlert(alert,NotificationPreferences(previews=false),NotificationPresentation(),true) {
                    gateway.triggerAlertStillAllowed(alert)
                })
                assertEquals(1,posts.size)
                assertFalse(posts.single().toString().contains("Synthetic fixture"))
                assertFalse(posts.single().toString().contains("Chat 42"))

                // A native media caption also follows the actual trigger path.
                // A timer-bearing ingress remains denied when replayed without the timer.
                fixture.emitNewMessage(message(84L,84L))
                fixture.deferredGetChatIds += 44L
                val photo = tdPhotoMessageJson(102L,44L)
                val caption = JsonObject(photo.getValue("content").jsonObject.toMutableMap().apply {
                    put("caption",buildJsonObject { put("@type","formattedText"); put("text","Fixture caption") })
                })
                fixture.emitNewMessage(JsonObject(photo.toMutableMap().apply {
                    put("content",caption); put("date",JsonPrimitive(System.currentTimeMillis()/1000L))
                }))
                fixture.awaitDeferredGetChat(44L)
                fixture.answerDeferredGetChat(44L,mutedChat(44L))
                val captionAlert = session.state.first { it.pending.any { a -> a.key == TriggerMessageKey(44L,102L) } }
                assertEquals(TriggerMessageKey(44L,102L),captionAlert.pending.single().key)
                session.takePending(owner)
                assertFalse(fixture.requests.any { request ->
                    request["@type"]?.jsonPrimitive?.content == "getChat" && request["chat_id"]?.jsonPrimitive?.longOrNull == 84L
                })
                fixture.deferredGetChatIds += 45L
                fixture.emitNewMessage(message(103L,45L))
                fixture.awaitDeferredGetChat(45L)
                val beforeProtectedProof = gateway.triggerMetadataChanges.value
                fixture.answerDeferredGetChat(45L,mutedChat(45L,protected=true))
                gateway.triggerMetadataChanges.first { it > beforeProtectedProof }
                assertNull(withTimeoutOrNull(350L) {
                    session.state.first { it.pending.any { a -> a.key.chat == 45L } }
                },"Protected chat must not produce an alert")

                // The negative GetChat proof is sticky for a later replay even
                // without a separate UpdateChatHasProtectedContent event.
                val protectedRequests = fixture.requests.count { it["@type"]?.jsonPrimitive?.content == "getChat" &&
                    it["chat_id"]?.jsonPrimitive?.longOrNull == 45L }
                fixture.emitNewMessage(message(104L,45L))
                // An in-flight chat metadata response is held across a duplicate Ready/GetMe.
                fixture.deferredGetChatIds += 43L
                fixture.emitNewMessage(message(101L,43L))
                fixture.awaitDeferredGetChat(43L)
                assertEquals(protectedRequests,fixture.requests.count { it["@type"]?.jsonPrimitive?.content == "getChat" &&
                    it["chat_id"]?.jsonPrimitive?.longOrNull == 45L })
                fixture.deferNextGetMe = true
                fixture.selfUserId = owner.account + 1
                fixture.emitAuth("authorizationStateReady")
                gateway.verifiedDocumentOwner.first { it == null }
                assertNull(gateway.notificationOwner.value)
                assertFalse(gateway.notificationOwnerCurrent(notificationProof))
                fixture.answerDeferredGetChat(43L,mutedChat(43L))
                withTimeout(3_000) { while (fixture.deferredGetMe == null) delay(10) }
                assertFalse(gateway.triggerAlertStillAllowed(alert))
                assertFalse(tray.postTriggerAlert(alert,NotificationPreferences(),NotificationPresentation(),true) {
                    gateway.triggerAlertStillAllowed(alert)
                })
                fixture.answerDeferredGetMe()
                val next = session.state.first { it.identity?.account == fixture.selfUserId && it.storageReady }
                assertTrue(next.rules.isEmpty())
                assertTrue(next.pending.isEmpty())
                assertTrue(next.recent.isEmpty())
                // Old-owner denied chat IDs must not poison the new verified owner.
                val replacement = assertNotNull(next.identity)
                val replacementProof = assertNotNull(gateway.notificationOwner.value)
                assertEquals(replacement.account,replacementProof.userId)
                assertEquals(replacement.epoch,replacementProof.authEpoch)
                assertEquals(replacement.probe,replacementProof.generation)
                assertFalse(gateway.notificationOwnerCurrent(notificationProof))
                assertTrue(session.replaceRules(replacement,next.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.WholeWord))))
                fixture.deferredGetChatIds += 45L
                fixture.emitNewMessage(message(104L,45L))
                fixture.awaitDeferredGetChat(45L)
                fixture.answerDeferredGetChat(45L,mutedChat(45L))
                val replacementAlert = session.state.first { it.pending.isNotEmpty() }.pending.single()
                assertEquals(replacement,replacementAlert.identity)
                assertEquals(TriggerMessageKey(45L,104L),replacementAlert.key)
                assertEquals(1,posts.size)
                assertFalse(fixture.requests.any { it["@type"]?.jsonPrimitive?.content == "viewMessages" })
            }
        } finally {
            gateway.shutdown(); tray.dispose()
            root.toFile().deleteRecursively()
        }
    }
    @Test fun inheritedMuteExpiryAndReceiptRevocationsFenceHeldAndQueuedAlerts() = runBlocking {
        val root = Files.createTempDirectory("trigger-native-revoke")
        val fixture = EngineTdFixture(autoReadyOnStart = true)
        val scopeMute = MutableStateFlow(3)
        val native = object : TdLib by fixture {
            override fun send(clientId: Int,request: String) {
                val json = Json.parseToJsonElement(request).jsonObject
                if (json["@type"]?.jsonPrimitive?.content != "getScopeNotificationSettings") {
                    fixture.send(clientId,request)
                } else {
                    fixture.emitUpdate(buildJsonObject {
                        json["@extra"]?.let { put("@extra",it) }
                        put("@type","scopeNotificationSettings")
                        put("mute_for",scopeMute.value)
                        put("show_preview",true)
                    },clientId)
                }
            }
        }
        val gateway = TdGateway(root.resolve("tdlib").toString(),native)
        val posts = mutableListOf<String>()
        val tray = DesktopSystemTrayController(notificationSink = { _,body -> posts += body; true })
        try {
            withTimeout(24_000L) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val session = gateway.triggerWords
                val initial = session.state.first { it.identity != null && it.storageReady }
                val owner = assertNotNull(initial.identity)
                assertTrue(session.replaceRules(owner,initial.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.WholeWord))))

                fun message(id: Long,chat: Long) = JsonObject(
                    tdMessageBase(id,chat,tdTextContent("fixture")).toMutableMap().apply {
                        put("date",JsonPrimitive(System.currentTimeMillis()/1000L))
                    }
                )
                fun muteChat(chat: Long,inherited: Boolean = false) = JsonObject(fixture.chatJson(chat).toMutableMap().apply {
                    put("notification_settings",buildJsonObject {
                        put("@type","chatNotificationSettings")
                        put("use_default_mute_for",inherited)
                        put("mute_for",if (inherited) 0 else 3600)
                    })
                })
                suspend fun hold(id: Long,chat: Long) {
                    fixture.deferredGetChatIds += chat
                    fixture.emitNewMessage(message(id,chat))
                    fixture.awaitDeferredGetChat(chat)
                }
                suspend fun positive(id: Long,chat: Long,inherited: Boolean = false): TriggerAlert {
                    hold(id,chat)
                    fixture.answerDeferredGetChat(chat,muteChat(chat,inherited))
                    return session.state.first { it.pending.any { a -> a.key == TriggerMessageKey(chat,id) } }
                        .pending.single { it.key == TriggerMessageKey(chat,id) }
                }
                suspend fun invalidate(kind: String,id: Long,chat: Long) {
                    val before = gateway.triggerMetadataChanges.value
                    when (kind) {
                        "ephemeral" -> fixture.emitUpdate(buildJsonObject {
                            put("@type","updateMessageEphemeralContent")
                            put("chat_id",chat); put("message_id",id)
                            put("ephemeral_content",buildJsonObject {
                                put("@type","ephemeralMessageContent")
                                put("can_be_saved",false)
                                put("content",tdTextContent("replacement"))
                            })
                        })
                        "content" -> fixture.emitContent(chat,id,"replacement")
                        "edit" -> fixture.emitEdited(chat,id)
                        "delete" -> fixture.emitDelete(chat,listOf(id),fromCache=false)
                        "unmute" -> fixture.emitUpdate(buildJsonObject {
                            put("@type","updateChatNotificationSettings")
                            put("chat_id",chat)
                            put("notification_settings",buildJsonObject {
                                put("@type","chatNotificationSettings")
                                put("use_default_mute_for",false)
                                put("mute_for",0)
                            })
                        })
                        else -> error("invalid fixture")
                    }
                    gateway.triggerMetadataChanges.first { it > before }
                }
                fun reject(alert: TriggerAlert) {
                    assertFalse(gateway.triggerAlertStillAllowed(alert))
                    assertFalse(tray.postTriggerAlert(alert,NotificationPreferences(),NotificationPresentation(),true) {
                        gateway.triggerAlertStillAllowed(alert)
                    })
                }

                // useDefaultMuteFor=true with chat.muteFor=0 must use the actual scope response.
                val inherited = positive(300,60,inherited=true)
                assertTrue(gateway.triggerAlertStillAllowed(inherited))
                session.takePending(owner)
                // Relative mute evidence expires before a delayed publication.
                val inheritedStamp = gateway.triggerMetadataChanges.value
                withTimeout(5_000) {
                    while (System.currentTimeMillis()/1000L < inherited.muteUntil) delay(20)
                }
                assertEquals(inheritedStamp,gateway.triggerMetadataChanges.value)
                reject(inherited)
                scopeMute.value = 3600

                // Every authoritative invalidation must beat the held native metadata reply.
                for ((i,kind) in listOf("ephemeral","content","edit","delete","unmute").withIndex()) {
                    val chat = 70L+i
                    val id = 400L+i
                    hold(id,chat)
                    invalidate(kind,id,chat)
                    fixture.answerDeferredGetChat(chat,muteChat(chat))
                    assertNull(withTimeoutOrNull(250L) { session.state.first {
                        it.pending.any { a -> a.key == TriggerMessageKey(chat,id) }
                    } }, "Held $kind must discard the match")
                }

                // A queued (already matched) alert is still denied at the native sink.
                for ((i,kind) in listOf("ephemeral","content","edit","delete","unmute").withIndex()) {
                    val chat = 90L+i
                    val id = 500L+i
                    val alert = positive(id,chat)
                    assertTrue(gateway.triggerAlertStillAllowed(alert))
                    invalidate(kind,id,chat)
                    val claimed = session.takePending(owner)
                    assertTrue(claimed.contains(alert))
                    reject(alert)
                }
                val retained = positive(600,110)
                val before = gateway.triggerMetadataChanges.value
                fixture.emitDelete(110,listOf(600L),fromCache=true)
                // The next actual valid trigger is a queue barrier for this cache update;
                // it does not create an authoritative invalidation for the retained id.
                positive(601,111)
                assertEquals(before,gateway.triggerMetadataChanges.value)
                assertTrue(gateway.triggerAlertStillAllowed(retained))
                session.takePending(owner)

                fun metadataQueries(chat: Long) = fixture.requests.count {
                    it["@type"]?.jsonPrimitive?.content == "getChat" && it["chat_id"]?.jsonPrimitive?.longOrNull == chat
                }
                // Authoritative message facts arrive before a stale incoming replay.
                for ((i,kind) in listOf("ephemeral","content","edit","delete","unmute").withIndex()) {
                    val chat = 120L+i
                    val id = 700L+i
                    invalidate(kind,id,chat)
                    val queries = metadataQueries(chat)
                    fixture.emitNewMessage(message(id,chat))
                    positive(710L+i,140L+i)
                    session.takePending(owner)
                    assertEquals(queries,metadataQueries(chat),"$kind first must deny a later stale new-message replay")
                }

                // Authoritative protected/TTL facts outrank a stale cached chat object.
                for ((i,protected) in listOf(true,false).withIndex()) {
                    val chat = 150L+i
                    val beforePrivacy = gateway.triggerMetadataChanges.value
                    if (protected) fixture.emitChatHasProtectedContent(chat,true) else fixture.emitChatAutoDelete(chat,60)
                    gateway.triggerMetadataChanges.first { it > beforePrivacy }
                    val beforeCache = gateway.triggerMetadataChanges.value
                    fixture.emitUpdate(buildJsonObject {
                        put("@type","updateNewChat")
                        put("chat",fixture.chatJson(chat))
                    })
                    gateway.triggerMetadataChanges.first { it > beforeCache }
                    val queries = metadataQueries(chat)
                    fixture.emitNewMessage(message(800L+i,chat))
                    positive(810L+i,160L+i)
                    session.takePending(owner)
                    assertEquals(queries,metadataQueries(chat),"Stale positive cache must not clear authoritative privacy")
                }

                // An authoritative scope unmute predates a replay. Both GetChat
                // and GetScopeNotificationSettings are deliberately stale/muted.
                val beforeUnmuteScope = gateway.triggerMetadataChanges.value
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateScopeNotificationSettings")
                    put("scope",buildJsonObject { put("@type","notificationSettingsScopePrivateChats") })
                    put("notification_settings",buildJsonObject {
                        put("@type","scopeNotificationSettings"); put("mute_for",0); put("show_preview",true)
                    })
                })
                gateway.triggerMetadataChanges.first { it > beforeUnmuteScope }
                hold(850L,165L)
                fixture.answerDeferredGetChat(165L,muteChat(165L,inherited=true))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(165L,850L) }
                } },"Stale inherited mute must not outweigh authoritative scope unmute")

                // A stale individual claim without mode authority must also
                // lose to an authoritative unmuted default.
                hold(853L,168L)
                fixture.answerDeferredGetChat(168L,muteChat(168L))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(168L,853L) }
                } },"Cached individual mute is not authoritative")

                suspend fun chatMode(chat: Long,inherited: Boolean,mute: Int): Long {
                    val before = gateway.triggerMetadataChanges.value
                    fixture.emitUpdate(buildJsonObject {
                        put("@type","updateChatNotificationSettings")
                        put("chat_id",chat)
                        put("notification_settings",buildJsonObject {
                            put("@type","chatNotificationSettings")
                            put("use_default_mute_for",inherited); put("mute_for",mute)
                        })
                    })
                    gateway.triggerMetadataChanges.first { it > before }
                    return System.currentTimeMillis()/1000L
                }
                suspend fun nextSecond(after: Long) {
                    withTimeout(3_000L) { while (System.currentTimeMillis()/1000L <= after) delay(20) }
                }
                val individualAt = chatMode(168L,false,3600)
                val oldModeQueries = metadataQueries(168L)
                fixture.emitNewMessage(JsonObject(message(854L,168L).toMutableMap().apply {
                    put("date",JsonPrimitive(individualAt-2L))
                }))
                // Explicit individual mute defeats default unmute and the
                // deliberately stale inherited cache on a genuinely new message.
                nextSecond(individualAt)
                val individual = positive(855L,168L,inherited=true)
                assertEquals(oldModeQueries+1,metadataQueries(168L),"Pre-transition replay never requests metadata")
                assertTrue(gateway.triggerAlertStillAllowed(individual))
                session.takePending(owner)
                val inheritAt = chatMode(168L,true,3600)
                assertFalse(gateway.triggerAlertStillAllowed(individual))
                nextSecond(inheritAt)
                hold(856L,168L)
                fixture.answerDeferredGetChat(168L,muteChat(168L))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(168L,856L) }
                } },"Authoritative inherit cannot use a stale individual mute under an unmuted scope")

                val beforeRemute = gateway.triggerMetadataChanges.value
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateScopeNotificationSettings")
                    put("scope",buildJsonObject { put("@type","notificationSettingsScopePrivateChats") })
                    put("notification_settings",buildJsonObject {
                        put("@type","scopeNotificationSettings"); put("mute_for",3600); put("show_preview",true)
                    })
                })
                gateway.triggerMetadataChanges.first { it > beforeRemute }
                val replayDate = System.currentTimeMillis()/1000L-2L
                fixture.deferredGetChatIds += 166L
                fixture.emitNewMessage(JsonObject(message(851L,166L).toMutableMap().apply { put("date",JsonPrimitive(replayDate)) }))
                fixture.awaitDeferredGetChat(166L)
                fixture.answerDeferredGetChat(166L,muteChat(166L,inherited=true))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(166L,851L) }
                } },"Explicit remute cannot revive messages from before the transition")
                val remuteSecond = System.currentTimeMillis()/1000L
                withTimeout(3_000L) { while (System.currentTimeMillis()/1000L <= remuteSecond) delay(20) }
                assertTrue(gateway.triggerAlertStillAllowed(positive(852L,167L,inherited=true)))
                // Authoritative inherit ignores cached individual setting. The
                // current scope proof is positive; stale scope RPC now claims zero.
                scopeMute.value = 0
                val inheritedViaMode = positive(857L,168L,inherited=false)
                assertTrue(gateway.triggerAlertStillAllowed(inheritedViaMode))
                session.takePending(owner)
                // A receipt proof's deadline cannot be refreshed by a later stale,
                // much longer cached mute; a fresh replay after expiry never probes.
                val shortAt = chatMode(169L,false,6)
                nextSecond(shortAt)
                val short = positive(858L,169L)
                session.takePending(owner)
                withTimeout(8_000L) { while (System.currentTimeMillis()/1000L < short.muteUntil) delay(20) }
                assertFalse(gateway.triggerAlertStillAllowed(short))
                val expiredQueries = metadataQueries(169L)
                fixture.emitNewMessage(message(859L,169L))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(169L,859L) }
                } })
                assertEquals(expiredQueries,metadataQueries(169L))

                // Large authoritative deletes exceed the bounded deny set. Close
                // the recent window instead of evicting live revocations.
                val beforeOverflow = gateway.triggerMetadataChanges.value
                fixture.emitDelete(170,(1L..513L).toList(),fromCache=false)
                gateway.triggerMetadataChanges.first { it > beforeOverflow }
                val queries = metadataQueries(171L)
                fixture.emitNewMessage(message(900,171))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(171L,900L) }
                } })
                assertEquals(queries,metadataQueries(171L))
                assertTrue(posts.isEmpty())
            }
        } finally {
            gateway.shutdown(); tray.dispose()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun retiredSourceCannotPoisonNewScopeAndMetadataSerialNeverRegresses() = runBlocking {
        val root = Files.createTempDirectory("trigger-native-source")
        val fixture = EngineTdFixture(autoReadyOnStart = true)
        val gateway = TdGateway(root.resolve("tdlib").toString(),fixture)
        val observed = MutableStateFlow<List<Long>>(emptyList())
        val observer = launch(start=CoroutineStart.UNDISPATCHED) {
            gateway.triggerMetadataChanges.collect { serial -> observed.value = observed.value + serial }
        }
        try {
            withTimeout(15_000L) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val session = gateway.triggerWords
                val initial = session.state.first { it.identity != null && it.storageReady }
                val account = assertNotNull(initial.identity)
                val oldClient = fixture.currentClientId
                assertTrue(session.replaceRules(account,initial.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.WholeWord))))

                // Establish a scope, then close/recreate the actual TD client.
                fun message(id: Long,chat: Long) = JsonObject(
                    tdMessageBase(id,chat,tdTextContent("fixture")).toMutableMap().apply {
                        put("date",JsonPrimitive(System.currentTimeMillis()/1000L))
                    }
                )
                fun mutedChat(chat: Long) = JsonObject(fixture.chatJson(chat).toMutableMap().apply {
                    put("notification_settings",buildJsonObject {
                        put("@type","chatNotificationSettings")
                        put("use_default_mute_for",false)
                        put("mute_for",3600)
                    })
                })
                suspend fun positive(id: Long,chat: Long): TriggerAlert {
                    fixture.deferredGetChatIds += chat
                    fixture.emitNewMessage(message(id,chat))
                    fixture.awaitDeferredGetChat(chat)
                    fixture.answerDeferredGetChat(chat,mutedChat(chat))
                    return session.state.first { it.pending.any { a -> a.key == TriggerMessageKey(chat,id) } }
                        .pending.single { it.key == TriggerMessageKey(chat,id) }
                }
                val old = positive(1_000L,200L)
                session.takePending(account)
                fixture.emitAuth("authorizationStateClosed",oldClient)
                withTimeout(5_000L) { while (fixture.currentClientId == oldClient) delay(10) }
                val next = session.state.first { it.identity?.epoch?.let { epoch -> epoch != account.epoch } == true && it.storageReady }
                val newOwner = assertNotNull(next.identity)
                assertFalse(gateway.triggerAlertStillAllowed(old))
                val fresh = positive(1_001L,201L)
                val beforeOld = gateway.triggerMetadataChanges.value
                fixture.emitUpdate(buildJsonObject {
                    put("@type","updateMessageEphemeralContent")
                    put("chat_id",202L); put("message_id",1_002L)
                    put("ephemeral_content",buildJsonObject {
                        put("@type","ephemeralMessageContent")
                        put("can_be_saved",false)
                        put("content",tdTextContent("replacement"))
                    })
                },oldClient)
                val unaffected = positive(1_002L,202L)
                assertEquals(newOwner,unaffected.identity)
                assertTrue(gateway.triggerAlertStillAllowed(fresh))
                assertTrue(gateway.triggerAlertStillAllowed(unaffected))
                assertEquals(beforeOld,gateway.triggerMetadataChanges.value)
                assertTrue(observed.value.zipWithNext().all { (a,b) -> a <= b })
                session.takePending(newOwner)

                // A protective chat fact received during a duplicate Ready hold
                // has no trusted chat/account assignment. If the same owner is
                // confirmed, the old scope stays conservatively closed.
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                gateway.verifiedDocumentOwner.first { it == null }
                val heldSerial = gateway.triggerMetadataChanges.value
                fixture.emitChatHasProtectedContent(203L,true)
                gateway.triggerMetadataChanges.first { it > heldSerial }
                withTimeout(3_000) { while (fixture.deferredGetMe == null) delay(10) }
                fixture.answerDeferredGetMe()
                val resumed = session.state.first { it.identity?.account == newOwner.account &&
                    it.identity?.probe != newOwner.probe && it.storageReady }
                assertEquals(newOwner.epoch,resumed.identity?.epoch)
                val beforeHoldReplay = fixture.requests.count {
                    it["@type"]?.jsonPrimitive?.content == "getChat" && it["chat_id"]?.jsonPrimitive?.longOrNull == 204L
                }
                fixture.emitNewMessage(message(1_003L,204L))
                assertNull(withTimeoutOrNull(350L) { session.state.first {
                    it.pending.any { a -> a.key == TriggerMessageKey(204L,1_003L) }
                } })
                assertEquals(beforeHoldReplay,fixture.requests.count {
                    it["@type"]?.jsonPrimitive?.content == "getChat" && it["chat_id"]?.jsonPrimitive?.longOrNull == 204L
                })
                assertTrue(observed.value.zipWithNext().all { (a,b) -> a <= b })
            }
        } finally {
            observer.cancelAndJoin()
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun muteProofIsBoundedByReceiptAndBothClocks() {
        val individual = TriggerMuteProof(TriggerMuteMode.Individual,100,2_000,3)
        assertFalse(individual.permitsDate(100))
        assertTrue(individual.permitsDate(101))
        val window = assertNotNull(individual.window())
        assertEquals(103L,window.wallUntil)
        assertEquals(5_000L,window.monoUntil)
        assertTrue(window.current(102,4_999))
        assertFalse(window.current(103,4_000))
        assertFalse(window.current(102,5_000))
        assertFalse(window.current(99,5_000),"Wall rollback cannot prolong a positive mute")
        assertNull(TriggerMuteProof(TriggerMuteMode.Inherit,100,2_000,3600).window())
        assertNull(TriggerMuteProof(TriggerMuteMode.Unmuted,100,2_000,3600).window())
        assertNull(TriggerMuteProof(TriggerMuteMode.Individual,Long.MAX_VALUE,2_000,3).window())
        assertNull(TriggerMuteProof(TriggerMuteMode.Individual,100,Long.MAX_VALUE,3).window())
        assertEquals(TriggerMuteWindow(102,4_000),window.intersect(TriggerMuteWindow(102,4_000)))
    }

    @Test fun authorizationLifecycleIsIndependentOfMediaGenerationUntilSerialRetirement() {
        assertTrue(acceptUpdateSource(true,true,false,false),"Same current native client must process lifecycle after media reset")
        assertTrue(acceptUpdateSource(true,true,true,false))
        assertTrue(acceptUpdateSource(true,false,true,false))
        assertFalse(acceptUpdateSource(true,false,false,false))
        assertFalse(acceptUpdateSource(false,true,true,false),"Retired source cannot change auth")
        assertFalse(acceptUpdateSource(false,true,false,false))
        // Serial retirement may suspend in native Close while td still points
        // to the old client and media generation has not changed.
        for (authorization in listOf(false,true)) for (generation in listOf(false,true)) {
            assertFalse(acceptUpdateSource(true,authorization,generation,true))
        }
    }

    @Test fun serialAccountRetirementRevokesRealTriggerAlertBeforeNativeCloseCompletes() = runBlocking {
        val root = Files.createTempDirectory("trigger-account-retirement")
        val fixture = EngineTdFixture()
        val manager = DesktopAccountManager(DesktopAccountRegistry(Files.createDirectory(root.resolve("tdlib"))),fixture)
        try {
            withTimeout(20_000) {
                val first = assertIs<DesktopAccountState.Active>(manager.state.value)
                loginEngineGatewayToReady(first.gateway)
                val session = first.gateway.triggerWords
                val initial = session.state.first { it.identity?.account == fixture.selfUserId && it.storageReady }
                val owner = assertNotNull(initial.identity)
                assertTrue(session.replaceRules(owner,initial.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.Contains))))
                fun incoming(id: Long,chat: Long) = JsonObject(
                    tdMessageBase(id,chat,tdTextContent("Synthetic fixture"),false).toMutableMap().apply {
                        put("date",JsonPrimitive(System.currentTimeMillis()/1000L))
                    }
                )
                fun mutedChat(chat: Long) = JsonObject(fixture.chatJson(chat).toMutableMap().apply {
                    put("notification_settings",buildJsonObject {
                        put("@type","chatNotificationSettings")
                        put("use_default_mute_for",false)
                        put("mute_for",3600)
                    })
                })
                fixture.deferredGetChatIds += 42L
                fixture.emitNewMessage(incoming(100L,42L))
                fixture.awaitDeferredGetChat(42L)
                fixture.answerDeferredGetChat(42L,mutedChat(42L))
                val alert = session.state.first { it.pending.isNotEmpty() }.pending.single()
                assertEquals(TriggerMessageKey(42L,100L),alert.key)
                assertTrue(first.gateway.triggerAlertStillAllowed(alert))

                // An in-flight positive metadata response must not resurrect the
                // old trigger queue while the native Close ticket is withheld.
                fixture.deferredGetChatIds += 43L
                fixture.emitNewMessage(incoming(101L,43L))
                fixture.awaitDeferredGetChat(43L)
                fixture.deferClose = true
                val switching = async { manager.add(first.gateway) }
                fixture.awaitRequest("close")
                assertIs<DesktopAccountState.Switching>(manager.state.value)
                assertNull(session.currentIdentity())
                assertFalse(first.gateway.triggerAlertStillAllowed(alert))
                assertTrue(session.takePending(owner).isEmpty())
                fixture.answerDeferredGetChat(43L,mutedChat(43L))
                fixture.emitNewMessage(incoming(102L,44L))
                assertNull(session.matchRevision(owner,"fixture"))
                while (fixture.deferredClose == null) delay(10)
                fixture.deferClose = false
                fixture.completeClose()
                switching.await()
                assertFalse(first.gateway.triggerAlertStillAllowed(alert))
                assertTrue(session.takePending(owner).isEmpty())
                assertTrue(session.state.value.recent.all { it.key == alert.key })
                assertFalse(fixture.requests.any {
                    it["@type"]?.jsonPrimitive?.content == "getChat" &&
                        it["chat_id"]?.jsonPrimitive?.longOrNull == 44L
                },"Retired collector cannot start metadata work for a queued message")

                val second = assertIs<DesktopAccountState.Active>(manager.state.value)
                fixture.selfUserId = 101L
                loginEngineGatewayToReady(second.gateway)
                val fresh = second.gateway.triggerWords.state.first { it.identity?.account == 101L && it.storageReady }
                assertTrue(fresh.rules.isEmpty())
                assertTrue(fresh.pending.isEmpty())
                assertFalse(second.gateway.triggerAlertStillAllowed(alert))
            }
        } finally {
            manager.shutdown()
            fixture.finish()
            root.toFile().deleteRecursively()
        }
    }

    @Test fun initialIdentityCreatesScopeBeforeAnyIncomingMessage() = runBlocking {
        for (muteFact in listOf(false,true)) checkInitialHold(muteFact)
    }

    private suspend fun checkInitialHold(muteFact: Boolean) {
        val root = Files.createTempDirectory("trigger-first-hold")
        val fixture = EngineTdFixture(autoReadyOnStart = true)
        val gateway = TdGateway(root.resolve("tdlib").toString(),fixture)
        try {
            withTimeout(12_000L) {
                gateway.start()
                gateway.login.first { it == LoginStep.Ready }
                val session = gateway.triggerWords
                val initial = session.state.first { it.identity != null && it.storageReady }
                val owner = assertNotNull(initial.identity)
                assertTrue(session.replaceRules(owner,initial.revision,listOf(TriggerRule("fixture",TriggerLiteralMode.Contains))))
                // No prior message or privacy receipt has created an ingress scope.
                fixture.deferNextGetMe = true
                fixture.emitAuth("authorizationStateReady")
                gateway.verifiedDocumentOwner.first { it == null }
                val before = gateway.triggerMetadataChanges.value
                if (!muteFact) fixture.emitChatHasProtectedContent(305L,true)
                else fixture.emitUpdate(buildJsonObject {
                    put("@type","updateChatNotificationSettings")
                    put("chat_id",305L)
                    put("notification_settings",buildJsonObject {
                        put("@type","chatNotificationSettings")
                        put("use_default_mute_for",false); put("mute_for",2)
                    })
                })
                gateway.triggerMetadataChanges.first { it > before }
                withTimeout(3_000L) { while (fixture.deferredGetMe == null) delay(10) }
                fixture.answerDeferredGetMe()
                val resumed = session.state.first { it.identity?.account == owner.account &&
                    it.identity?.probe != owner.probe && it.storageReady }
                assertEquals(owner.epoch,resumed.identity?.epoch)
                // Ensure this is a genuinely new receipt, not just rejection by
                // the one-second replay floor from duplicate Ready.
                val second = System.currentTimeMillis()/1000L
                withTimeout(3_000L) { while (System.currentTimeMillis()/1000L <= second) delay(20) }
                val queries = fixture.requests.count {
                    it["@type"]?.jsonPrimitive?.content == "getChat" && it["chat_id"]?.jsonPrimitive?.longOrNull == 305L
                }
                fixture.emitNewMessage(JsonObject(tdMessageBase(1_005L,305L,tdTextContent("fixture")).toMutableMap().apply {
                    put("date",JsonPrimitive(System.currentTimeMillis()/1000L))
                }))
                assertNull(withTimeoutOrNull(350L) { session.state.first { it.pending.isNotEmpty() } })
                assertEquals(queries,fixture.requests.count {
                    it["@type"]?.jsonPrimitive?.content == "getChat" && it["chat_id"]?.jsonPrimitive?.longOrNull == 305L
                })
            }
        } finally {
            gateway.shutdown()
            root.toFile().deleteRecursively()
        }
    }

}
